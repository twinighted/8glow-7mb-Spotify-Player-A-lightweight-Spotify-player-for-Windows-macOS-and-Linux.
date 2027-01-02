package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.graphics.Color
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.SongPalette

/**
 * Shared animated song-palette wash state for the full-screen background and the
 * full-player backdrop. It owns the current/previous palette colours and the
 * single transition animator, so both views follow the same wash rules:
 * dominant colour, second accent and dark base; a new palette animates softly
 * from what is on screen, or snaps when the wash setting is off or the view is
 * hidden. The caller supplies an onFrame callback to rebuild its gradients.
 */
class PaletteWash {
    var dom: Int = Ui.GREEN
        private set
    var sec: Int = Ui.rotateHue(Ui.GREEN, 26f)
        private set
    var base: Int = fallbackBase(Ui.GREEN)
        private set

    private var fromDom = dom
    private var fromSec = sec
    private var fromBase = base
    private var toDom = dom
    private var toSec = sec
    private var toBase = base
    private var washT = 1f
    private var animator: ValueAnimator? = null
    private var hasTarget = false

    /** True while a palette transition is running its per-frame colour updates. */
    val isAnimating: Boolean get() = animator?.isRunning == true

    /**
     * Applies [palette] (or the fallback colour when null). When [animate] is true,
     * the master/song-wash setting is on and the view is shown, colours glide over
     * 700 ms scaled by the speed setting; otherwise they snap at once.
     */
    fun apply(palette: SongPalette?, fallback: Int, animate: Boolean, onFrame: () -> Unit) {
        val target = palette ?: fallbackPalette(fallback)
        if (!hasTarget) {
            hasTarget = true
            snap(target, onFrame)
            return
        }
        if (target.dominant == toDom && target.accent == toSec && target.base == toBase && washT >= 1f) return
        animator?.cancel()
        animator = null
        // Cover-colour drift follows the VFX setting; when it is off, colours snap.
        val driftOn = AppState.settings.vfxColorDrift && AppState.settings.glassVfxMode != "off"
        if (!animate || !GlassMotion.wash() || !driftOn || !RenderGate.foreground || !RenderGate.screenOn) {
            snap(target, onFrame)
            return
        }
        // Start from what is on screen right now, even mid-transition.
        val t = washT.coerceIn(0f, 1f)
        fromDom = Ui.mix(fromDom, toDom, t)
        fromSec = Ui.mix(fromSec, toSec, t)
        fromBase = Ui.mix(fromBase, toBase, t)
        toDom = target.dominant
        toSec = target.accent
        toBase = target.base
        dom = fromDom
        sec = fromSec
        base = fromBase
        washT = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(700L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                washT = it.animatedValue as Float
                dom = Ui.mix(fromDom, toDom, washT)
                sec = Ui.mix(fromSec, toSec, washT)
                base = Ui.mix(fromBase, toBase, washT)
                onFrame()
            }
            start()
        }
    }

    private fun snap(target: SongPalette, onFrame: () -> Unit) {
        toDom = target.dominant
        toSec = target.accent
        toBase = target.base
        dom = toDom
        sec = toSec
        base = toBase
        fromDom = dom
        fromSec = sec
        fromBase = base
        washT = 1f
        onFrame()
    }

    /** Cancels motion and snaps to the last target colours (window hidden / screen off). */
    fun stop(onFrame: () -> Unit) {
        animator?.cancel()
        animator = null
        if (washT < 1f) {
            dom = toDom
            sec = toSec
            base = toBase
            fromDom = dom
            fromSec = sec
            fromBase = base
            washT = 1f
        }
        onFrame()
    }

    fun cancel() {
        animator?.cancel()
        animator = null
    }

    /** Full reset when the player closes (no song loaded). */
    fun reset() {
        cancel()
        hasTarget = false
        dom = Ui.GREEN
        sec = Ui.rotateHue(Ui.GREEN, 26f)
        base = fallbackBase(Ui.GREEN)
        fromDom = dom; fromSec = sec; fromBase = base
        toDom = dom; toSec = sec; toBase = base
        washT = 1f
    }

    companion object {
        fun fallbackBase(color: Int): Int {
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(color, hsv)
            hsv[1] = (hsv[1] * 0.5f).coerceIn(0f, 0.55f)
            hsv[2] = 0.10f
            return android.graphics.Color.HSVToColor(hsv)
        }

        fun fallbackPalette(color: Int): SongPalette =
            SongPalette(color, Ui.mix(Ui.lighten(color, 0.22f), Ui.rotateHue(color, 24f), 0.5f), fallbackBase(color))
    }
}

/** Caches the Insane-mode boosted palette colours so draw calls skip HSV conversion. */
internal class PaletteColorCache {
    var dom: Int = Ui.GREEN
        private set
    var sec: Int = Ui.rotateHue(Ui.GREEN, 26f)
        private set
    private var srcDom = 0
    private var srcSec = 0
    private var mode = ""
    private val hsv = FloatArray(3)

    fun update(rawDom: Int, rawSec: Int, nextMode: String, factor: Float) {
        if (mode == nextMode && srcDom == rawDom && srcSec == rawSec) return
        mode = nextMode; srcDom = rawDom; srcSec = rawSec
        dom = if (nextMode == "insane") saturated(rawDom, factor) else rawDom
        sec = if (nextMode == "insane") saturated(rawSec, factor) else rawSec
    }

    private fun saturated(color: Int, factor: Float): Int {
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * factor).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * (1f + (factor - 1f) * 0.35f)).coerceIn(0f, 1f)
        return Color.HSVToColor(hsv)
    }
}
