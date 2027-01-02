package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.SongPalette

class SongBackgroundView(context: Context) : View(context) {
    var accent: Int = Ui.GREEN
        private set
    var dim: Float = 0.55f
    private var idleT = 0f
    private var idleAnimator: ValueAnimator? = null
    private var idle = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimVeil = Paint()
    private var base: Shader? = null
    private var glowTop: Shader? = null
    private var glowBottom: Shader? = null
    private var glowMid: Shader? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedDom = 0
    private var cachedSec = 0
    private var cachedBase = 0
    private var cachedGlass = -1f
    private var cachedMode = ""
    private val hsv = FloatArray(3)

    // Shared animated palette wash state.
    private val wash = PaletteWash()

    fun applyAccent(color: Int) {
        applyPalette(null, color)
    }

    /**
     * Applies a song palette. A non-null palette uses its dominant colour, second
     * accent and dark base. Animation runs only when the background-wash setting
     * is on and the view is in the foreground.
     */
    fun applyPalette(palette: SongPalette?, fallback: Int) {
        wash.apply(palette, fallback, animate = isShown) {
            accent = wash.dom
            rebuild()
        }
    }

    private fun rebuild() {
        base = null
        invalidate()
    }

    fun setIdle(isIdle: Boolean, animate: Boolean) {
        if (idle == isIdle) return
        idle = isIdle
        val target = if (isIdle) 1f else 0f
        if (!animate || !GlassMotion.enabled()) {
            idleAnimator?.cancel()
            idleT = target
            invalidate()
            return
        }
        idleAnimator?.cancel()
        idleAnimator = ValueAnimator.ofFloat(idleT, target).apply {
            duration = GlassMotion.duration(320L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                idleT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun snapIdle(isIdle: Boolean) = setIdle(isIdle, false)

    /** Cancels wash and idle animators (window hidden / screen off); snaps to the final colours. */
    fun stopAnimations() {
        idleAnimator?.cancel(); idleAnimator = null
        idleT = if (idle) 1f else 0f
        base = null
        wash.stop {
            accent = wash.dom
            base = null
        }
    }

    private fun buildShaders(w: Int, h: Int) {
        val s = AppState.settings
        val glass = s.glassOpacity.coerceIn(0f, 0.8f)
        val mode = s.glassVfxMode
        val vfx = when (mode) {
            "insane" -> 1.40f
            "off" -> 0.70f
            else -> 1.06f
        }
        // Animated overlay strength follows the Glass & overlay transparency value.
        val strength = ((0.42f + glass * 0.62f) * vfx).coerceIn(0.28f, 1f)
        val dom = if (mode == "insane") saturated(wash.dom, 1.26f) else wash.dom
        val sec = if (mode == "insane") saturated(wash.sec, 1.26f) else wash.sec
        val b = wash.base
        val top = Ui.mix(b, dom, (0.34f * strength).coerceIn(0f, 0.55f))
        val mid = Ui.mix(b, Color.BLACK, 0.28f)
        val deep = Ui.mix(b, Color.BLACK, 0.66f)
        base = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(top, mid, deep, Color.BLACK),
            floatArrayOf(0f, 0.38f, 0.72f, 1f), Shader.TileMode.CLAMP
        )
        glowTop = RadialGradient(
            w * 0.18f, h * 0.12f, w * 1.15f,
            intArrayOf(
                Ui.withAlpha(Ui.lighten(dom, 0.22f), (0.48f * strength).coerceIn(0f, 0.60f)),
                Ui.withAlpha(dom, (0.12f * strength).coerceIn(0f, 0.22f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        glowBottom = RadialGradient(
            w * 0.92f, h * 0.86f, w * 1.05f,
            intArrayOf(
                Ui.withAlpha(sec, (0.34f * strength).coerceIn(0f, 0.45f)),
                Ui.withAlpha(sec, (0.05f * strength).coerceIn(0f, 0.10f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        glowMid = RadialGradient(
            w * 0.55f, h * 0.42f, w * 0.95f,
            intArrayOf(
                Ui.withAlpha(dom, (0.14f * strength).coerceIn(0f, 0.22f)),
                Color.TRANSPARENT
            ),
            null, Shader.TileMode.CLAMP
        )
        cachedW = w; cachedH = h; cachedDom = dom; cachedSec = sec; cachedBase = b; cachedGlass = glass; cachedMode = mode
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val settings = AppState.settings
        val glass = settings.glassOpacity
        val mode = settings.glassVfxMode
        val dom = if (mode == "insane") saturated(wash.dom, 1.26f) else wash.dom
        val sec = if (mode == "insane") saturated(wash.sec, 1.26f) else wash.sec
        if (base == null || cachedW != w || cachedH != h || cachedDom != dom || cachedSec != sec || cachedBase != wash.base || cachedGlass != glass || cachedMode != mode) {
            buildShaders(w, h)
        }
        canvas.drawColor(Color.BLACK)
        val vis = 1f - idleT
        val fxAllowed = RenderGate.effectsAllowed(this)
        if (vis > 0.005f) {
            val s = canvas.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (vis * 255f).toInt())
            paint.shader = base
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            if (fxAllowed) {
                paint.shader = glowTop
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = glowBottom
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = glowMid
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            }
            paint.shader = null
            // Backdrop dim: 50% is the original look; higher adds a dark veil, lower a soft colour lift.
            val dim = AppState.settings.backdropDim.coerceIn(0f, 1f)
            if (dim > 0.505f) {
                dimVeil.color = Color.argb((((dim - 0.5f) * 2f * 0.62f) * 255f).toInt().coerceIn(0, 180), 0, 0, 0)
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dimVeil)
            } else if (dim < 0.495f) {
                dimVeil.color = Ui.withAlpha(wash.dom, ((0.5f - dim) * 2f * 0.26f).coerceIn(0f, 0.30f))
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dimVeil)
            }
            canvas.restoreToCount(s)
        }
        // When idle with AMOLED on, the screen is True Black: no ember, so AMOLED pixels stay off.
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) stopAnimations()
    }

    override fun onDetachedFromWindow() {
        wash.cancel()
        idleAnimator?.cancel()
        idleAnimator = null
        super.onDetachedFromWindow()
    }

    private fun saturated(color: Int, factor: Float): Int {
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * factor).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * (1f + (factor - 1f) * 0.35f)).coerceIn(0f, 1f)
        return Color.HSVToColor(hsv)
    }
}
