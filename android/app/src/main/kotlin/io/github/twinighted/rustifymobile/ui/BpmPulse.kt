package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor

/**
 * One shared beat clock for glass outlines, text, thumbnails, visualizers and haptics.
 *
 * The clock is driven by the real playback position (the audio clock), not by wall
 * time, and uses the same beat grid as the haptic engine. Every frame it converts
 * that position into a beat phase for the current tempo, so the pulse stays locked
 * after seeks, pauses, tempo changes and long sessions.
 *
 * AB build pulse system (calmer, cheaper):
 * - Pulse hits are merged: two hits closer than 100 ms become one pulse.
 * - Each hit eases up in about 30 to 40 ms, holds briefly, then eases down in
 *   about 160 to 210 ms. The envelope is time based, so 60 Hz and 120 Hz
 *   screens look the same.
 * - A continuous baseline keeps the pulse alive between beats. Fast songs never
 *   hard-blink on and off. Quiet parts lower the baseline and the hits.
 * - Timing comes from the saved whole-track map when Accurate pulses is on, or a
 *   simple live tempo and equaliser path when Accurate pulses is off.
 *
 * Tempos from 40 to 600 BPM are supported. Everything stops when playback stops,
 * the screen is off or the app is hidden, and the value is exactly zero while idle.
 */
/** A view that knows the small area changed by the beat pulse, for dirty-rect redraws. */
interface PulseDirtyTarget {
    /** Fills [out] with the dirty rectangle in view coordinates. Returns false for a full redraw. */
    fun pulseDirtyRect(out: android.graphics.Rect): Boolean
}

object BpmPulse {
    private val targets = WeakHashMap<View, () -> Boolean>()
    private val levelTargets = WeakHashMap<View, () -> Boolean>()
    private val glowTargets = WeakHashMap<View, () -> Boolean>()
    private val alwaysOn: () -> Boolean = { true }
    private val textTargets = WeakHashMap<View, Boolean>()
    private val visibleRects = android.graphics.Rect()
    private val dirtyRect = android.graphics.Rect()

    private fun redraw(v: View) {
        val partial = v as? PulseDirtyTarget
        if (partial != null && partial.pulseDirtyRect(dirtyRect) && !dirtyRect.isEmpty) {
            @Suppress("DEPRECATION")
            v.invalidate(dirtyRect.left, dirtyRect.top, dirtyRect.right, dirtyRect.bottom)
        } else {
            v.invalidate()
        }
    }

    private var active = false
    private var anchorBpm = 0f
    /** Cached beat length and its reciprocal for the current anchor tempo. */
    private var anchorBeatMs = 0.0
    private var anchorInvBeatMs = 0.0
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
    private var lastFillBeatIndex = Long.MIN_VALUE
    private var lastFillTickAtMs = 0L
    private var lastKickAt = 0f
    private var lastKickTickAtMs = 0L
    private var lastFillerOn = false
    private var lastPosition = Long.MIN_VALUE
    private var lastRawPhase = Float.NaN
    private var currentTrack = ""
    /** Last pulse value sent to redraw targets; small changes are skipped. */
    private var lastNotifiedValue = Float.NaN

    // ---- Calm pulse envelope state (time based, merged hits) ----
    private var lastFrameNs = 0L
    private var lastEnvelopeBeat = Long.MIN_VALUE
    private var lastEnvelopePosMs = Long.MIN_VALUE
    private var lastHitPositionMs = Long.MIN_VALUE
    private var envHoldUntilMs = Double.NEGATIVE_INFINITY
    private var envTarget = 0f
    private var lastKickEnv = 0f
    private var lastDropEnv = 0f

    /** Optional one-shot beat callback (the normal haptic tick). Main thread. */
    var onBeat: (() -> Unit)? = null

    /** Optional lighter one-shot callback for filled beats. Main thread. */
    var onFillerBeat: (() -> Unit)? = null

    /** Soft song-palette colour used by every pulse outline and glow, 0 when unknown. */
    @Volatile
    var glowColor: Int = 0
        private set

    /** True while the clock runs for an audible song. */
    @Volatile
    var isRunning: Boolean = false
        private set

    /** Smooth beat energy, 0..1. It flows with the song and is exactly 0 while idle. */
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

    fun setGlowColor(color: Int) {
        glowColor = color
    }

