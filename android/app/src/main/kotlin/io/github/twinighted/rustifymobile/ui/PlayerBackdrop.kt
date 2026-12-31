package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.SongPalette
import io.github.twinighted.rustifymobile.core.Track

/**
 * Full-screen player wash: the playing song's palette (dominant colour, second
 * accent, dark smoky base) in a quiet misty gradient, with a large blurred copy
 * of the album art bleeding into it from the top. On a song change the colours
 * animate softly from the old palette to the new one. Gradients and the blur
 * node are cached and rebuilt only on size, palette or opacity change.
 */
class PlayerWashView(context: Context) : View(context) {
    private val dm = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint()
    private val dst = RectF()
    private var accent = Ui.GREEN
    private var url: String? = null
    private var bitmap: Bitmap? = null
    private var requestedPx = 0
    private var cachedW = 0
    private var cachedH = 0
    private var cachedDom = 0
    private var cachedSec = 0
    private var cachedBase = 0
    private var cachedGlass = -1f
    private var base: LinearGradient? = null
    private var mist: LinearGradient? = null
    private var glowTop: RadialGradient? = null
    private var glowBottom: RadialGradient? = null
    private var fadeShader: LinearGradient? = null
    private var blurNode: RenderNode? = null
    private var blurNodeDirty = true
    private var idleT = 0f
    private var idle = false
    private var idleAnimator: ValueAnimator? = null

    // Shared animated palette wash state.
    private val wash = PaletteWash()

    fun setTrack(track: Track?, accentColor: Int) {
        if (accent != accentColor) accent = accentColor
        val nextUrl = track?.artUrl.orEmpty()
        if (nextUrl != url) {
            url = nextUrl
            bitmap = null
            blurNode = null
            blurNodeDirty = true
            requestedPx = 0
            if (nextUrl.isNotEmpty() && width > 0) loadArt(nextUrl)
        }
        val saved = if (track != null) ImageLoader.paletteFor(track) else null
        if (track != null) {
            applyPalette(saved, accentColor, animate = saved != null)
            if (saved == null && nextUrl.isNotEmpty()) {
                val key = nextUrl
                ImageLoader.warmPalette(track) { pal ->
                    if (url == key && pal != null) {
                        applyPalette(pal, accentColor, animate = true)
                    }
                }
            }
        } else {
            applyPalette(null, accentColor, animate = false)
        }
        invalidate()
    }

    private fun applyPalette(palette: SongPalette?, fallback: Int, animate: Boolean) {
        wash.apply(palette, fallback, animate && isShown) { rebuild() }
    }

    private fun rebuild() {
        base = null
        mist = null
        glowTop = null
        glowBottom = null
        fadeShader = null
        invalidate()
    }

    /** Dims the wash slightly while paused when AMOLED idle is on; animates once then rests. */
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

    /** Cancels wash and dim animators when hidden (no timer runs in the background). */
    fun stopAnimations() {
        idleAnimator?.cancel()
        idleAnimator = null
        idleT = if (idle) 1f else 0f
        wash.stop { rebuild() }
    }

    fun release() {
        idleAnimator?.cancel()
        idleAnimator = null
        idleT = if (idle) 1f else 0f
        wash.reset()
        blurNode = null
        bitmap = null
        url = null
        requestedPx = 0
        base = null
        mist = null
        glowTop = null
        glowBottom = null
        fadeShader = null
    }

