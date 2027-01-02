package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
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
    // Half-size cache of the finished background. The background is only smooth
    // gradients on black, so one bilinear bitmap looks the same and replaces five
    // full-screen shader fills on every redraw. It is rebuilt only when colours,
    // settings, size or idle state change.
    private var cache: Bitmap? = null
    private var cacheDirty = true
    private var cacheW = 0
    private var cacheH = 0
    private var cacheDom = 0
    private var cacheSec = 0
    private var cacheBase = 0
    private var cacheRawDom = 0
    private var cacheGlass = -1f
    private var cacheMode = ""
    private var cacheDim = -1f
    private var cacheFx = false
    private val cacheRect = RectF()
    private val cachePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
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
    private val palette = PaletteColorCache()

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
        cacheDirty = true
        if (RenderGate.foreground) invalidate()
    }

    private fun dropCache() {
        cache?.let { if (!it.isRecycled) it.recycle() }
        cache = null
        cacheDirty = true
    }

    /** Public hook so the activity can free the cached background on memory trim. */
    fun releaseCache() = dropCache()

    fun setIdle(isIdle: Boolean, animate: Boolean) {
        if (idle == isIdle) return
        idle = isIdle
        val target = if (isIdle) 1f else 0f
        cacheDirty = true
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
            cacheDirty = true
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
        palette.update(wash.dom, wash.sec, mode, 1.26f)
        val dom = palette.dom
        val sec = palette.sec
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

    /** Draws the full opaque background layers (base, glows and optional dim). */
    private fun drawLayers(canvas: Canvas, w: Int, h: Int, fxAllowed: Boolean, rawDom: Int, dim: Float) {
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
        if (dim > 0.505f) {
            dimVeil.color = Color.argb((((dim - 0.5f) * 2f * 0.62f) * 255f).toInt().coerceIn(0, 180), 0, 0, 0)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dimVeil)
        } else if (dim < 0.495f) {
            dimVeil.color = Ui.withAlpha(rawDom, ((0.5f - dim) * 2f * 0.26f).coerceIn(0f, 0.30f))
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dimVeil)
        }
    }

    private fun ensureCache(w: Int, h: Int, dom: Int, sec: Int, rawDom: Int, glass: Float, mode: String, dim: Float, fxAllowed: Boolean): Bitmap? {
        val bw = ((w + 1) / 2).coerceAtLeast(1)
        val bh = ((h + 1) / 2).coerceAtLeast(1)
        if (!cacheDirty && cache != null && !cache!!.isRecycled && cacheW == w && cacheH == h &&
            cacheDom == dom && cacheSec == sec && cacheBase == wash.base && cacheRawDom == rawDom &&
            cacheGlass == glass && cacheMode == mode && cacheDim == dim && cacheFx == fxAllowed) return cache
        var bmp = cache
        if (bmp == null || bmp.isRecycled || bmp.width != bw || bmp.height != bh) {
            bmp?.let { if (!it.isRecycled) it.recycle() }
            bmp = runCatching { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
            cache = bmp
        }
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        val save = c.save()
        c.scale(bw.toFloat() / w.toFloat(), bh.toFloat() / h.toFloat())
        drawLayers(c, w, h, fxAllowed, rawDom, dim)
        c.restoreToCount(save)
        cacheW = w; cacheH = h; cacheDom = dom; cacheSec = sec; cacheBase = wash.base
        cacheRawDom = rawDom; cacheGlass = glass; cacheMode = mode; cacheDim = dim; cacheFx = fxAllowed
        cacheDirty = false
        return bmp
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val settings = AppState.settings
        val glass = settings.glassOpacity
        val mode = settings.glassVfxMode
        val rawDom = wash.dom
        val rawSec = wash.sec
        palette.update(rawDom, rawSec, mode, 1.26f)
        val dom = palette.dom
        val sec = palette.sec
        if (base == null || cachedW != w || cachedH != h || cachedDom != dom || cachedSec != sec || cachedBase != wash.base || cachedGlass != glass || cachedMode != mode) {
            buildShaders(w, h)
        }
        val vis = 1f - idleT
        val fxAllowed = RenderGate.effectsAllowed(this)
        if (vis <= 0.005f) {
            // When idle with AMOLED on, the screen is True Black: no ember, so AMOLED pixels stay off.
            canvas.drawColor(Color.BLACK)
            return
        }
        val dim = settings.backdropDim.coerceIn(0f, 1f)
        // During the short idle fade or palette wash draw straight; at rest use the
        // cached half-size background as one opaque bitmap.
        if (vis >= 0.999f && !wash.isAnimating) {
            val bmp = ensureCache(w, h, dom, sec, rawDom, glass, mode, dim, fxAllowed)
            if (bmp != null) {
                cacheRect.set(0f, 0f, w.toFloat(), h.toFloat())
                cachePaint.alpha = 255
                canvas.drawBitmap(bmp, null, cacheRect, cachePaint)
                return
            }
        }
        // Direct path: the base gradient is opaque, so no separate black clear is
        // needed at full opacity; no full-screen offscreen layer is used either.
        val alpha255 = (vis * 255f).toInt()
        if (alpha255 < 255) canvas.drawColor(Color.BLACK)
        val layer = if (alpha255 >= 255) 0 else canvas.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), alpha255)
        drawLayers(canvas, w, h, fxAllowed, rawDom, dim)
        if (layer != 0) canvas.restoreToCount(layer)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            stopAnimations()
            dropCache()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) dropCache() else cacheDirty = true
    }

    override fun onDetachedFromWindow() {
        wash.cancel()
        idleAnimator?.cancel()
        idleAnimator = null
        dropCache()
        super.onDetachedFromWindow()
    }

}
