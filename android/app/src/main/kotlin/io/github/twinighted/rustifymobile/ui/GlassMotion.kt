package io.github.twinighted.rustifymobile.ui

import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import java.util.WeakHashMap

/**
 * One shared low-rate clock for idle glass motion (slow sheen, glow breathing,
 * rim shimmer). Runs only while the app is resumed and the Animations master
 * switch is on; stops completely when paused, hidden or screen off. Views
 * register weakly so nothing leaks. Press/ripple/burst animations are short
 * one-shot animators driven by the buttons themselves and read the same
 * settings for kind and speed.
 */
object GlassMotion {
    /** Implemented by views with one-shot animators so a pause or the master switch can stop them. */
    interface MotionAware {
        fun onMotionStopped()
        /** Views whose idle frame never changes can skip the 30 Hz redraw. */
        fun needsIdleFrame(): Boolean = true
    }

    private val targets = WeakHashMap<View, Boolean>()
    private var foreground = false
    @Volatile
    private var playing = false
    private var posted = false
    private var lastFrameNs = 0L
    private var lastDrawNs = 0L
    /** Idle slow sheen/breath updates at 30 Hz; pulses and weather stay at full rate. */
    private const val IDLE_DRAW_NS = 33_000_000L

    /** Seconds on the shared animation clock, scaled by the speed setting. */
    @Volatile
    var timeSec: Float = 0f
        private set

    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }

    init {
        // Resume or stop idle motion automatically when a setting changes.
        AppState.addListener { onSettingsChanged() }
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            // Idle glass motion runs only while music plays. A paused app keeps the
            // exact same still look and draws no idle frames.
            if (!idleActive()) {
                posted = false
                return
            }
            if (lastFrameNs != 0L) {
                val dt = ((frameTimeNanos - lastFrameNs) / 1_000_000_000.0).toFloat()
                if (dt > 0f && dt < 0.25f) timeSec += dt * speed()
            }
            lastFrameNs = frameTimeNanos
            // Slow idle glass motion only needs a 30 Hz redraw. Pulses, weather and
            // the display rate stay untouched; this only stops dozens of glass views
            // from redrawing every 120 Hz frame.
            if (lastDrawNs == 0L || frameTimeNanos - lastDrawNs >= IDLE_DRAW_NS) {
                lastDrawNs = frameTimeNanos
                invalidateTargets()
            }
            choreographer.postFrameCallback(this)
        }
    }

    private fun active(): Boolean = foreground && RenderGate.screenOn && AppState.settings.animations

    private fun idleActive(): Boolean = active() && playing

    /** Main thread: playback starts or stops, independent of the pulse switches. */
    fun setPlaying(on: Boolean) {
        if (playing == on) return
        playing = on
        sync()
        if (!on) notifyStopped()
        else invalidateTargets()
    }

    /** Main thread: called from onResume/onPause/onStop and settings changes. */
    fun setForeground(on: Boolean) {
        foreground = on
        sync()
        if (!on) notifyStopped()
    }

    /** Called when the screen turns off or on so idle frames stop even before onPause. */
    fun onScreenStateChanged() {
        sync()
        if (!active()) notifyStopped()
    }

    fun onSettingsChanged() {
        sync()
        if (!active()) notifyStopped()
        if (idleActive()) invalidateTargets()
    }

    private fun notifyStopped() {
        val views = synchronized(targets) { targets.keys.toList() }
        for (v in views) if (v is MotionAware) runCatching { v.onMotionStopped() }
    }

    private fun sync() {
        if (idleActive()) {
            if (!posted) {
                posted = true
                lastFrameNs = 0L
                lastDrawNs = 0L
                choreographer.postFrameCallback(frame)
            }
        } else if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
    }

    fun register(view: View) {
        synchronized(targets) { targets[view] = true }
    }

    fun unregister(view: View) {
        synchronized(targets) { targets.remove(view) }
    }

    private val visibleRects = android.graphics.Rect()

    private fun invalidateTargets() {
        if (!idleActive()) return
        synchronized(targets) {
            for (v in targets.keys) {
                if (v is MotionAware && !v.needsIdleFrame()) continue
                if (!RenderGate.canAnimate(v)) continue
                if (v.isAttachedToWindow && v.getGlobalVisibleRect(visibleRects)) v.invalidate()
            }
        }
    }

    /** True while idle glass motion is allowed to run at all. */
    fun enabled(): Boolean = active()

    fun press(): Boolean = active() && AppState.settings.animPress
    fun ripple(): Boolean = active() && AppState.settings.animRipple
    fun play(): Boolean = active() && AppState.settings.animPlay
    fun skip(): Boolean = active() && AppState.settings.animSkip
    fun transitions(): Boolean = active() && AppState.settings.animTransitions
    fun wash(): Boolean = active() && AppState.settings.animWash

    fun speed(): Float = AppState.settings.animSpeed.coerceIn(0.5f, 2f)

    /** Scales a base duration by the speed setting (2x speed = half duration). */
    fun duration(ms: Long): Long = (ms / speed()).toLong().coerceAtLeast(16L)

}