    private fun loadArt(nextUrl: String) {
        val px = 320
        requestedPx = px
        ImageLoader.get(nextUrl, px) { bmp ->
            if (url == nextUrl && requestedPx == px) {
                bitmap = bmp
                blurNodeDirty = true
                blurNode = null
                invalidate()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        base = null
        blurNode = null
        blurNodeDirty = true
        val u = url
        if (!u.isNullOrEmpty() && bitmap == null && requestedPx == 0) loadArt(u)
    }

    private fun buildShaders(w: Int, h: Int) {
        val glass = AppState.settings.glassOpacity.coerceIn(0f, 0.8f)
        val strength = (0.42f + glass * 0.62f).coerceIn(0.38f, 0.92f)
        val dom = wash.dom
        val sec = wash.sec
        val b = wash.base
        val top = Ui.mix(b, dom, (0.34f * strength).coerceIn(0f, 0.55f))
        val upper = Ui.mix(b, Color.BLACK, 0.24f)
        val lower = Ui.mix(b, Color.BLACK, 0.62f)
        base = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(top, upper, lower, Color.BLACK),
            floatArrayOf(0f, 0.34f, 0.72f, 1f), Shader.TileMode.CLAMP
        )
        mist = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                Ui.withAlpha(Ui.lighten(dom, 0.32f), (0.18f * strength).coerceIn(0f, 0.24f)),
                Color.TRANSPARENT,
                Ui.withAlpha(sec, (0.16f * strength).coerceIn(0f, 0.22f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.38f, 0.72f, 1f), Shader.TileMode.CLAMP
        )
        glowTop = RadialGradient(
            w * 0.15f, h * 0.05f, w * 1.20f,
            intArrayOf(
                Ui.withAlpha(Ui.lighten(dom, 0.26f), (0.42f * strength).coerceIn(0f, 0.55f)),
                Ui.withAlpha(dom, (0.10f * strength).coerceIn(0f, 0.18f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        glowBottom = RadialGradient(
            w * 0.92f, h * 0.88f, w * 1.10f,
            intArrayOf(
                Ui.withAlpha(sec, (0.28f * strength).coerceIn(0f, 0.38f)),
                Ui.withAlpha(sec, (0.04f * strength).coerceIn(0f, 0.08f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        // This overlay melts the blurred art into the misty song-colour wash.
        fadeShader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Ui.withAlpha(Ui.mix(b, dom, 0.12f), 0.10f),
                Ui.withAlpha(Ui.darken(dom, 0.55f), (0.26f * strength).coerceIn(0.10f, 0.34f)),
                Ui.withAlpha(Ui.darken(dom, 0.66f), (0.68f * strength).coerceIn(0.30f, 0.80f)),
                Ui.withAlpha(Ui.darken(dom, 0.80f), 0.93f),
                Ui.withAlpha(Color.BLACK, 0.98f)
            ),
            floatArrayOf(0f, 0.22f, 0.42f, 0.62f, 1f), Shader.TileMode.CLAMP
        )
        cachedW = w; cachedH = h; cachedDom = dom; cachedSec = sec; cachedBase = b; cachedGlass = glass
    }

    private fun buildBlurNode(w: Int, h: Int) {
        val bmp = bitmap ?: return
        if (!isHardwareAccelerated || w <= 0 || h <= 0) return
        val node = blurNode ?: RenderNode("player-wash-blur").also { blurNode = it }
        // Only the top square holds art; sizing the node to it avoids a full-screen blur texture.
        val artH = minOf(w, h)
        node.setPosition(0, 0, w, artH)
        val rec = node.beginRecording(w, artH)
        val scale = maxOf(w / bmp.width.toFloat(), artH / bmp.height.toFloat())
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        dst.set((w - dw) / 2f, (artH - dh) / 2f, (w + dw) / 2f, (artH + dh) / 2f)
        rec.drawBitmap(bmp, null, dst, paint)
        node.endRecording()
        val blur = 44f * dm
        node.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP))
        blurNodeDirty = false
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val glass = AppState.settings.glassOpacity
        if (base == null || cachedW != w || cachedH != h || cachedDom != wash.dom || cachedSec != wash.sec || cachedBase != wash.base || cachedGlass != glass) {
            buildShaders(w, h)
        }
        canvas.drawColor(Color.BLACK)
        // 1) Misty song-colour wash base and soft glows.
        paint.shader = base
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = mist
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = glowTop
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = glowBottom
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        // 2) Blurred album art bleeding in from the top, then 3) the translucent fade that
        // melts it into the wash below.
        if (blurNode == null && bitmap != null && blurNodeDirty) buildBlurNode(w, h)
        val bmp = bitmap
        val node = blurNode
        if (bmp != null) {
            if (node != null && canvas.isHardwareAccelerated) {
                canvas.drawRenderNode(node)
            } else {
                val artH = minOf(w, h)
                val scale = maxOf(w / bmp.width.toFloat(), artH / bmp.height.toFloat())
                val dw = bmp.width * scale
                val dh = bmp.height * scale
                dst.set((w - dw) / 2f, (artH - dh) / 2f, (w + dw) / 2f, (artH + dh) / 2f)
                bitmapPaint.alpha = 150
                canvas.drawBitmap(bmp, null, dst, bitmapPaint)
                bitmapPaint.alpha = 255
            }
        }
        paint.shader = fadeShader
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        // AMOLED idle dims the whole wash toward black without a full-screen layer.
        if (idleT > 0.001f) {
            dimPaint.color = Color.argb((idleT * 0.82f * 255f).toInt().coerceIn(0, 210), 0, 0, 0)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dimPaint)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) stopAnimations()
    }

    override fun onDetachedFromWindow() {
        idleAnimator?.cancel()
        idleAnimator = null
        wash.cancel()
        blurNode = null
        super.onDetachedFromWindow()
    }
}

/**
 * Huge edge-to-edge album art at the very top of the player, behind the status
 * bar and cutout. Its lower edge dissolves into the misty wash behind it.
 */
class PlayerHeroArtView(context: Context) : View(context) {
    private val dm = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()
    private var accent = Ui.GREEN
    private var placeholderDom = Ui.GREEN
    private var placeholderBase = fallbackBase(Ui.GREEN)
    private var url: String? = null
    private var bitmap: Bitmap? = null
    private var requestedPx = 0
    private var cachedW = 0
    private var cachedH = 0
    private var cachedDom = 0
    private var cachedBase = 0
    private var cachedTopInset = -1
    private var bgShader: LinearGradient? = null
    private var topScrim: LinearGradient? = null
    private var fadeShader: LinearGradient? = null
    var topInsetPx: Int = 0

    private fun fallbackBase(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 0.5f).coerceIn(0f, 0.55f)
        hsv[2] = 0.10f
        return Color.HSVToColor(hsv)
    }

    fun setTrack(track: Track?, accentColor: Int) {
        accent = accentColor
        val pal = if (track != null) ImageLoader.paletteFor(track) else null
        placeholderDom = pal?.dominant ?: accentColor
        placeholderBase = pal?.base ?: fallbackBase(accentColor)
        val nextUrl = track?.artUrl.orEmpty()
        if (nextUrl != url) {
            url = nextUrl
            bitmap = null
            requestedPx = 0
            if (nextUrl.isNotEmpty() && width > 0 && height > 0) loadArt(nextUrl)
        }
        if (track != null && pal == null && track.artUrl.isNotEmpty()) {
            val key = track.artUrl
            ImageLoader.warmPalette(track) { p ->
                if (url == key && p != null) {
                    placeholderDom = p.dominant
                    placeholderBase = p.base
                    bgShader = null
                    invalidate()
                }
            }
        }
        invalidate()
    }

    fun release() {
        bitmap = null
        url = null
        requestedPx = 0
    }

    private fun loadArt(nextUrl: String) {
        val px = maxOf(width, height).coerceIn(96, 1024)
        requestedPx = px
        ImageLoader.get(nextUrl, px) { bmp ->
            if (url == nextUrl && requestedPx == px) {
                bitmap = bmp
                invalidate()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bgShader = null
        fadeShader = null
        topScrim = null
        val u = url
        if (!u.isNullOrEmpty() && requestedPx != maxOf(w, h).coerceIn(96, 1024)) loadArt(u)
    }

    private fun buildShaders(w: Int, h: Int) {
        val dom = placeholderDom
        val b = placeholderBase
        bgShader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                Ui.mix(b, Ui.lighten(dom, 0.20f), 0.55f),
                Ui.mix(b, dom, 0.32f),
                Ui.mix(b, Color.BLACK, 0.45f)
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        fadeShader = LinearGradient(
            0f, h * 0.60f, 0f, h.toFloat(),
            intArrayOf(Color.BLACK, Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        val scrimEnd = (topInsetPx + 28f * dm).coerceIn(60f * dm, h * 0.42f)
        topScrim = LinearGradient(
            0f, 0f, 0f, scrimEnd,
            intArrayOf(Color.argb(120, 0, 0, 0), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        cachedW = w; cachedH = h; cachedDom = dom; cachedBase = b; cachedTopInset = topInsetPx
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (bgShader == null || fadeShader == null || cachedW != w || cachedH != h || cachedDom != placeholderDom || cachedBase != placeholderBase || cachedTopInset != topInsetPx) {
            buildShaders(w, h)
        }
        val bmp = bitmap
        if (bmp != null) {
            val save = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
            val scale = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat())
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            canvas.drawBitmap(bmp, null, dst, paint)
            fadePaint.shader = fadeShader
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fadePaint)
            fadePaint.shader = null
            canvas.restoreToCount(save)
        } else {
            // Placeholder art is drawn inside the layer so its lower edge fades like real art.
            val save = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
            bgPaint.shader = bgShader
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
            bgPaint.shader = null
            iconPaint.color = Ui.withAlpha(Color.WHITE, 0.38f)
            Icons.draw(canvas, "music", w / 2f, h * 0.46f, w * 0.24f, iconPaint)
            fadePaint.shader = fadeShader
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fadePaint)
            fadePaint.shader = null
            canvas.restoreToCount(save)
        }
        scrimPaint.shader = topScrim
        canvas.drawRect(0f, 0f, w.toFloat(), (topInsetPx + 28f * dm).coerceAtMost(h.toFloat()), scrimPaint)
        scrimPaint.shader = null
    }
}
