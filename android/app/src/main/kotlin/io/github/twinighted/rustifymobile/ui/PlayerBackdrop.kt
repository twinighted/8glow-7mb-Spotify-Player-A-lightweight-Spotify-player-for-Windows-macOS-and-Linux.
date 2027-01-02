package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.SongPalette
import io.github.twinighted.rustifymobile.core.Track
import kotlin.math.roundToInt

/**
 * Full-screen player backdrop: the playing song's own cover art stretched edge
 * to edge behind the whole player, blurred by drawing a cached 96 px bitmap
 * scaled up with bilinear filtering, then dimmed with a dark readable veil and
 * soft song-colour glows. No live blur runs per frame. The small bitmap comes
 * from the art cache; release() drops this player's reference when it closes.
 */
class PlayerBackdropView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint()
    private val driftPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** When true this view draws only the soft blurred band behind the bottom controls. */
    var bottomBandOnly: Boolean = false
    var bottomBandTop: Float = 0.60f
    /** Draw the bottom blur band (can be off while the insane drift overlay is still on). */
    var drawBottomBand: Boolean = true
    /** Draw drifting, blended copies of the thumbnail across the whole screen. */
    var insaneOverlay: Boolean = false
    private var insaneT = 0f
    private var insaneAnimator: ValueAnimator? = null

    /** Starts or stops the Insane background drift; runs only while the player is visible. */
    fun setInsaneActive(active: Boolean) {
        if (active) {
            if (insaneAnimator != null) return
            insaneAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 11000L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener { va ->
                    insaneT = va.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            insaneAnimator?.cancel()
            insaneAnimator = null
            insaneT = 0f
            invalidate()
        }
    }

    private fun drawInsaneDrift(canvas: Canvas, w: Float, h: Float) {
        val bmp = bitmap ?: return
        if (AppState.settings.glassVfxMode != "insane" || !AppState.settings.insaneBackground) return
        val t = insaneT
        val scale0 = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat())
        // Two soft copies of the playing thumbnail drift across each other and the
        // screen, blending their colours with the song palette.
        for (i in 0 until 2) {
            val phase = t + i * 0.5f
            val sc = scale0 * (1.45f + 0.20f * phase)
            val dw = bmp.width * sc
            val dh = bmp.height * sc
            val dx = ((phase - 0.5f) * w * 0.34f) + (if (i == 0) -w * 0.08f else w * 0.10f)
            val dy = ((0.5f - phase) * h * 0.18f)
            dst.set(w / 2f - dw / 2f + dx, h / 2f - dh / 2f + dy, w / 2f + dw / 2f + dx, h / 2f + dh / 2f + dy)
            driftPaint.alpha = if (i == 0) 54 else 42
            canvas.drawBitmap(bmp, null, dst, driftPaint)
        }
        driftPaint.alpha = 255
        // A moving song-colour light sweeps across the blended thumbnails. The gradient
        // shape stays cached and only its matrix moves, so no shader is allocated per frame.
        val sweepX = (t * 1.3f - 0.15f) * w
        val sweepY = h * (0.35f + 0.20f * (1f - t))
        if (sweepShader == null || sweepW != w || sweepH != h || sweepDom != wash.dom || sweepSec != wash.sec) {
            sweepW = w; sweepH = h; sweepDom = wash.dom; sweepSec = wash.sec
            sweepShader = RadialGradient(
                0f, 0f, w * 0.72f,
                intArrayOf(Ui.withAlpha(wash.dom, 0.20f), Ui.withAlpha(wash.sec, 0.08f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
        }
        sweepMatrix.setTranslate(sweepX, sweepY)
        sweepShader?.setLocalMatrix(sweepMatrix)
        driftPaint.shader = sweepShader
        canvas.drawRect(0f, 0f, w, h, driftPaint)
        driftPaint.shader = null
    }
    private val dst = RectF()
    private val sweepMatrix = Matrix()
    private var sweepShader: RadialGradient? = null
    private var sweepW = 0f
    private var sweepH = 0f
    private var sweepDom = 0
    private var sweepSec = 0
    private var bandShader: LinearGradient? = null
    private var bandTop = -1f
    private var bandH = 0
    private val hsv = FloatArray(3)
    private var url: String? = null
    private var bitmap: Bitmap? = null
    private var requestedPx = 0
    private var cachedW = 0
    private var cachedH = 0
    private var cachedDom = 0
    private var cachedSec = 0
    private var cachedBase = 0
    private var cachedGlass = -1f
    private var cachedDim = -1f
    private var cachedMode = ""
    private var cachedVfx = -1
    private var base: LinearGradient? = null
    private var mist: LinearGradient? = null
    private var glowTop: RadialGradient? = null
    private var glowBottom: RadialGradient? = null
    private var fadeShader: LinearGradient? = null
    private var idleT = 0f
    private var idle = false
    private var playing = false
    private var idleAnimator: ValueAnimator? = null

    // Shared animated palette wash state.
    private val wash = PaletteWash()

    fun setTrack(track: Track?, accentColor: Int) {
        val nextUrl = track?.artUrl.orEmpty()
        if (nextUrl != url) {
            url = nextUrl
            // Keep the last blurred cover on screen until the new one arrives: this
            // removes the black/white flash when the song changes.
            requestedPx = 0
            if (nextUrl.isEmpty()) bitmap = null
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

    /** Palette colour transitions run only while audio is playing and the player is visible. */
    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        if (!value) {
            // Pause cancels any running palette transition so nothing ticks while paused.
            wash.stop { rebuild() }
            idleAnimator?.cancel()
            idleAnimator = null
        }
    }

    private fun applyPalette(palette: SongPalette?, fallback: Int, animate: Boolean) {
        wash.apply(palette, fallback, animate && isShown && playing) { rebuild() }
    }

    private fun rebuild() {
        base = null
        mist = null
        glowTop = null
        glowBottom = null
        fadeShader = null
        sweepShader = null
        bandShader = null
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
        insaneAnimator?.cancel()
        insaneAnimator = null
        idleAnimator?.cancel()
        idleAnimator = null
        idleT = if (idle) 1f else 0f
        wash.reset()
        playing = false
        bitmap = null
        url = null
        requestedPx = 0
        base = null
        mist = null
        glowTop = null
        glowBottom = null
        fadeShader = null
        sweepShader = null
        bandShader = null
    }

    private fun loadArt(nextUrl: String) {
        // Small downscaled bitmap from the shared art cache: upscaled with bilinear
        // filtering it is already soft, so no RenderEffect blur is needed per frame.
        val px = 96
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
        base = null
        mist = null
        glowTop = null
        glowBottom = null
        fadeShader = null
        sweepShader = null
        bandShader = null
        val u = url
        if (!u.isNullOrEmpty() && bitmap == null && requestedPx == 0) loadArt(u)
    }

    private fun buildShaders(w: Int, h: Int) {
        val settings = AppState.settings
        val glass = settings.glassOpacity.coerceIn(0f, 0.8f)
        val dim = settings.backdropDim.coerceIn(0f, 1f)
        val mode = settings.glassVfxMode
        val vfxKey = (if (settings.vfxBassRim) 1 else 0) or
            (if (settings.vfxColorDrift) 2 else 0) or
            (if (settings.vfxPlayFade) 4 else 0)
        // 50% is the original look; lower keeps the backdrop brighter, higher darker.
        val dimK = 0.42f + dim * 1.16f
        fun dimmed(alpha: Float): Float = (alpha * dimK).coerceIn(0f, 1f)
        val vfx = when (mode) {
            "insane" -> 1.42f
            "off" -> 0.72f
            else -> 1.08f
        }
        val strength = ((0.42f + glass * 0.62f) * vfx).coerceIn(0.30f, 1f)
        val dom = if (mode == "insane") saturated(wash.dom, 1.28f) else wash.dom
        val sec = if (mode == "insane") saturated(wash.sec, 1.28f) else wash.sec
        val b = wash.base
        // Dark readable veil over the full-screen art: light at the top, deep at the bottom.
        base = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Ui.withAlpha(Ui.mix(b, dom, 0.20f), dimmed((0.14f + 0.10f * strength).coerceIn(0.14f, 0.24f))),
                Ui.withAlpha(b, dimmed((0.32f + 0.16f * strength).coerceIn(0.32f, 0.46f))),
                Ui.withAlpha(Ui.darken(b, 0.45f), dimmed((0.62f + 0.10f * strength).coerceIn(0.62f, 0.72f))),
                Ui.withAlpha(Ui.darken(b, 0.72f), dimmed(0.88f)),
                Ui.withAlpha(Color.BLACK, dimmed(0.96f))
            ),
            floatArrayOf(0f, 0.28f, 0.56f, 0.80f, 1f), Shader.TileMode.CLAMP
        )
        mist = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                Ui.withAlpha(Ui.lighten(dom, 0.32f), (0.16f * strength).coerceIn(0f, if (mode == "insane") 0.36f else 0.24f)),
                Color.TRANSPARENT,
                Ui.withAlpha(sec, (0.14f * strength).coerceIn(0f, if (mode == "insane") 0.32f else 0.22f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.38f, 0.72f, 1f), Shader.TileMode.CLAMP
        )
        glowTop = RadialGradient(
            w * 0.15f, h * 0.08f, w * 1.15f,
            intArrayOf(
                Ui.withAlpha(Ui.lighten(dom, 0.26f), (0.34f * strength).coerceIn(0f, if (mode == "insane") 0.72f else 0.48f)),
                Ui.withAlpha(dom, (0.08f * strength).coerceIn(0f, if (mode == "insane") 0.24f else 0.15f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        glowBottom = RadialGradient(
            w * 0.92f, h * 0.82f, w * 1.05f,
            intArrayOf(
                Ui.withAlpha(sec, (0.22f * strength).coerceIn(0f, if (mode == "insane") 0.52f else 0.32f)),
                Ui.withAlpha(sec, (0.04f * strength).coerceIn(0f, if (mode == "insane") 0.14f else 0.08f)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        // Lower-screen fade that keeps title, controls and glass readable.
        fadeShader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Color.TRANSPARENT,
                Ui.withAlpha(Color.BLACK, dimmed(0.06f)),
                Ui.withAlpha(Color.BLACK, dimmed((0.22f + 0.10f * strength).coerceIn(0.22f, 0.30f))),
                Ui.withAlpha(Color.BLACK, dimmed((0.44f + 0.14f * strength).coerceIn(0.44f, 0.55f))),
                Ui.withAlpha(Color.BLACK, dimmed(0.84f))
            ),
            floatArrayOf(0f, 0.42f, 0.66f, 0.84f, 1f), Shader.TileMode.CLAMP
        )
        cachedW = w; cachedH = h; cachedDom = dom; cachedSec = sec; cachedBase = b; cachedGlass = glass; cachedDim = dim; cachedMode = mode; cachedVfx = vfxKey
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val settings = AppState.settings
        val glass = settings.glassOpacity
        val dim = settings.backdropDim.coerceIn(0f, 1f)
        val vfxKey = (if (settings.vfxBassRim) 1 else 0) or
            (if (settings.vfxColorDrift) 2 else 0) or
            (if (settings.vfxPlayFade) 4 else 0)
        val mode = settings.glassVfxMode
        val dom = if (mode == "insane") saturated(wash.dom, 1.28f) else wash.dom
        val sec = if (mode == "insane") saturated(wash.sec, 1.28f) else wash.sec
        if (base == null || cachedW != w || cachedH != h || cachedDom != dom || cachedSec != sec || cachedBase != wash.base || cachedGlass != glass || cachedDim != dim || cachedMode != mode || cachedVfx != vfxKey) {
            buildShaders(w, h)
        }
        // Blur and glow layers are skipped while the app is hidden, in the
        // background or the screen is off; the base art/veil still draws.
        val fxAllowed = RenderGate.effectsAllowed(this)
        // BitChord bottom blur layer: only the soft blurred band behind the bottom
        // controls, never a full-screen opaque cover over the crisp art above it.
        if (bottomBandOnly) {
            if (drawBottomBand) {
                val top = h * bottomBandTop
                val save = canvas.save()
                canvas.clipRect(0f, top, w.toFloat(), h.toFloat())
                val bmp = bitmap
                if (bmp != null) {
                    val scale = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat())
                    val dw = bmp.width * scale
                    val dh = bmp.height * scale
                    dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
                    bitmapPaint.alpha = 190
                    canvas.drawBitmap(bmp, null, dst, bitmapPaint)
                    bitmapPaint.alpha = 255
                }
                if (bandShader == null || bandTop != top || bandH != h) {
                    bandTop = top; bandH = h
                    bandShader = LinearGradient(
                        0f, top, 0f, h.toFloat(),
                        intArrayOf(Color.TRANSPARENT, 0xB0000000.toInt(), 0xEA000000.toInt()),
                        floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
                    )
                }
                paint.shader = bandShader
                canvas.drawRect(0f, top, w.toFloat(), h.toFloat(), paint)
                paint.shader = null
                canvas.restoreToCount(save)
            }
            if (fxAllowed && insaneOverlay && AppState.settings.glassVfxMode == "insane" && AppState.settings.insaneBackground) {
                drawInsaneDrift(canvas, w.toFloat(), h.toFloat())
            }
            return
        }
        canvas.drawColor(Color.BLACK)
        // 1) The song's own cover art stretched edge to edge behind the whole screen.
        // It is a small cached bitmap scaled up with bilinear filtering, so it looks
        // soft without a live blur. No blur pass runs per frame.
        val bmp = bitmap
        if (bmp != null) {
            val scale = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat())
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            bitmapPaint.alpha = ((218f * (0.42f + dim * 1.16f)).coerceIn(40f, 255f)).roundToInt()
            canvas.drawBitmap(bmp, null, dst, bitmapPaint)
            bitmapPaint.alpha = 255
        }
        // 2) Dark veil from the art's own palette, then soft palette glows and the bottom fade.
        paint.shader = base
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        if (fxAllowed) {
            paint.shader = mist
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = glowTop
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = glowBottom
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }
        paint.shader = fadeShader
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        // Insane mode: drifting, blended thumbnail layers animate the background.
        if (fxAllowed) drawInsaneDrift(canvas, w.toFloat(), h.toFloat())
        // AMOLED idle dims the whole backdrop toward black without an extra layer.
        if (idleT > 0.001f) {
            dimPaint.color = Color.argb((idleT * 0.82f * 255f).toInt().coerceIn(0, 210), 0, 0, 0)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), dimPaint)
        }
        // The bass-driven rim/glow is drawn by the player's small ArtRimView over the
        // cover art. The full-screen backdrop never redraws at beat rate, so the
        // expensive full-screen bitmap and gradients stay static while playing.
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) stopAnimations()
    }

    override fun onDetachedFromWindow() {
        insaneAnimator?.cancel()
        insaneAnimator = null
        idleAnimator?.cancel()
        idleAnimator = null
        wash.cancel()
        bitmap = null
        super.onDetachedFromWindow()
    }

    private fun saturated(color: Int, factor: Float): Int {
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * factor).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * (1f + (factor - 1f) * 0.35f)).coerceIn(0f, 1f)
        return Color.HSVToColor(hsv)
    }
}
