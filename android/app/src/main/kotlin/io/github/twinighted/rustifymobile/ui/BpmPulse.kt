package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import io.github.twinighted.rustifymobile.core.SpyLogger
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor

/**
 * One shared beat clock for glass outlines, text, thumbnails, visualizers and haptics.
 *
 * The clock is driven by the real playback position (the audio clock), not by wall
 * time. Every frame it converts that position into a continuous beat phase for the
 * current tempo, so the pulse stays locked after seeks, pauses, tempo changes and
 * long sessions. The phase is anchored when the tempo changes, which keeps the
 * pulse from jumping when Accurate pulses adopts a new estimate.
 *
 * The waveform is a smooth raised cosine with no sudden jump at the beat, so
 * pulses flow at a steady speed and never look like a cheap on/off flicker.
 * Tempos from 40 to 600 BPM are supported. Haptic ticks skip every other beat so
 * they stay clear at any tempo and never turn into a buzz. Everything stops when
 * playback stops, the screen is off or the app is in the background.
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
    private var provider: (() -> Long)? = null
    private var bassProvider: (() -> Float)? = null
    private var midProvider: (() -> Float)? = null
    private var trebleProvider: (() -> Float)? = null
    private var phaseProvider: (() -> Float)? = null
    private var posted = false
    private var lastBeatIndex = Long.MIN_VALUE
    private var lastTickAtMs = 0L
    private var lastPosition = Long.MIN_VALUE
    // Spyware build logging state (no effect on pulse behavior).
    private var lastPulseBeatIndex = Long.MIN_VALUE
    private var lastDriftLogAt = 0L
    private var lastClockLogAt = 0L

    /** Optional one-shot beat callback (used for the soft haptic tick). Main thread. */
    var onBeat: (() -> Unit)? = null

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
                if (accurateNow) refinePhase()
                lastPosition = position
            }
            val visualChanged = if (visual) {
                val next = pulseAnchored(position)
                val changed = next != value
                value = next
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
            logPulseTick(position, visual)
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
     * Pulls the beat grid smoothly towards the onset phase measured by the Rust
     * estimator. Small moves (<= 1.5 ms per frame) remove drift without a visible
     * jump; the grid is re-read every two seconds while the song plays.
     */
    private fun refinePhase() {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return
        val raw = phaseProvider?.invoke() ?: return
        if (!raw.isFinite() || raw < 0f) return
        val beatMs = 60_000.0 / anchorBpm.toDouble()
        val target = ((raw.toDouble() % beatMs) + beatMs) % beatMs
        val current = ((anchorPosMs % beatMs) + beatMs) % beatMs
        var diff = target - current
        if (diff > beatMs / 2.0) diff -= beatMs
        if (diff < -beatMs / 2.0) diff += beatMs
        when {
            // A fresh lock after a seek may be far from the old grid: snap to it.
            abs(diff) > 80.0 -> {
                anchorPosMs += diff
                logDrift(diff, "snap", raw)
            }
            // Small refinements glide at most 1.5 ms per frame so nothing jumps.
            abs(diff) > 12.0 -> {
                anchorPosMs += diff.coerceIn(-1.5, 1.5)
                logDrift(diff, "glide", raw)
            }
        }
    }

    /** Spyware build: logs when the beat grid is pulled back toward measured phase. */
    private fun logDrift(diff: Double, action: String, measured: Float) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDriftLogAt < 400L) return
        lastDriftLogAt = now
        SpyLogger.event("DRIFT", "action=$action diffMs=${"%.2f".format(diff)} bpm=${"%.2f".format(anchorBpm)} anchorMs=${"%.2f".format(anchorPosMs)} measuredMs=${"%.1f".format(measured)} up=$now")
    }

    /** Spyware build: every pulse beat trigger, plus a periodic beat-clock drift check. */
    private fun logPulseTick(positionMs: Long, visual: Boolean) {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return
        val now = android.os.SystemClock.elapsedRealtime()
        val beatMs = 60_000.0 / anchorBpm.toDouble()
        val index = floor((positionMs.toDouble() - anchorPosMs) / beatMs).toLong()
        if (index != lastPulseBeatIndex) {
            val first = lastPulseBeatIndex == Long.MIN_VALUE
            val jump = !first && abs(index - lastPulseBeatIndex) > 8
            lastPulseBeatIndex = index
            if (!first && !jump) {
                val phaseMs = positionMs - (anchorPosMs + index * beatMs)
                SpyLogger.event("PULSE", "beat idx=$index bpm=${"%.2f".format(anchorBpm)} posMs=$positionMs phaseOffsetMs=${"%.2f".format(phaseMs)} visual=${if (visual) 1 else 0} value=${"%.2f".format(value)} up=$now")
            }
        }
        if (now - lastClockLogAt >= 2000L) {
            lastClockLogAt = now
            val raw = phaseProvider?.invoke()
            val measured = if (raw != null && raw.isFinite() && raw >= 0f) raw else Float.NaN
            var drift = 0.0
            if (measured.isFinite()) {
                val target = ((measured.toDouble() % beatMs) + beatMs) % beatMs
                val current = ((anchorPosMs % beatMs) + beatMs) % beatMs
                drift = target - current
                if (drift > beatMs / 2.0) drift -= beatMs
                if (drift < -beatMs / 2.0) drift += beatMs
            }
            SpyLogger.event("CLOCK", "bpm=${"%.2f".format(anchorBpm)} anchorMs=${"%.2f".format(anchorPosMs)} posMs=$positionMs measuredMs=${if (measured.isFinite()) "%.1f".format(measured) else "NA"} driftMs=${"%.2f".format(drift)} accurate=$accurateNow up=$now")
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
        SpyLogger.event("HAPTIC", "trigger idx=$index bpm=${"%.2f".format(anchorBpm)} posMs=$positionMs leadMs=$HAPTIC_LEAD_MS up=$nowElapsed phaseOffsetMs=${"%.2f".format(positionMs - (anchorPosMs + index * beatMs))}")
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
     * known). When [accurate] is false, later engine tempo changes are ignored so
     * the pulse keeps the first stable estimate. When true, a new tempo and its
     * measured onset phase are adopted together, so the pulse stays on the real
     * beats and never slides.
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
        beatPhase: () -> Float = { beatPhaseMs }
    ) {
        val validBpm = bpmNow.isFinite() && bpmNow >= MIN_BPM && bpmNow <= MAX_BPM
        if (!validBpm && !levelsOnly) {
            stop()
            return
        }
        provider = position
        bassProvider = bass
        midProvider = mid
        trebleProvider = treble
        phaseProvider = beatPhase
        accurateNow = accurate
        val pos = position().coerceAtLeast(0L).toDouble()
        if (!active) {
            active = true
            locked = false
            lastBeatIndex = Long.MIN_VALUE
            lastTickAtMs = 0L
            lastPosition = Long.MIN_VALUE
            if (validBpm) {
                anchorBpm = bpmNow
                anchorPosMs = phaseOrigin(livePhase(beatPhaseMs), bpmNow, pos)
                value = pulseAnchored(pos.toLong())
                SpyLogger.event("BPM", "est bpm=${"%.2f".format(bpmNow)} phaseMs=${"%.1f".format(livePhase(beatPhaseMs))} anchorMs=${"%.2f".format(anchorPosMs)} accurate=$accurate levelsOnly=$levelsOnly first=1 posMs=${pos.toLong()} up=${android.os.SystemClock.elapsedRealtime()}")
            } else {
                SpyLogger.event("BPM", "levelsOnly=1 bpm=unknown posMs=${pos.toLong()}")
                anchorBpm = 0f
                value = 0f
            }
            if (!posted) {
                posted = true
                choreographer.postFrameCallback(frame)
            }
            return
        }
        if (!validBpm) {
            // Tempo became unknown (for example after a seek): drop the old beat grid
            // but keep running for levels. The next lock re-anchors from live phase.
            if (anchorBpm != 0f) {
                SpyLogger.event("BPM", "lost oldBpm=${"%.2f".format(anchorBpm)} posMs=${pos.toLong()}")
                anchorBpm = 0f
                anchorPosMs = 0.0
                lastBeatIndex = Long.MIN_VALUE
                lastPosition = Long.MIN_VALUE
                value = 0f
            }
            return
        }
        if (anchorBpm < MIN_BPM) {
            anchorBpm = bpmNow
            anchorPosMs = phaseOrigin(livePhase(beatPhaseMs), bpmNow, pos)
            lastBeatIndex = Long.MIN_VALUE
            lastPulseBeatIndex = Long.MIN_VALUE
            value = pulseAnchored(pos.toLong())
            SpyLogger.event("BPM", "est bpm=${"%.2f".format(bpmNow)} phaseMs=${"%.1f".format(livePhase(beatPhaseMs))} anchorMs=${"%.2f".format(anchorPosMs)} accurate=$accurate levelsOnly=$levelsOnly first=0 posMs=${pos.toLong()} up=${android.os.SystemClock.elapsedRealtime()}")
        } else if (abs(bpmNow - anchorBpm) > 0.05f) {
            if (accurate || !locked) {
                val newBeat = 60_000.0 / bpmNow.toDouble()
                val oldBeat = 60_000.0 / anchorBpm.toDouble()
                val phase = (((pos - anchorPosMs) / oldBeat) % 1.0 + 1.0) % 1.0
                val oldBpmForLog = anchorBpm
                anchorBpm = bpmNow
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
                lastPulseBeatIndex = Long.MIN_VALUE
                value = pulseAnchored(pos.toLong())
                SpyLogger.event("BPM", "tempoChange oldBpm=${"%.2f".format(oldBpmForLog)} newBpm=${"%.2f".format(bpmNow)} livePhaseMs=${"%.1f".format(live)} anchorMs=${"%.2f".format(anchorPosMs)} locked=$locked accurate=$accurate posMs=${pos.toLong()} up=${android.os.SystemClock.elapsedRealtime()}")
            }
        } else {
            if (!accurate) locked = true
        }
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
        value = 0f
        bass = 0f
        mid = 0f
        treble = 0f
        provider = null
        bassProvider = null
        midProvider = null
        trebleProvider = null
        phaseProvider = null
        if (active) SpyLogger.event("PULSE", "stop posMs=${lastPosition} bpm=${"%.2f".format(anchorBpm)} up=${android.os.SystemClock.elapsedRealtime()}")
        anchorBpm = 0f
        lastPosition = Long.MIN_VALUE
        locked = false
        lastBeatIndex = Long.MIN_VALUE
        lastPulseBeatIndex = Long.MIN_VALUE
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

    /** Continuous raised-cosine beat wave: 1 at the beat, 0 at half beat, no jump. */
    private fun wave(phase: Double): Float {
        val p = phase.coerceIn(0.0, 1.0)
        val env = (0.5 + 0.5 * cos(2.0 * PI * p)).toFloat().coerceIn(0f, 1f)
        return env * env * (3f - 2f * env)
    }

    private fun pulseAnchored(positionMs: Long): Float {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return 0f
        val beatMs = 60_000.0 / anchorBpm.toDouble()
        if (beatMs <= 0.0) return 0f
        val beats = (positionMs.toDouble() - anchorPosMs) / beatMs
        val phase = beats - floor(beats)
        return wave(phase)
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