    /** One accessor for the pulse/glow colour: the soft palette colour, or the given accent fallback. */
    fun pulseColor(fallback: Int): Int = if (glowColor != 0) glowColor else fallback

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!active) {
                posted = false
                return
            }
            // Stop at once if the app is hidden or the screen turns off before
            // onPause arrives. No pulse math, haptics or frame callbacks after this.
            if (!RenderGate.foreground || !RenderGate.screenOn) {
                posted = false
                active = false
                isRunning = false
                lastFrameNs = 0L
                return
            }
            // Full display refresh rate (120 Hz on a 120 Hz screen). No 60 fps cap.
            val dtMs = if (lastFrameNs == 0L) DEFAULT_FRAME_MS else {
                ((frameTimeNanos - lastFrameNs) / 1_000_000.0).toFloat().coerceIn(0f, MAX_FRAME_MS)
            }
            lastFrameNs = frameTimeNanos
            val position = provider?.invoke() ?: 0L
            val s = AppState.settings
            val visual = s.animations && s.bpmPulse
            val filler = s.beatFiller
            if (filler != lastFillerOn) {
                lastFillerOn = filler
                lastFillBeatIndex = Long.MIN_VALUE
                lastFillTickAtMs = 0L
                lastKickAt = 0f
                lastKickTickAtMs = 0L
            }
            val levelsChanged = updateLevels(bassProvider, midProvider, trebleProvider)
            // Follow the measured onset phase whenever the song position advances.
            // This also runs for haptic-only playback and when the BPM pulse switch is off.
            if (position != lastPosition) {
                if (accurateNow && map == null) refinePhase()
                lastPosition = position
            }
            val visualChanged = if (visual) {
                val next = stepPulse(position, dtMs)
                val changed = abs(next - value) > 0.0004f || (next == 0f && value != 0f)
                value = next
                changed
            } else {
                val had = value != 0f
                value = 0f
                resetEnvelopeTracking()
                had
            }
            // Beat/outline targets redraw only when the visible value really moves;
            // level-driven views redraw on real bass/mid/treble changes even when the
            // BPM pulse switch is off. Haptic timing above is untouched.
            if (visualChanged && (lastNotifiedValue.isNaN() || abs(value - lastNotifiedValue) > TARGET_STEP || (value == 0f && lastNotifiedValue != 0f))) {
                lastNotifiedValue = value
                invalidateTargets()
            }
            if (levelsChanged) invalidateLevelTargets()
            if (s.animations && s.dockGlow) invalidateGlowTargets()
            fireBeatIfNeeded(position)
            if (filler) fireFillerHapticsIfNeeded(position)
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
        return abs(bass - oldB) > LEVEL_STEP || abs(mid - oldM) > LEVEL_STEP || abs(treble - oldT) > LEVEL_STEP
    }

    /**
     * Calm pulse step. Beat-grid hits stay locked to the map even on high-refresh
     * screens, where frame quantisation can space detected beats a few ms under
     * 100 ms. Kick and drop hits between beats merge when they land closer than
     * [HIT_MERGE_MS] to another hit or to the next beat. The envelope eases up in
     * about 30 to 50 ms, holds briefly, then eases down in about 140 to 220 ms.
     */
    private fun stepPulse(positionMs: Long, dtMs: Float): Float {
        val timing = if (accurateNow) map else null
        val bpm: Float
        val beatMs: Double
        val invBeatMs: Double
        val origin: Double
        val tempoValid: Boolean
        if (timing != null) {
            bpm = timing.bpm
            beatMs = timing.beatMs
            invBeatMs = timing.invBeatMs
            origin = if (anchorBpm > 0f) anchorPosMs else normalizePhase(timing.phaseMs, timing.bpm)
            tempoValid = bpm >= MIN_BPM && bpm <= MAX_BPM && invBeatMs > 0.0
        } else {
            bpm = anchorBpm
            beatMs = anchorBeatMs
            invBeatMs = anchorInvBeatMs
            origin = anchorPosMs
            tempoValid = bpm >= MIN_BPM && bpm <= MAX_BPM && invBeatMs > 0.0
        }
        if (!tempoValid) {
            // No tempo yet (for example after a seek): ease to rest, keep it smooth.
            val next = value + (0f - value) * releaseAlpha(dtMs)
            return if (next < 0.0005f) 0f else next
        }
        val pos = positionMs.coerceAtLeast(0L).toDouble()
        // A backward seek starts a fresh local grid so the pulse re-locks at once.
        if (lastEnvelopePosMs != Long.MIN_VALUE && positionMs < lastEnvelopePosMs - SEEK_BACK_MS) {
            resetEnvelopeTracking()
        }
        lastEnvelopePosMs = positionMs

        val beats = (pos - origin) * invBeatMs
        val beatFloor = floor(beats)
        val beatIndex = beatFloor.toLong()
        val frac = (beats - beatFloor).toFloat()
        val timeToNextBeatMs = ((beatFloor + 1.0) - beats) * beatMs
        var beatHit = false
        if (lastEnvelopeBeat == Long.MIN_VALUE) {
            lastEnvelopeBeat = beatIndex
            beatHit = frac < START_BEAT_WINDOW
        } else if (beatIndex > lastEnvelopeBeat) {
            val jump = beatIndex - lastEnvelopeBeat
            lastEnvelopeBeat = beatIndex
            beatHit = jump == 1L || frac < START_BEAT_WINDOW
        } else if (beatIndex < lastEnvelopeBeat) {
            lastEnvelopeBeat = beatIndex
            beatHit = frac < START_BEAT_WINDOW
        }

        val filler = AppState.settings.beatFiller
        val linear = AppState.settings.pulseLinear
        val beatGain = when {
            filler -> if ((beatIndex and 1L) == 0L) 1f else FILL_BEAT_GAIN
            linear -> 1f
            else -> if ((beatIndex and 1L) == 0L) 1f else 0f
        }

        val live: Float
        val amp: Float
        val floor: Float
        var quiet = 0f
        var kick = 0f
        var drop = 0f
        if (timing != null) {
            val energy = timing.energyAt(pos).coerceIn(0f, 1f)
            quiet = timing.quietAt(pos).coerceIn(0f, 1f)
            drop = timing.dropAt(pos)
            kick = timing.kickAt(pos)
            live = maxOf(bass * 0.55f, mid * 0.35f, treble * 0.25f)
            val slowCalm = if (bpm <= 90f) 0.92f else 1f
            var a = (0.70f + 0.30f * energy) * slowCalm
            a *= 1f - quiet * 0.86f
            a *= 1f + drop * 0.45f
            a += live * 0.14f * (1f - quiet * 0.85f)
            amp = a.coerceIn(0f, 1f)
            val base = if (filler) FILL_FLOOR else BASE_FLOOR
            floor = (base * (1f - quiet * 0.75f) + live * 0.03f * (1f - quiet)).coerceIn(0f, 0.5f)
        } else {
            live = maxOf(bass, mid * 0.75f, treble * 0.55f)
            val slowCalm = if (bpm <= 90f) 0.94f else 1f
            amp = ((0.78f + 0.22f * live) * slowCalm).coerceIn(0f, 1f)
            val base = if (filler) FILL_FLOOR else BASE_FLOOR
            floor = (base + live * (if (filler) 0.09f else 0.04f)).coerceIn(0f, 0.5f)
        }

        // A clear hit from a beat: full strength, or softer on filled beats.
        val beatCandidate = if (beatHit && beatGain > 0f) floor + (1f - floor) * amp * beatGain else 0f

        // Strong low hits and drops between beats can add their own pulse, but
        // they merge when another hit or the next beat is closer than 100 ms.
        var extraCandidate = 0f
        if (timing != null) {
            if (kick >= KICK_TRIGGER && lastKickEnv < KICK_TRIGGER) {
                val strength = floor + (1f - floor) * 0.62f * kick * (1f - quiet * 0.80f)
                if (strength > extraCandidate) extraCandidate = strength
            }
            if (drop >= DROP_TRIGGER && lastDropEnv < DROP_TRIGGER) {
                val strength = floor + (1f - floor) * 0.88f * drop * (1f - quiet * 0.50f)
                if (strength > extraCandidate) extraCandidate = strength
            }
            lastKickEnv = kick
            lastDropEnv = drop
        } else {
            lastKickEnv = 0f
            lastDropEnv = 0f
        }

        if (beatCandidate > 0f || extraCandidate > 0f) {
            val candidate = maxOf(beatCandidate, extraCandidate)
            val gapOk = lastHitPositionMs == Long.MIN_VALUE ||
                positionMs < lastHitPositionMs ||
                positionMs - lastHitPositionMs >= HIT_MERGE_MS
            // A new beat index is always accepted so 600 BPM keeps every beat even
            // when 144 Hz or 165 Hz frame steps make the detected gap 97 ms.
            val extraOk = gapOk && extraCandidate > 0f && timeToNextBeatMs >= HIT_MERGE_MS
            if (beatCandidate > 0f || extraOk) {
                envTarget = candidate.coerceIn(0f, 1f)
                envHoldUntilMs = pos + HOLD_MS
                lastHitPositionMs = positionMs
            }
        }

        // Ease up during attack and hold; ease back to the continuous baseline after that.
        val target = if (pos < envHoldUntilMs) envTarget else floor
        val alpha = if (target > value) attackAlpha(dtMs) else releaseAlpha(dtMs)
        var next = value + (target - value) * alpha
        if (next < 0.0005f && target <= 0.0005f) next = 0f
        return next.coerceIn(0f, 1f)
    }

    /** Eased attack step: 90% of the rise in about 35 ms with the short hold. */
    private fun attackAlpha(dtMs: Float): Float =
        (1.0 - exp((-dtMs / ATTACK_TAU_MS).toDouble())).toFloat()

    /** Eased release step: 90% of the fall in about 161 ms, 210 ms for 95%. */
    private fun releaseAlpha(dtMs: Float): Float =
        (1.0 - exp((-dtMs / RELEASE_TAU_MS).toDouble())).toFloat()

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
        val beatMs = anchorBeatMs
        if (beatMs <= 0.0) return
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

    /**
     * The normal haptic engine, unchanged from 0.2.9.2: one clear tick every
     * other beat, asked slightly before the beat to cover motor latency.
     */
    private fun fireBeatIfNeeded(positionMs: Long) {
        if (!active || !AppState.settings.pulseHaptic) return
        if (!BeatHaptic.available() || !BeatHaptic.screenOn()) return
        val beatMs = anchorBeatMs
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

    /**
     * Beat filler on: adds a lighter tick on the beats between the real normal
     * ticks. Uses its own counters so the normal haptic engine path is untouched.
     */
    private fun fireFillerHapticsIfNeeded(positionMs: Long) {
        if (!active || !AppState.settings.pulseHaptic || !AppState.settings.beatFiller) return
        if (!BeatHaptic.available() || !BeatHaptic.screenOn()) return
        val beatMs = anchorBeatMs
        if (!beatMs.isFinite() || beatMs <= 0.0) return
        val ahead = positionMs + HAPTIC_LEAD_MS
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val m = map
        val index = floor((ahead - anchorPosMs) / beatMs).toLong()
        // Map-driven filler only plays in active parts and follows real kicks/bass hits.
        val quiet = m?.quietAt(ahead.toDouble()) ?: 0f
        if (quiet > 0.5f) {
            lastKickAt = 0f
            lastFillBeatIndex = index
            return
        }
        if (index != lastFillBeatIndex) {
            val first = lastFillBeatIndex == Long.MIN_VALUE
            lastFillBeatIndex = index
            // Fill only the beats the normal engine skips (odd indices): the sub-beat
            // grid at half the haptic rate. These ticks are lighter than real ticks.
            if (!first && (index and 1L) != 0L && nowElapsed - lastFillTickAtMs >= 90L && nowElapsed - lastTickAtMs >= 90L) {
                lastFillTickAtMs = nowElapsed
                fireFillerTick()
                lastKickAt = m?.kickAt(ahead.toDouble()) ?: 0f
                return
            }
        }
        // Real kicks and bass hits between grid beats add a soft light tick on the
        // map's own grid, so the filler is musical and never mechanical.
        if (m != null) {
            val kick = m.kickAt(ahead.toDouble())
            val rising = kick >= 0.55f && lastKickAt < 0.55f
            lastKickAt = kick
            val gapOk = nowElapsed - lastKickTickAtMs >= 140L && nowElapsed - lastTickAtMs >= 90L && nowElapsed - lastFillTickAtMs >= 70L
            if (rising && gapOk) {
                lastKickTickAtMs = nowElapsed
                lastFillTickAtMs = nowElapsed
                fireFillerTick()
            }
        } else {
            lastKickAt = 0f
        }
    }

    private fun fireFillerTick() {
        runCatching {
            val extra = onFillerBeat
            if (extra != null) extra.invoke() else BeatHaptic.tick(0.55f)
        }
    }

    /** Registers a view; `gate` lets a view skip redraws while its own pulse switch is off. */
    fun register(view: View, gate: (() -> Boolean)? = null) {
        synchronized(targets) { targets[view] = gate ?: alwaysOn }
    }

    fun unregister(view: View) {
        synchronized(targets) { targets.remove(view) }
        synchronized(levelTargets) { levelTargets.remove(view) }
        synchronized(glowTargets) { glowTargets.remove(view) }
    }

    /** Registers a view that redraws every beat-clock frame while the moving dock glow is on. */
    fun registerGlow(view: View, gate: (() -> Boolean)? = null) {
        synchronized(glowTargets) { glowTargets[view] = gate ?: alwaysOn }
    }

    fun unregisterGlow(view: View) {
        synchronized(glowTargets) { glowTargets.remove(view) }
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
                setAnchor(bpmNow)
                anchorPosMs = phaseOrigin(livePhase(beatPhaseMs), bpmNow, pos)
                resetBeatTracking()
            } else {
                setAnchor(0f)
            }
            // Keep the current glow value and let it release smoothly to the new baseline.
            resetEnvelopeTracking()
            return
        }
        if (!active) {
            active = true
            isRunning = true
            GlassMotion.onSettingsChanged()
            locked = false
            lastBeatIndex = Long.MIN_VALUE
            lastTickAtMs = 0L
            lastFillBeatIndex = Long.MIN_VALUE
            lastFillTickAtMs = 0L
            lastKickAt = 0f
            lastKickTickAtMs = 0L
            lastFillerOn = AppState.settings.beatFiller
            lastPosition = Long.MIN_VALUE
            lastRawPhase = Float.NaN
            lastFrameNs = 0L
            currentTrack = trackKey
            map = if (useTiming) timing else null
            if (validBpm) {
                setAnchor(readyBpm)
                anchorPosMs = if (useTiming) {
                    normalizePhase(timing.phaseMs, readyBpm)
                } else {
                    phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
                }
                value = 0f
            } else {
                setAnchor(0f)
                value = 0f
            }
            resetEnvelopeTracking()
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
                setAnchor(readyBpm)
                anchorPosMs = if (nextMap != null) {
                    normalizePhase(nextMap.phaseMs, readyBpm)
                } else {
                    phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
                }
                resetBeatTracking()
            } else {
                setAnchor(0f)
            }
            // Keep the glow value on a track change and let it ease to the new baseline.
            resetEnvelopeTracking()
            return
        }
        // Softly adopt the timing map when it becomes ready during the first play.
        val nextMap = if (useTiming) timing else null
        if (nextMap !== map) {
            map = nextMap
            if (nextMap != null && validBpm) {
                setAnchor(nextMap.bpm)
                anchorPosMs = normalizePhase(nextMap.phaseMs, nextMap.bpm)
                resetBeatTracking()
                resetEnvelopeTracking()
                return
            }
        }
        if (!validBpm) {
            // Tempo became unknown (for example after a seek): drop the old beat grid
            // but keep running for levels. The next lock re-anchors from live phase.
            if (anchorBpm != 0f) {
                setAnchor(0f)
                anchorPosMs = 0.0
                resetBeatTracking()
            }
            resetEnvelopeTracking()
            return
        }
        if (anchorBpm < MIN_BPM) {
            setAnchor(readyBpm)
            anchorPosMs = if (useTiming) normalizePhase(timing.phaseMs, readyBpm) else phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
            resetBeatTracking()
            resetEnvelopeTracking()
        } else if (!useTiming && abs(readyBpm - anchorBpm) > 0.05f) {
            if (accurate || !locked) {
                val newBeat = 60_000.0 / readyBpm.toDouble()
                val oldBeat = anchorBeatMs
                val phase = (((pos - anchorPosMs) / oldBeat) % 1.0 + 1.0) % 1.0
                setAnchor(readyBpm)
                val live = livePhase(beatPhaseMs)
                anchorPosMs = if (accurate && live.isFinite() && live >= 0f) {
                    ((live.toDouble() % newBeat) + newBeat) % newBeat
                } else {
                    pos - phase * newBeat
                }
                if (!accurate) locked = true
                resetBeatTracking()
                resetEnvelopeTracking()
            }
        } else {
            if (!accurate) locked = true
        }
    }

    /** Sets the anchor tempo and refreshes the cached beat length in one place. */
    private fun setAnchor(bpm: Float) {
        anchorBpm = bpm
        if (bpm.isFinite() && bpm > 0f) {
            anchorBeatMs = 60_000.0 / bpm.toDouble()
            anchorInvBeatMs = 1.0 / anchorBeatMs
        } else {
            anchorBeatMs = 0.0
            anchorInvBeatMs = 0.0
        }
    }

    private fun resetBeatTracking() {
        lastBeatIndex = Long.MIN_VALUE
        lastFillBeatIndex = Long.MIN_VALUE
        lastFillTickAtMs = 0L
        lastKickAt = 0f
        lastKickTickAtMs = 0L
        lastRawPhase = Float.NaN
    }

    private fun resetEnvelopeTracking() {
        lastEnvelopeBeat = Long.MIN_VALUE
        lastEnvelopePosMs = Long.MIN_VALUE
        lastHitPositionMs = Long.MIN_VALUE
        envHoldUntilMs = Double.NEGATIVE_INFINITY
        envTarget = 0f
        lastKickEnv = 0f
        lastDropEnv = 0f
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
        GlassMotion.onSettingsChanged()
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
        setAnchor(0f)
        lastPosition = Long.MIN_VALUE
        lastRawPhase = Float.NaN
        lastFrameNs = 0L
        locked = false
        lastBeatIndex = Long.MIN_VALUE
        lastFillBeatIndex = Long.MIN_VALUE
        lastFillTickAtMs = 0L
        lastKickAt = 0f
        lastKickTickAtMs = 0L
        lastFillerOn = false
        currentTrack = ""
        lastNotifiedValue = Float.NaN
        resetEnvelopeTracking()
        if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
        // When the app is paused or hidden, clear the values without dirtying any
        // view, so the background window draws zero frames.
        if (RenderGate.foreground && RenderGate.screenOn) {
            invalidateTargets(forceAll = true)
            invalidateLevelTargets()
            invalidateGlowTargets(forceAll = true)
        }
    }

    private fun invalidateGlowTargets(forceAll: Boolean = false) {
        synchronized(glowTargets) {
            for ((v, gate) in glowTargets) {
                if (!forceAll && !gate()) continue
                if (!forceAll && !RenderGate.canAnimate(v)) continue
                if (v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(visibleRects)) redraw(v)
            }
        }
    }

    private fun invalidateLevelTargets() {
        synchronized(levelTargets) {
            for ((v, gate) in levelTargets) {
                if (!gate()) continue
                if (!RenderGate.canAnimate(v)) continue
                if (v.isAttachedToWindow && v.getGlobalVisibleRect(visibleRects)) redraw(v)
            }
        }
    }

    private fun invalidateTargets(forceAll: Boolean = false) {
        synchronized(targets) {
            for ((v, gate) in targets) {
                if (!forceAll && !gate()) continue
                if (!forceAll && !RenderGate.canAnimate(v)) continue
                if (v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(visibleRects)) redraw(v)
            }
        }
        if (AppState.settings.animations && AppState.settings.pulseAllText) {
            synchronized(textTargets) {
                for (v in textTargets.keys) {
                    if (!forceAll && !RenderGate.canAnimate(v)) continue
                    if (v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(visibleRects)) redraw(v)
                }
            }
        }
    }

    private const val HAPTIC_LEAD_MS = 18L
    private const val MIN_BPM = 40f
    private const val MAX_BPM = 600f
    /** Minimum pulse change sent to redraw targets; keeps idle near-flat frames quiet. */
    private const val TARGET_STEP = 0.012f
    /** Minimum bass/mid/treble change sent to visualizer targets. */
    private const val LEVEL_STEP = 0.012f
    /** Kick and drop hits closer than this to another hit or the next beat merge into one pulse. */
    private const val HIT_MERGE_MS = 100L
    /** Eased attack time constant: 90% of the rise in about 35 ms including the brief hold (target 30 to 50 ms). */
    private const val ATTACK_TAU_MS = 18f
    /** Eased release time constant: 90% of the fall in about 161 ms, 95% in about 210 ms (target 140 to 220 ms). */
    private const val RELEASE_TAU_MS = 70f
    /** Short peak hold so the rise completes before the release starts. */
    private const val HOLD_MS = 45.0
    /** Small continuous resting level so the outline never hard-blinks. */
    private const val BASE_FLOOR = 0.08f
    /** Slightly higher resting level for the filler pulse. */
    private const val FILL_FLOOR = 0.10f
    /** Filled beats are softer than real beats. */
    private const val FILL_BEAT_GAIN = 0.56f
    private const val KICK_TRIGGER = 0.50f
    private const val DROP_TRIGGER = 0.20f
    /** A beat this close after the grid start counts as the beat itself. */
    private const val START_BEAT_WINDOW = 0.10f
    private const val SEEK_BACK_MS = 120L
    private const val DEFAULT_FRAME_MS = 16.667f
    private const val MAX_FRAME_MS = 50f
}
