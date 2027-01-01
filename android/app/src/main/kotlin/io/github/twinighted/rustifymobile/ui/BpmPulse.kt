package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import java.util.WeakHashMap

/**
 * One shared beat clock for glass outlines, text, thumbnails and haptics.
 * It runs frame callbacks only while playback is visible, playing, the setting
 * is on and a tempo is known. Paused, hidden, screen off or no tempo stops the
 * callback completely and resets the glow. Views register weakly when attached.
 *
 * The beat phase comes from the real playback position (not wall time), so the
 * pulse stays locked after seeks, pauses and long sessions. Tempos from 40 to
 * 600 BPM are supported (click tracks and fast breakcore included). Above
 * 200 BPM the optional haptic tick skips every other beat so it stays one
 * soft tick per pulse pair and never turns into a buzz.
 */
object BpmPulse {
    private val targets = WeakHashMap<View, () -> Boolean>()
    private val alwaysOn: () -> Boolean = { true }
    private val textTargets = WeakHashMap<View, Boolean>()
    private val visibleRects = android.graphics.Rect()
    private var active = false
    private var bpm = 0f
    private var provider: (() -> Long)? = null
    private var posted = false
    private var lastPulseNs = 0L
    private var lastBeatIndex = -1L
    private var lastTickAtMs = 0L

    /** Optional one-shot beat callback (used for the soft haptic tick). Main thread. */
    var onBeat: (() -> Unit)? = null

    @Volatile
    var value: Float = 0f
        private set

    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!active) {
                posted = false
                return
            }
            // About 30 pulses per second at normal tempos to keep redraw cost low; above
            // 280 BPM (a beat shorter than about 214 ms) step up to about 60 per second so
            // 600 BPM beats still land on time.
            val intervalNs = if (bpm > 280f) FAST_PULSE_INTERVAL_NS else PULSE_INTERVAL_NS
            if (lastPulseNs == 0L || frameTimeNanos - lastPulseNs >= intervalNs) {
                lastPulseNs = frameTimeNanos
                val position = provider?.invoke() ?: 0L
                // Visual pulse work runs only when the visual pulse switches are on.
                // With only Haptic pulse on, the clock still ticks but no view is redrawn.
                val visual = AppState.settings.animations && AppState.settings.bpmPulse
                if (visual) {
                    val next = pulseAt(bpm, position)
                    val old = value
                    val now = if (old == 0f && next < 0.01f) 0f else if (old > 0f && next < 0.01f) 0f else next
                    if (now != old) {
                        value = now
                        invalidateTargets()
                    }
                } else if (value != 0f) {
                    value = 0f
                    invalidateTargets()
                }
                fireBeatIfNeeded(position)
            }
            choreographer.postFrameCallback(this)
        }
    }

    /** Fires the optional haptic tick only on a real new beat while playing and enabled. */
    private fun fireBeatIfNeeded(positionMs: Long) {
        if (!active || !AppState.settings.pulseHaptic) return
        if (!io.github.twinighted.rustifymobile.core.BeatHaptic.available()) return
        val beatMs = 60_000.0 / bpm.toDouble()
        val index = Math.floor(positionMs.coerceAtLeast(0L).toDouble() / beatMs).toLong()
        if (index == lastBeatIndex) return
        val first = lastBeatIndex < 0L
        val nearBeat = (positionMs.coerceAtLeast(0L).toDouble() % beatMs) < beatMs * 0.45
        lastBeatIndex = index
        if (first || !nearBeat) return
        // Above 200 BPM skip every other beat so the tick stays one clear pulse
        // (at 600 BPM this is one tick every 200 ms) and never becomes a buzz.
        if (bpm > 200f && index % 2L != 0L) return
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed - lastTickAtMs < 40L) return
        lastTickAtMs = nowElapsed
        runCatching { onBeat?.invoke() }
    }

    /** Registers a view; `gate` lets a view skip redraws while its own pulse switch is off. */
    fun register(view: View, gate: (() -> Boolean)? = null) {
        synchronized(targets) { targets[view] = gate ?: alwaysOn }
    }

    fun unregister(view: View) {
        synchronized(targets) { targets.remove(view) }
    }

    /** Text labels that only redraw on the beat while Settings > All-text pulse is on. */
    fun registerPulseText(view: View) {
        synchronized(textTargets) { textTargets[view] = true }
    }

    fun unregisterPulseText(view: View) {
        synchronized(textTargets) { textTargets.remove(view) }
    }

    /** Starts or updates the beat clock; any bad tempo stops it. Main thread only. */
    fun start(bpmNow: Float, position: () -> Long) {
        if (!bpmNow.isFinite() || bpmNow < MIN_BPM || bpmNow > MAX_BPM) {
            stop()
            return
        }
        val changed = !active || Math.abs(bpm - bpmNow) > 0.05f
        bpm = bpmNow
        provider = position
        if (!active) {
            active = true
            lastPulseNs = 0L
            lastBeatIndex = -1L
            lastTickAtMs = 0L
            val pos = position()
            value = pulseAt(bpmNow, pos)
            val beatMs = 60_000.0 / bpmNow.toDouble()
            lastBeatIndex = Math.floor(pos.coerceAtLeast(0L).toDouble() / beatMs).toLong()
            if (!posted) {
                posted = true
                choreographer.postFrameCallback(frame)
            }
        } else if (changed) {
            lastPulseNs = 0L
            lastBeatIndex = -1L
            value = pulseAt(bpmNow, position())
        }
    }

    /** Stops all callbacks and clears the glow on every attached glass view. */
    fun stop() {
        if (!active && !posted && value == 0f) return
        runCatching { io.github.twinighted.rustifymobile.core.BeatHaptic.cancel() }
        active = false
        lastPulseNs = 0L
        lastBeatIndex = -1L
        value = 0f
        provider = null
        if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
        invalidateTargets(forceAll = true)
    }

    private fun invalidateTargets(forceAll: Boolean = false) {
        // Skip views that are detached, hidden or scrolled off-screen so no button or
        // label keeps drawing frames outside the visible window.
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

    private const val PULSE_INTERVAL_NS = 32_000_000L
    private const val FAST_PULSE_INTERVAL_NS = 16_000_000L
    private const val MIN_BPM = 40f
    private const val MAX_BPM = 600f

    /** Smooth on-beat pulse: 1 at the beat, easing down to 0 before the next one. */
    fun pulseAt(bpmNow: Float, positionMs: Long): Float {
        if (!bpmNow.isFinite() || bpmNow < MIN_BPM || bpmNow > MAX_BPM) return 0f
        val beatMs = 60_000.0 / bpmNow.toDouble()
        val phase = ((positionMs.coerceAtLeast(0L).toDouble() % beatMs) / beatMs).toFloat()
        val env = (1f - phase).coerceIn(0f, 1f)
        return env * env * (3f - 2f * env)
    }

    /** Beat length for tempo, clamped to the supported range. */
    fun beatDurationMs(bpmNow: Float): Double = 60_000.0 / bpmNow.coerceIn(MIN_BPM, MAX_BPM).toDouble()
}
