package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import java.util.WeakHashMap

/**
 * One shared beat clock for glass outlines. It runs frame callbacks only while
 * playback is visible, playing, the setting is on and a BPM is known. Paused,
 * hidden, screen off or no tempo stops the callback completely and resets the
 * glow. Views register weakly when attached, so nothing leaks.
 */
object BpmPulse {
    private val targets = WeakHashMap<View, Boolean>()
    private var active = false
    private var bpm = 0f
    private var provider: (() -> Long)? = null
    private var posted = false
    private var lastPulseNs = 0L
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
            // About 30 pulses per second: smooth enough for a beat glow and half the redraw cost
            // of a 60 Hz screen (a quarter on a 120 Hz phone).
            if (lastPulseNs == 0L || frameTimeNanos - lastPulseNs >= PULSE_INTERVAL_NS) {
                lastPulseNs = frameTimeNanos
                val position = provider?.invoke() ?: 0L
                val next = pulseAt(bpm, position)
                val old = value
                val now = if (old == 0f && next < 0.01f) 0f else if (old > 0f && next < 0.01f) 0f else next
                if (now != old) {
                    value = now
                    invalidateTargets()
                }
            }
            choreographer.postFrameCallback(this)
        }
    }

    fun register(view: View) {
        synchronized(targets) { targets[view] = true }
    }

    fun unregister(view: View) {
        synchronized(targets) { targets.remove(view) }
    }

    /** Starts or updates the beat clock; any bad tempo stops it. Main thread only. */
    fun start(bpmNow: Float, position: () -> Long) {
        if (!bpmNow.isFinite() || bpmNow < 40f || bpmNow > 220f) {
            stop()
            return
        }
        val changed = !active || Math.abs(bpm - bpmNow) > 0.05f
        bpm = bpmNow
        provider = position
        if (!active) {
            active = true
            lastPulseNs = 0L
            value = pulseAt(bpmNow, position())
            if (!posted) {
                posted = true
                choreographer.postFrameCallback(frame)
            }
        } else if (changed) {
            lastPulseNs = 0L
            value = pulseAt(bpmNow, position())
        }
    }

    /** Stops all callbacks and clears the glow on every attached glass view. */
    fun stop() {
        if (!active && !posted && value == 0f) return
        active = false
        lastPulseNs = 0L
        value = 0f
        provider = null
        if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
        invalidateTargets()
    }

    private fun invalidateTargets() {
        // Iterating the weak map under its lock avoids allocating a list every pulse.
        synchronized(targets) {
            for (v in targets.keys) if (v.isAttachedToWindow && v.isShown) v.invalidate()
        }
    }

    /** Smooth on-beat pulse: 1 at the beat, easing down to 0 before the next one. */
    private const val PULSE_INTERVAL_NS = 32_000_000L

    fun pulseAt(bpmNow: Float, positionMs: Long): Float {
        if (!bpmNow.isFinite() || bpmNow < 40f || bpmNow > 220f) return 0f
        val beatMs = 60_000.0 / bpmNow.toDouble()
        val phase = ((positionMs.coerceAtLeast(0L).toDouble() % beatMs) / beatMs).toFloat()
        val env = (1f - phase).coerceIn(0f, 1f)
        return env * env * (3f - 2f * env)
    }
}
