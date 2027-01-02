package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Track

class ArtView(context: Context) : View(context) {
    var accent: Int = Ui.WHITE
    /** True for the main song thumbnail: draws a soft song-palette glow around the art. */
    var pulseGlow: Boolean = false
    var cornerDp: Float = 28f
        set(value) {
            if (field != value) {
                field = value
                cachedW = 0
                invalidate()
            }
        }
    var insetDp: Float = 10f
        set(value) {
            if (field != value) {
                field = value
                cachedW = 0
                invalidate()
            }
        }
    private val dm = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var bitmap: Bitmap? = null
    private var currentUrl: String? = null
    private var targetPx = 0
    private var requestedPx = 0
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedOutline = -1f
    private var cachedStrong = false
    private var bgShader: LinearGradient? = null
    private var topShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private val clipPath = android.graphics.Path()
    private val drawMatrix = Matrix()
    private var artShader: BitmapShader? = null
    private var clipW = -1
    private var clipH = -1
    private var clipCorner = -1f
    private var clipInset = -1f
    private var matrixW = -1
    private var matrixH = -1
    private var matrixInset = -1f
    private var matrixBmp: Bitmap? = null

    /** Current real cover bitmap, reused by the open/close morph without a new decode. */
    fun sharedBitmap(): Bitmap? = bitmap

    /** Sets a bitmap directly for the shared morph cover without changing the track URL. */
    fun setMorphBitmap(bmp: Bitmap?, color: Int) {
        if (bitmap !== bmp) {
            bitmap = bmp
            artShader = bmp?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            matrixBmp = null
            cachedW = 0
        }
        accent = color
        invalidate()
    }

    fun setTrack(track: Track?, accentColor: Int) {
        accent = accentColor
        val url = track?.artUrl.orEmpty()
        if (url != currentUrl) {
            currentUrl = url
            // Keep the previous cover on screen until the new one is decoded, so
            // BitChord's full-screen art never flashes white or black.
            if (url.isEmpty()) {
                bitmap = null
                artShader = null
                matrixBmp = null
            }
            requestedPx = 0
            // Wait for layout so the first load already uses the real display size.
            if (url.isNotEmpty() && width > 0 && height > 0) loadArt(url)
        }
        invalidate()
    }

