package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/**
 * One shared beat clock for glass outlines, text, thumbnails, visualizers and haptics.
 *
 * The clock is driven by the real playback position (the audio clock), not by wall
 * time, and uses the same beat grid as the haptic engine. Every frame it converts
 * that position into a continuous beat phase for the current tempo, so the pulse
 * stays locked after seeks, pauses, tempo changes and long sessions.
 *
 * Pulse systems:
 * - Beat hits from the saved timing map or live tempo become fixed events at
 *   the audio position. Soft linear mode pulses once per beat; the old style
 *   pulses on the real haptic beats every other beat. Filler mode pulses every
 *   beat, softer on filled beats, and lifts on real kicks and drops.
 * - Hits closer than about 100 ms merge into one event with the stronger peak.
 *   Every event uses the same eased envelope from PulseMath: a 40 ms soft
 *   attack that peaks on the beat, a 180 ms eased release, a continuous resting
 *   floor and a critically damped follower. No pulse snaps to zero.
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
    // Views unregister on detach, so plain maps avoid WeakReference overhead on every frame.
    private val targets = HashMap<View, () -> Boolean>()
    private val levelTargets = HashMap<View, () -> Boolean>()
    private val glowTargets = HashMap<View, () -> Boolean>()
    private val alwaysOn: () -> Boolean = { true }
    private val textTargets = HashMap<View, Boolean>()
    private val visibleRects = android.graphics.Rect()
    private val dirtyRect = android.graphics.Rect()

    private fun redraw(v: View) {
        val partial = v as? PulseDirtyTarget
        if (partial != null && partial.pulseDirtyRect(dirtyRect) && !dirtyRect.isEmpty) {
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
    /** Cached wave exponent for the last tempo passed to shaped(). */
    private var shapeBpm = Float.NaN
    private var shapeExponent = 1f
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
    private val pulseEnvelope = PulseMath.Envelope()
    private var lastCycleIndex = Long.MIN_VALUE
    private var lastPulsePosition = Long.MIN_VALUE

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
                return
            }
            // Full display refresh rate (120 Hz on a 120 Hz screen). No 60 fps cap.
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
                updatePulseEnvelope(position, filler)
            } else {
                pulseEnvelope.reset()
                lastCycleIndex = Long.MIN_VALUE
                lastPulsePosition = Long.MIN_VALUE
                if (value != 0f) {
                    value = 0f
                    true
                } else {
                    false
                }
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

    /**
     * Event pulse clock. The saved beat map and audio position define fixed hit
     * times. Hits closer than about 100 ms merge, each hit has a soft attack and
     * slower eased release, and a critically damped follower smooths the 120 Hz
     * samples. Both the old style and Soft linear style use this same envelope.
     */
    private fun updatePulseEnvelope(position: Long, filler: Boolean): Boolean {
        val cycleMs = pulseCycleMs(filler)
        if (cycleMs <= 0.0) {
            value = 0f
            return false
        }
        if (lastPulsePosition != Long.MIN_VALUE && abs(position - lastPulsePosition) > 450L) {
            // Seek or long audio jump: start a fresh pulse clock at the new position.
            pulseEnvelope.reset()
            lastCycleIndex = Long.MIN_VALUE
        }
        lastPulsePosition = position
        val origin = pulseOriginMs()
        val index = PulseMath.hitIndex(position.toDouble(), origin, cycleMs, PulseMath.ATTACK_MS)
        if (lastCycleIndex == Long.MIN_VALUE) {
            // Start on the next beat, so every pulse gets its soft attack lead.
            lastCycleIndex = index
        } else if (index < lastCycleIndex || index - lastCycleIndex > 16L) {
            lastCycleIndex = index - 1L
        }
        if (index > lastCycleIndex) {
            val first = maxOf(lastCycleIndex + 1L, index - 8L)
            for (k in first..index) {
                val eventTime = PulseMath.hitTime(origin, cycleMs, k)
                val peak = pulsePeakAt(eventTime.toLong(), filler).coerceIn(0f, 1f)
                pulseEnvelope.addEvent(eventTime, peak)
            }
            lastCycleIndex = index
        }
        val floor = if (filler) FILL_FLOOR else NORMAL_FLOOR
        val next = pulseEnvelope.advance(position.toDouble(), floor)
        val changed = abs(next - value) > 0.0004f
        value = next
        return changed
    }

    /** Beat cycle length for the visual pulse: every beat in filler/linear, two beats in old style. */
    private fun pulseCycleMs(filler: Boolean): Double {
        val beatMs = map?.beatMs?.takeIf { it > 0.0 } ?: anchorBeatMs
        if (beatMs <= 0.0) return 0.0
        if (filler) return beatMs
        return if (AppState.settings.pulseLinear) beatMs else beatMs * 2.0
    }

    private fun pulseOriginMs(): Double {
        val m = map
        return if (anchorBpm > 0f) anchorPosMs else m?.let { normalizePhase(it.phaseMs, it.bpm) } ?: anchorPosMs
    }

    private fun pulsePeakAt(positionMs: Long, filler: Boolean): Float = when {
        filler && accurateNow && map != null -> pulseFillerMap(positionMs)
        filler -> pulseFillerLive(positionMs)
        accurateNow && map != null -> pulseNormalMap(positionMs)
        else -> pulseNormalLive(positionMs)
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
                value = 0f
            } else {
                setAnchor(0f)
                value = 0f
            }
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
                value = 0f
            } else {
                setAnchor(0f)
                value = 0f
            }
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
                value = 0f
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
                value = 0f
            }
            return
        }
        if (anchorBpm < MIN_BPM) {
            setAnchor(readyBpm)
            anchorPosMs = if (useTiming) normalizePhase(timing.phaseMs, readyBpm) else phaseOrigin(livePhase(beatPhaseMs), readyBpm, pos)
            resetBeatTracking()
            value = 0f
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
        pulseEnvelope.reset()
        lastCycleIndex = Long.MIN_VALUE
        lastPulsePosition = Long.MIN_VALUE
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
        locked = false
        lastBeatIndex = Long.MIN_VALUE
        lastFillBeatIndex = Long.MIN_VALUE
        lastFillTickAtMs = 0L
        lastKickAt = 0f
        lastKickTickAtMs = 0L
        lastFillerOn = false
        currentTrack = ""
        lastNotifiedValue = Float.NaN
        pulseEnvelope.reset()
        lastCycleIndex = Long.MIN_VALUE
        lastPulsePosition = Long.MIN_VALUE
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
    /** Small resting level for the normal pulse so the outline never hard-blinks. */
    private const val NORMAL_FLOOR = 0.06f
    /** Gentle resting level for the filler pulse so empty beats never go dark. */
    private const val FILL_FLOOR = 0.10f
    /** Filled beats are softer than real beats. */
    private const val FILL_BEAT_GAIN = 0.56f

    /** Continuous raised-cosine beat wave: 1 at the beat, 0 at half beat, no jump. */
    private fun wave(phase: Double): Float {
        val p = phase.coerceIn(0.0, 1.0)
        val env = (0.5 + 0.5 * cos(2.0 * PI * p)).toFloat().coerceIn(0f, 1f)
        return env * env * (3f - 2f * env)
    }

    /** Shapes the wave: slow songs get calm wide pulses, fast songs tight ones. */
    private fun shaped(phase: Double, bpm: Float): Float {
        // Soft linear pulse: one straight ramp down and up per cycle, peak on the
        // beat. No cosine, power, spring or overshoot, so it is also cheaper.
        if (AppState.settings.pulseLinear) {
            val p = phase.coerceIn(0.0, 1.0)
            val tri = minOf(p, 1.0 - p)
            return (1.0 - 2.0 * tri).toFloat().coerceIn(0f, 1f)
        }
        val base = wave(phase)
        if (bpm != shapeBpm) {
            shapeBpm = bpm
            shapeExponent = when {
                bpm <= 90f -> 0.78f
                bpm >= 170f -> 1.55f
                else -> {
                    val t = ((bpm - 90f) / 80f).coerceIn(0f, 1f)
                    0.78f + t * (1.55f - 0.78f)
                }
            }
        }
        return if (base <= 0f) 0f else base.toDouble().pow(shapeExponent.toDouble()).toFloat()
    }

    // ---- Normal pulse (beat filler off) ----

    /** Normal pulse with the saved map: one per beat in linear mode, every other beat in old style. */
    private fun pulseNormalMap(positionMs: Long): Float {
        val m = map ?: return pulseNormalLive(positionMs)
        val beatMs = m.beatMs
        if (beatMs <= 0.0) return 0f
        // Soft linear mode pulses once per beat; the old style keeps one wide
        // raised-cosine swell per two beats on the real haptic ticks. Both use
        // the same normalised origin as the haptic scheduler.
        val origin = if (anchorBpm > 0f) anchorPosMs else normalizePhase(m.phaseMs, m.bpm)
        // Soft linear mode pulses once per beat; the old style keeps its every-other-beat swell.
        val beatScale = if (AppState.settings.pulseLinear) 1.0 else 0.5
        val cycles = (positionMs.toDouble() - origin) * m.invBeatMs * beatScale
        val phase = cycles - floor(cycles)
        val w = shaped(phase, m.bpm)
        val pos = positionMs.toDouble()
        val energy = m.energyAt(pos).coerceIn(0f, 1f)
        val quiet = m.quietAt(pos).coerceIn(0f, 1f)
        val drop = m.dropAt(pos)
        val live = maxOf(bass * 0.55f, mid * 0.35f, treble * 0.25f)
        val slowCalm = if (m.bpm <= 90f) 0.92f else 1f
        var amp = (0.70f + 0.30f * energy) * slowCalm
        amp *= 1f - quiet * 0.86f
        amp *= 1f + drop * 0.45f
        amp += live * 0.14f * (1f - quiet * 0.85f)
        val crest = (w * amp).coerceIn(0f, 1f)
        // Quiet parts rest: the resting floor also fades away with the quiet mask.
        val floor = NORMAL_FLOOR * (1f - quiet * 0.80f)
        return (floor + (1f - floor) * crest).coerceIn(0f, 1f)
    }

    /** Normal pulse fallback (Accurate pulses off): live tempo grid plus live equaliser levels. */
    private fun pulseNormalLive(positionMs: Long): Float {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return 0f
        if (anchorBeatMs <= 0.0) return 0f
        val beatScale = if (AppState.settings.pulseLinear) 1.0 else 0.5
        val cycles = (positionMs.toDouble() - anchorPosMs) * anchorInvBeatMs * beatScale
        val phase = cycles - floor(cycles)
        val w = shaped(phase, anchorBpm)
        val live = maxOf(bass, mid * 0.75f, treble * 0.55f)
        val amp = 0.78f + 0.22f * live
        val crest = (w * amp).coerceIn(0f, 1f)
        return (NORMAL_FLOOR + (1f - NORMAL_FLOOR) * crest).coerceIn(0f, 1f)
    }

    // ---- Filler pulse (beat filler on) ----

    /** Filler pulse: real beats full strength, filled beats softer, real kicks and drops lift harder. */
    private fun pulseFillerMap(positionMs: Long): Float {
        val m = map ?: return pulseFillerLive(positionMs)
        val beatMs = m.beatMs
        if (beatMs <= 0.0) return 0f
        val pos = positionMs.toDouble()
        // Same normalised beat origin as the haptic scheduler for both engines.
        val origin = if (anchorBpm > 0f) anchorPosMs else normalizePhase(m.phaseMs, m.bpm)
        val beats = (pos - origin) * m.invBeatMs
        val index = floor(beats).toLong()
        val phase = beats - floor(beats)
        val w = shaped(phase, m.bpm)
        val real = (index and 1L) == 0L
        val energy = m.energyAt(pos).coerceIn(0f, 1f)
        val quiet = m.quietAt(pos).coerceIn(0f, 1f)
        val drop = m.dropAt(pos)
        val kick = m.kickAt(pos)
        val live = maxOf(bass * 0.55f, mid * 0.35f, treble * 0.25f)
        val slowCalm = if (m.bpm <= 90f) 0.94f else 1f
        var amp = (0.68f + 0.32f * energy) * slowCalm
        amp *= 1f - quiet * 0.78f
        amp *= 1f + drop * 0.40f
        amp += live * 0.16f * (1f - quiet * 0.85f)
        val beatGain = if (real) 1f else FILL_BEAT_GAIN
        // A real kick between real beats lifts the filled pulse a little, never abrupt.
        val kickLift = kick * amp * (if (real) 0.05f else 0.30f)
        val crest = (w * amp * beatGain + kickLift).coerceIn(0f, 1f)
        val floor = FILL_FLOOR * (1f - quiet * 0.80f)
        return (floor + (1f - floor) * crest).coerceIn(0f, 1f)
    }

    /** Filler pulse fallback (Accurate pulses off): every beat, softer off-beats, live EQ motion. */
    private fun pulseFillerLive(positionMs: Long): Float {
        if (anchorBpm < MIN_BPM || anchorBpm > MAX_BPM) return 0f
        if (anchorBeatMs <= 0.0) return 0f
        val beats = (positionMs.toDouble() - anchorPosMs) * anchorInvBeatMs
        val index = floor(beats).toLong()
        val phase = beats - floor(beats)
        val w = shaped(phase, anchorBpm)
        val real = (index and 1L) == 0L
        val live = maxOf(bass, mid * 0.75f, treble * 0.55f)
        val amp = 0.78f + 0.22f * live
        val beatGain = if (real) 1f else FILL_BEAT_GAIN
        // A gentle live-level bed keeps motion going between beats even without a map.
        val bed = live * 0.10f * (0.4f + 0.6f * w)
        val crest = (w * amp * beatGain + bed).coerceIn(0f, 1f)
        return (FILL_FLOOR + (1f - FILL_FLOOR) * crest).coerceIn(0f, 1f)
    }
}
