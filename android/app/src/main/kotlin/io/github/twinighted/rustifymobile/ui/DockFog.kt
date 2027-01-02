package io.github.twinighted.rustifymobile.ui

/**
 * Shared state for the AB dock fog. The weather layer updates the on/off state
 * and opacity, then advances a slow clock while the fog is active. The dock pill
 * is the only place that draws it, clipped to its own rounded shape, so no
 * rectangular fog band can appear outside the pill.
 */
object DockFog {
    @Volatile
    var enabled: Boolean = false
        private set

    @Volatile
    var opacity: Float = 0f
        private set

    /** True while the wet-glass sheen is allowed inside the dock pill. */
    @Volatile
    var wet: Boolean = false
        private set

    /** Slow clock in seconds for the drifting wisps inside the pill. */
    @Volatile
    var timeSec: Float = 0f
        private set

    /** Main thread hook set by MainActivity to repaint the dock pill. */
    var onFrame: (() -> Unit)? = null

    fun update(on: Boolean, opacityNow: Float, wetNow: Boolean = false) {
        enabled = on
        opacity = if (on) opacityNow.coerceIn(0f, 1f) else 0f
        wet = wetNow
        if (!on) timeSec = 0f
    }

    /** Advances the fog clock and asks the dock to redraw; called from the weather frame. */
    fun tick(dtSec: Float) {
        if (!enabled) return
        timeSec = (timeSec + dtSec.coerceIn(0f, 0.05f)) % 3600f
        runCatching { onFrame?.invoke() }
    }

    fun reset() {
        enabled = false
        opacity = 0f
        wet = false
        timeSec = 0f
    }
}