    /** Loads the bitmap decoded near the real display size in pixels. */
    private fun loadArt(url: String) {
        val px = targetPx
        requestedPx = px
        ImageLoader.get(url, px) { bmp ->
            // Drop late results from an earlier track or size so the art always matches.
            if (currentUrl == url && requestedPx == px) {
                bitmap = bmp
                artShader = bmp?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
                matrixBmp = null
                invalidate()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Load the cover at the real screen resolution (not a small thumb size) so
        // the full player, mini pill morph and home header stay crisp on every display.
        val screenPx = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        val px = maxOf(w, h).coerceIn(48, maxOf(1024, screenPx))
        targetPx = px
        val url = currentUrl
        // Load once per laid-out size, even when the first size equals a default.
        if (!url.isNullOrEmpty() && requestedPx != px) loadArt(url)
    }

    override fun onDraw(canvas: Canvas) {
        val inset = insetDp * dm
        rect.set(inset, inset, width - inset, height - inset)
        if (rect.width() <= 0) return
        val r = cornerDp * dm
        val settings = AppState.settings
        val outline = Ui.outlineStrength(settings.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(settings.outlineOpacity)
        val strong = settings.strongerOutlines
        val rimAlpha = Ui.outlineRimAlpha(settings.outlineOpacity, strong)
        val playing = BpmPulse.isRunning
        val beat = if (playing && settings.animations && settings.bpmPulse && settings.pulseThumbnail) BpmPulse.value else 0f
        // Bass-driven thumbnail pulse is its own switch: the thin rim glow breathes with
        // the low end of the song, independent of the beat pulse above.
        val vfxOn = settings.glassVfxMode != "off"
        val bass = if (playing && vfxOn && settings.vfxBassRim) BpmPulse.bass else 0f
        val energy = maxOf(beat * 0.60f, bass * 0.90f)
        val pulseCol = if (pulseGlow || energy > 0.001f) BpmPulse.pulseColor(accent) else accent
        val baseGlow = if (pulseGlow && BpmPulse.glowColor != 0) 0.20f else 0f
        if (bgShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedOutline != outline || cachedStrong != strong) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedOutline = outline; cachedStrong = strong
            bgShader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(Ui.lighten(accent, 0.25f), Ui.darken(accent, 0.45f), Ui.darken(accent, 0.72f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            topShader = LinearGradient(rect.left, rect.top, rect.left, rect.centerY(), intArrayOf(Ui.withAlpha(Color.WHITE, 0.16f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            rimShader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(Ui.withAlpha(Color.WHITE, rimAlpha), Ui.withAlpha(Color.WHITE, 0.30f * rimAlpha), Ui.withAlpha(Ui.lighten(accent, 0.4f), 0.82f * rimAlpha)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        // Soft song-palette halo around the thumbnail, stacked from a tight inner
        // glow to wider faint layers so it reads soft, never neon. It breathes
        // smoothly with the beat and bass; alpha is always computed from the pulse,
        // so the halo never switches on or off.
        glow.style = Paint.Style.STROKE
        glow.alpha = 255
        val halo = (baseGlow + 0.28f * energy) * (if (strong) 1.22f else 1f) * (1f + 0.45f * outlineExtra)
        val fxAllowed = RenderGate.effectsAllowed(this)
        if (fxAllowed && halo > 0.001f) {
            for (i in 0..3) {
                val grow = (0.6f + i * 1.1f + 0.8f * energy) * dm * outlineWidth
                glow.strokeWidth = ((1.8f + i * 0.6f) * dm * outlineWidth).coerceAtMost(4.2f * dm)
                glow.color = Ui.withAlpha(pulseCol, (halo * (0.62f - i * 0.13f)).coerceIn(0f, 0.62f))
                canvas.drawRoundRect(rect.left - grow, rect.top - grow, rect.right + grow, rect.bottom + grow, r + grow, r + grow, glow)
            }
        }
        val save = canvas.save()
        // The outline path and art matrix change only with size, corner or bitmap;
        // pulse redraws reuse them instead of rebuilding paths and shader matrices.
        if (clipW != width || clipH != height || clipCorner != r || clipInset != inset) {
            clipW = width; clipH = height; clipCorner = r; clipInset = inset
            clipPath.reset()
            clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        }
        canvas.clipPath(clipPath)
        val bmp = bitmap
        val shader = artShader
        if (bmp == null) matrixBmp = null
        if (bmp != null && shader != null) {
            if (matrixW != width || matrixH != height || matrixInset != inset || matrixBmp !== bmp) {
                matrixW = width; matrixH = height; matrixInset = inset; matrixBmp = bmp
                val scale = maxOf(rect.width() / bmp.width, rect.height() / bmp.height)
                drawMatrix.setScale(scale, scale)
                drawMatrix.postTranslate(rect.centerX() - bmp.width * scale / 2f, rect.centerY() - bmp.height * scale / 2f)
                shader.setLocalMatrix(drawMatrix)
            }
            paint.shader = shader
            canvas.drawRect(rect, paint)
            paint.shader = null
        } else {
            bg.shader = bgShader
            canvas.drawRect(rect, bg)
            bg.shader = null
            iconPaint.color = Ui.withAlpha(Color.WHITE, 0.55f)
            Icons.draw(canvas, "music", rect.centerX(), rect.centerY(), rect.width() * 0.34f, iconPaint)
        }
        // Soft top light on the glass.
        bg.shader = topShader
        canvas.drawRect(rect, bg)
        bg.shader = null
        canvas.restoreToCount(save)
        // One thin sharp rim. The white glass gradient is always drawn first, then
        // a vibrant song-colour glow is layered on top with alpha tied to the beat
        // and bass. No threshold switch, so the art edge never flickers.
        rim.strokeWidth = (if (strong) 1.25f else 0.9f) * dm * outlineWidth + 0.06f * beat * dm
        rim.shader = rimShader
        canvas.drawRoundRect(rect, r, r, rim)
        rim.shader = null
        if (fxAllowed && energy > 0.001f) {
            rim.strokeWidth = (if (strong) 1.6f else 1.15f) * dm * outlineWidth
            rim.color = Ui.withAlpha(pulseCol, ((0.58f + 0.14f * outlineExtra) * energy).coerceIn(0f, 0.86f))
            canvas.drawRoundRect(rect, r, r, rim)
            rim.strokeWidth = (if (strong) 1.25f else 0.9f) * dm * outlineWidth
        }
        rim.color = Color.WHITE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.pulseThumbnail || AppState.settings.vfxBassRim }
        BpmPulse.registerLevel(this) { AppState.settings.pulseThumbnail || AppState.settings.vfxBassRim }
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }
}
