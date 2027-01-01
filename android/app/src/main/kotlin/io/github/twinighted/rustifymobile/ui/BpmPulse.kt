package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/**
 * One shared beat clock for glass outlines, text, thumbnails, visualizers and haptics.
 *
 * The clock is driven by the real playback position (the audio clock), not by wall
 * time. Every frame it converts that position into a continuous beat phase for the
 * current tempo, so the pulse stays locked after seeks, pauses, tempo changes and
 * long sessions.
 *
 * With Accurate pulses on, the per-song timing map from Rust supplies the
 * fractional tempo, beat origin, quiet parts, drops and per-beat energy. The live
 * bass/mid/treble EQ sits on top. With Accurate pulses off, a simpler live EQ
 * path drives the pulse from the first stable tempo and the live levels.
 *
 * The waveform is a smooth raised cosine with no jump at the beat, shaped wider
 * for slow songs and tighter for fast ones. Tempos from 40 to 600 BPM are
 * supported. Everything stops when playback stops, the screen is off or the app
 * is hidden, and the value is exactly zero while idle.
 */
object BpmPulse {
    private val targets = WeakHashMap<View, () -> Boolean>()
    private val levelTargets = WeakHashMap<View, () -> Boolean>()
    private val alwaysOn: () -> Boolean = { true }
    private val textTargets = WeakHashMap<View, Boolean>()
    private val visibleRects = android.graphics.Rect()

    private var active = false
    private var anchorBpm = 0f
    private var accurateNow = true
    private var anchorPosMs = 0.0
    private var locked = false
    private var map: PulseMap? = null
    private var provider: (() -> Long)? = null
    private var bassProvider: (() -> Float)? = null
    private var midProvider: (() -> Float)? = null
    private var trebleProvider: (() -> Float)? = null
    private var phaseProvider: (() -> Float)? = null
    private var posted = false
    private var lastBeatIndex = Long.MIN_VALUE
    private var lastTickAtMs = 0L
    private var lastPosition = Long.MIN_VALUE
    private var lastRawPhase = Float.NaN
    private var currentTrack = ""

    /** Optional one-shot beat callback (used for the soft haptic tick). Main thread. */
    var onBeat: (() -> Unit)? = null

    /** True while the clock runs for an audible song. */
    @Volatile
    var isRunning: Boolean = false
        private set

    /** Smooth beat energy, 0..1. It flows with the song and is never above 0 while idle. */
    @Volatile
    var value: Float = 0f
        private set

    /** Smoothed bass (low band) of the audible song, 0..1. */
    @Volatile
    var bass: Float = 0f
        private set

    /** Smoothed mid band of the audible song, 0..1. */
    @Volatile
    var mid: Float = 0f
        private set

    /** Smoothed treble band of the audible song, 0..1. */
    @Volatile
    var treble: Float = 0f
        private set

    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!active) {
                posted = false
                return
            }
            val position = provider?.invoke() ?: 0L
            val s = AppState.settings
            val visual = s.animations && s.bpmPulse
            val levelsChanged = updateLevels(bassProvider, midProvider, trebleProvider)
            // Follow the measured onset phase whenever the song position advances.
            // This also runs for haptic-only playback and when the BPM pulse switch is off.
            if (position != lastPosition) {
                if (accurateNow && map == null) refinePhase()
                lastPosition = position
            }
            val visualChanged = if (visual) {
                val next = if (accurateNow && map != null) pulseFromMap(position) else pulseLive(position)
                // A light temporal filter removes frame jitter and keeps 120 Hz smooth
                // without slowing the beat (about 4 ms at 120 Hz).
                val smoothed = value + (next - value) * SMOOTH
                val changed = abs(smoothed - value) > 0.0005f || (next == 0f && value != 0f)
                value = if (next <= 0.0005f) 0f else smoothed.coerceIn(0f, 1f)
                changed
            } else if (value != 0f) {
                value = 0f
                true
            } else {
                false
            }
            // Beat/outline targets redraw on beat changes; level-driven views redraw
            // on bass/mid/treble changes even when the BPM pulse switch is off.
            if (visualChanged) invalidateTargets()
            if (levelsChanged) invalidateLevelTargets()
            fireBeatIfNeeded(position)
            choreographer.postFrameCallback(this)
        }
    }

    private fun updateLevels(bp: (() -> Float)?, mp: (() -> Float)?, tp: (() -> Float)?): Boolean {
        val b = (bp?.invoke() ?: 0f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val m = (mp?.invoke() ?: 0f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val t = (tp?.invoke() ?: 0f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val oldB = bass
        val oldM = mid
        val oldT = treble
        // A little smoothing keeps the bass rim from stepping at snapshot intervals.
        bass += (b - bass) * 0.45f
        mid += (m - mid) * 0.45f
        treble += (t - treble) * 0.45f
        if (abs(bass) < 0.002f) bass = 0f
        if (abs(mid) < 0.002f) mid = 0f
        if (abs(treble) < 0.002f) treble = 0f
        return abs(bass - oldB) > 0.001f || abs(mid - oldM) > 0.001f || abs(treble - oldT) > 0.001f
    }

    /**
     * Pulls the beat grid smoothly towards the live onset phase while no saved
     * timing map is available. It only reacts when a new measured phase arrives,
     * so the grid never wobbles on the same sample.
     */
    private fun refinePhase() {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return
        val raw = phaseProvider?.invoke() ?: return
        if (!raw.isFinite() || raw < 0f) return
        if (raw == lastRawPhase) return
        lastRawPhase = raw
        val beatMs = 60_000.0 / anchorBpm.toDouble()
        val target = ((raw.toDouble() % beatMs) + beatMs) % beatMs
        val current = ((anchorPosMs % beatMs) + beatMs) % beatMs
        var diff = target - current
        if (diff > beatMs / 2.0) diff -= beatMs
        if (diff < -beatMs / 2.0) diff += beatMs
        when {
            // A fresh lock after a seek may be far from the old grid: snap to it.
            abs(diff) > 80.0 -> anchorPosMs += diff
            // Small refinements glide softly.
            abs(diff) > 4.0 -> anchorPosMs += diff.coerceIn(-6.0, 6.0)
        }
    }

    /** Live measured phase when available, otherwise the snapshot value passed to [start]. */
    private fun livePhase(fallback: Float): Float {
        val p = phaseProvider?.invoke() ?: return fallback
        return if (p.isFinite() && p >= 0f) p else fallback
    }

    /** Fires the soft haptic tick on every other beat, slightly early to cover motor latency. */
    private fun fireBeatIfNeeded(positionMs: Long) {
        if (!active || !AppState.settings.pulseHaptic) return
        if (!BeatHaptic.available() || !BeatHaptic.screenOn()) return
        val beatMs = 60_000.0 / anchorBpm.toDouble()
        if (!beatMs.isFinite() || beatMs <= 0.0) return
        // Haptic motors start a few milliseconds after the call; ask slightly before the beat.
        val ahead = positionMs + HAPTIC_LEAD_MS
        val index = floor((ahead - anchorPosMs) / beatMs).toLong()
        if (index == lastBeatIndex) return
        val first = lastBeatIndex == Long.MIN_VALUE
        lastBeatIndex = index
        if (first) return
        // Skip every other beat: one clear tick per two beats, never a continuous buzz.
        if (index and 1L != 0L) return
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed - lastTickAtMs < 90L) return
        lastTickAtMs = nowElapsed
        runCatching { onBeat?.invoke() }
    }

    /** Registers a view; `gate` lets a view skip redraws while its own pulse switch is off. */
    fun register(view: View, gate: (() -> Boolean)? = null) {
        synchronized(targets) { targets[view] = gate ?: alwaysOn }
    }

    fun unregister(view: View) {
        synchronized(targets) { targets.remove(view) }
        synchronized(levelTargets) { levelTargets.remove(view) }
    }

    /** Registers a view that also redraws on bass/mid/treble changes (thumbnail, rim, visualizer). */
    fun registerLevel(view: View, gate: (() -> Boolean)? = null) {
        synchronized(levelTargets) { levelTargets[view] = gate ?: alwaysOn }
    }

    /** Text labels that only redraw on the beat while Settings > All-text pulse is on. */
    fun registerPulseText(view: View) {
        synchronized(textTargets) { textTargets[view] = true }
    }

    fun unregisterPulseText(view: View) {
        synchronized(textTargets) { textTargets.remove(view) }
    }

    /**
     * Starts or updates the beat clock. A bad tempo stops it unless [levelsOnly]
     * is true (then bass/mid/treble and visualizers still run before a tempo is
     * known). When [accurate] is true and [timing] is present, the saved
     * whole-track map supplies tempo, phase, quiet parts, drops and beat energy;
     * otherwise the live tempo and live EQ drive the pulse.
     */
    fun start(
        bpmNow: Float,
        position: () -> Long,
        accurate: Boolean = true,
        bass: () -> Float = { 0f },
        mid: () -> Float = { 0f },
        treble: () -> Float = { 0f },
        beatPhaseMs: Float = 0f,
        levelsOnly: Boolean = false,
        beatPhase: () -> Float = { beatPhaseMs },
        timing: PulseMap? = null,
        trackKey: String = ""
    ) {
        val useTiming = accurate && timing != null
        val timingBpm = if (useTiming) timing.bpm else 0f
        val readyBpm = if (useTiming) timingBpm else bpmNow
        val validBpm = readyBpm.isFinite() && readyBpm >= MIN_BPM && readyBpm <= MAX_BPM
        if (!validBpm && !levelsOnly) {
            stop()
            return
        }
        val prevAccurate = accurateNow
        provider = position
        bassProvider = bass
        midProvider = mid
        trebleProvider = treble
        phaseProvider = beatPhase
        accurateNow = accurate
        val pos = position().coerceAtLeast(0L).toDouble()
        // Turning Accurate pulses off returns to the simpler live onset grid.
        if (active && prevAccurate && !accurate) {
            map = null
            if (validBpm) {
                anchorBpm = bpmNow
                anchorPosMs = phaseOrigin(livePhase(beatPhaseMs), bpmNow, pos)
                lastBeatIndex = Long.MIN_VALUE
                lastRawPhase = Float.NaN
                value = pulseAnchored(pos.toLong())
            } else {
                anchorBpm = 0f
                value = 0f
            }
            return
        }
        if (!active) {
            active = true
            isRunning = true
            locked = false
            lastBeatIndex = Long.MIN_VALUE
            lastTickAtMs = 0L
            lastPosition = Long.MIN_VALUE
            lastRawPhase = Float.NaN
            currentTrack = trackKey
            map = if (useTiming) timing else null
            if (validBpm) {
                anchorBpm = readyBpm
                anchorPosMs = if (useTiming) {
                    normalizePhase(timing.phaseMs, readyBpm)
                } else {
                    phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
                }
                value = pulseAnchored(pos.toLong())
            } else {
                anchorBpm = 0f
                value = 0f
            }
            if (!posted) {
                posted = true
                choreographer.postFrameCallback(frame)
            }
            return
        }
        // A new track resets the beat grid even when its tempo is close to the old one.
        if (trackKey != currentTrack) {
            currentTrack = trackKey
            val nextMap = if (useTiming) timing else null
            map = nextMap
            if (validBpm) {
                anchorBpm = readyBpm
                anchorPosMs = if (nextMap != null) {
                    normalizePhase(nextMap.phaseMs, readyBpm)
                } else {
                    phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
                }
                lastBeatIndex = Long.MIN_VALUE
                lastRawPhase = Float.NaN
                value = pulseAnchored(pos.toLong())
            } else {
                anchorBpm = 0f
                value = 0f
            }
            return
        }
        // Softly adopt the timing map when it becomes ready during the first play
        // or when the track changes without a full stop.
        val nextMap = if (useTiming) timing else null
        if (nextMap !== map) {
            map = nextMap
            if (nextMap != null && validBpm) {
                anchorBpm = nextMap.bpm
                anchorPosMs = normalizePhase(nextMap.phaseMs, nextMap.bpm)
                lastBeatIndex = Long.MIN_VALUE
                lastRawPhase = Float.NaN
                value = pulseAnchored(pos.toLong())
                return
            }
        }
        if (!validBpm) {
            // Tempo became unknown (for example after a seek): drop the old beat grid
            // but keep running for levels. The next lock re-anchors from live phase.
            if (anchorBpm != 0f) {
                anchorBpm = 0f
                anchorPosMs = 0.0
                lastBeatIndex = Long.MIN_VALUE
                lastPosition = Long.MIN_VALUE
                value = 0f
            }
            return
        }
        if (anchorBpm < MIN_BPM) {
            anchorBpm = readyBpm
            anchorPosMs = if (useTiming) normalizePhase(timing.phaseMs, readyBpm) else phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
            lastBeatIndex = Long.MIN_VALUE
            lastRawPhase = Float.NaN
            value = pulseAnchored(pos.toLong())
        } else if (!useTiming && abs(readyBpm - anchorBpm) > 0.05f) {
            if (accurate || !locked) {
                val newBeat = 60_000.0 / readyBpm.toDouble()
                val oldBeat = 60_000.0 / anchorBpm.toDouble()
                val phase = (((pos - anchorPosMs) / oldBeat) % 1.0 + 1.0) % 1.0
                anchorBpm = readyBpm
                // Prefer the measured onset grid when Accurate pulses is on; keep
                // the current phase continuous otherwise.
                val live = livePhase(beatPhaseMs)
                anchorPosMs = if (accurate && live.isFinite() && live >= 0f) {
                    ((live.toDouble() % newBeat) + newBeat) % newBeat
                } else {
                    pos - phase * newBeat
                }
                if (!accurate) locked = true
                lastBeatIndex = Long.MIN_VALUE
                lastRawPhase = Float.NaN
                value = pulseAnchored(pos.toLong())
            }
        } else {
            if (!accurate) locked = true
        }
    }

    private fun normalizePhase(phaseMs: Float, bpm: Float): Double {
        val beatMs = 60_000.0 / bpm.toDouble()
        if (!phaseMs.isFinite()) return 0.0
        return ((phaseMs.toDouble() % beatMs) + beatMs) % beatMs
    }

    /** Beat-grid origin relative to track start, from the estimator's onset phase. */
    private fun phaseOrigin(phaseMs: Float, bpmNow: Float, fallbackPos: Double): Double {
        val beatMs = 60_000.0 / bpmNow.toDouble()
        return if (phaseMs.isFinite() && phaseMs >= 0f) {
            ((phaseMs.toDouble() % beatMs) + beatMs) % beatMs
        } else {
            ((fallbackPos % beatMs) + beatMs) % beatMs
        }
    }

    /** Stops all callbacks and clears the glow on every attached glass view. */
    fun stop() {
        if (!active && !posted && value == 0f && bass == 0f && mid == 0f && treble == 0f) return
        runCatching { BeatHaptic.cancel() }
        active = false
        isRunning = false
        value = 0f
        bass = 0f
        mid = 0f
        treble = 0f
        provider = null
        bassProvider = null
        midProvider = null
        trebleProvider = null
        phaseProvider = null
        map = null
        anchorBpm = 0f
        lastPosition = Long.MIN_VALUE
        lastRawPhase = Float.NaN
        locked = false
        lastBeatIndex = Long.MIN_VALUE
        currentTrack = ""
        if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
        invalidateTargets(forceAll = true)
        invalidateLevelTargets()
    }

    private fun invalidateLevelTargets() {
        synchronized(levelTargets) {
            for ((v, gate) in levelTargets) {
                if (!gate()) continue
                if (v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(visibleRects)) v.invalidate()
            }
        }
    }

    private fun invalidateTargets(forceAll: Boolean = false) {
        synchronized(targets) {
            for ((v, gate) in targets) {
                if (!forceAll && !gate()) continue
                if (v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(visibleRects)) v.invalidate()
            }
        }
        if (AppState.settings.animations && AppState.settings.pulseAllText) {
            synchronized(textTargets) {
                for (v in textTargets.keys) {
                    if (v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(visibleRects)) v.invalidate()
                }
            }
        }
    }

    private const val HAPTIC_LEAD_MS = 18L
    private const val MIN_BPM = 40f
    private const val MAX_BPM = 600f
    private const val SMOOTH = 0.72f

    /** Continuous raised-cosine beat wave: 1 at the beat, 0 at half beat, no jump. */
    private fun wave(phase: Double): Float {
        val p = phase.coerceIn(0.0, 1.0)
        val env = (0.5 + 0.5 * cos(2.0 * PI * p)).toFloat().coerceIn(0f, 1f)
        return env * env * (3f - 2f * env)
    }

    /** Shapes the wave: slow songs get calm wide pulses, fast songs tight ones. */
    private fun shaped(phase: Double, bpm: Float): Float {
        val base = wave(phase)
        val exponent = when {
            bpm <= 90f -> 0.82f
            bpm >= 170f -> 1.45f
            else -> {
                val t = ((bpm - 90f) / 80f).coerceIn(0f, 1f)
                0.82f + t * (1.45f - 0.82f)
            }
        }
        return if (base <= 0f) 0f else base.toDouble().pow(exponent.toDouble()).toFloat()
    }

    /** Shared pulse for haptic/period fallback and legacy tests. */
    private fun pulseAnchored(positionMs: Long): Float {
        if (map != null && accurateNow) return pulseFromMap(positionMs)
        return pulseLive(positionMs)
    }

    /** Simpler live EQ path: beat wave from the first stable tempo plus live levels. */
    private fun pulseLive(positionMs: Long): Float {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return 0f
        val bpm = anchorBpm
        val beatMs = 60_000.0 / bpm.toDouble()
        if (beatMs <= 0.0) return 0f
        val beats = (positionMs.toDouble() - anchorPosMs) / beatMs
        val phase = beats - floor(beats)
        val w = shaped(phase, bpm)
        if (w <= 0f) return 0f
        // Live EQ on top: never hard on/off, just a gentle breath with the song.
        val live = maxOf(bass, mid * 0.75f, treble * 0.55f)
        val amp = if (accurateNow) 0.72f + 0.28f * bass else 0.62f + 0.38f * live
        return (w * amp).coerceIn(0f, 1f)
    }

    /** Map-driven pulse: per-beat energy, quiet rest, drops and strong low hits. */
    private fun pulseFromMap(positionMs: Long): Float {
        val m = map ?: return pulseLive(positionMs)
        val beatMs = m.beatMs
        if (beatMs <= 0.0) return 0f
        val beats = (positionMs.toDouble() - m.phaseMs) / beatMs
        val phase = beats - floor(beats)
        val w = shaped(phase, m.bpm)
        if (w <= 0f) return 0f
        val energy = m.energyAt(positionMs.toDouble()).coerceIn(0f, 1f)
        val quiet = m.quietAt(positionMs.toDouble()).coerceIn(0f, 1f)
        val drop = m.dropAt(positionMs.toDouble())
        val kick = m.kickAt(positionMs.toDouble())
        val live = maxOf(bass * 0.55f, mid * 0.35f, treble * 0.25f)
        // Slow calm songs keep a wider, softer crest; fast songs stay tight.
        val slowCalm = if (m.bpm <= 90f) 0.88f else 1f
        var amp = (0.42f + 0.58f * energy) * slowCalm
        amp *= (1f - quiet * 0.86f)
        amp *= 1f + drop * 0.36f + kick * 0.14f
        amp += live * 0.12f * (1f - quiet)
        return (w * amp).coerceIn(0f, 1f)
    }

    /** Smooth beat wave for a tempo and position, safe for tests and previews. */
    fun pulseAt(bpmNow: Float, positionMs: Long): Float {
        if (!bpmNow.isFinite() || bpmNow < MIN_BPM || bpmNow > MAX_BPM) return 0f
        val beatMs = 60_000.0 / bpmNow.toDouble()
        val beats = positionMs.coerceAtLeast(0L).toDouble() / beatMs
        val phase = beats - floor(beats)
        return wave(phase)
    }

    /** Beat length for tempo, clamped to the supported range. */
    fun beatDurationMs(bpmNow: Float): Double = 60_000.0 / bpmNow.coerceIn(MIN_BPM, MAX_BPM).toDouble()
}
