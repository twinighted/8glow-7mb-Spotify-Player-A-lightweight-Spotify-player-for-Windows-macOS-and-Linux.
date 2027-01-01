package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Track

class ArtView(context: Context) : View(context) {
    var accent: Int = Ui.WHITE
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
    private var glowShader: RadialGradient? = null
    private var bgShader: LinearGradient? = null
    private var topShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private val clipPath = android.graphics.Path()
    private val drawMatrix = Matrix()
    private var artShader: BitmapShader? = null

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
        val outline = settings.outlineOpacity
        val strong = settings.strongerOutlines
        val rimAlpha = if (strong) 1f else (0.72f + 0.28f * outline).coerceIn(0f, 1f)
        val beat = if (settings.animations && settings.bpmPulse && settings.pulseThumbnail) BpmPulse.value else 0f
        // Bass-driven thumbnail pulse is its own switch: the rim and glow swell with
        // the low end of the song, independent of the beat pulse above.
        val vfxOn = settings.glassVfxMode != "off"
        val bass = if (vfxOn && settings.vfxBassRim) BpmPulse.bass else 0f
        val energy = maxOf(beat * 0.55f, bass * 0.95f)
        if (glowShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedOutline != outline || cachedStrong != strong) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedOutline = outline; cachedStrong = strong
            glowShader = RadialGradient(rect.centerX(), rect.centerY(), rect.width() * 0.85f, intArrayOf(Ui.withAlpha(accent, 0.55f), Ui.withAlpha(accent, 0.16f), Color.TRANSPARENT), floatArrayOf(0.55f, 0.8f, 1f), Shader.TileMode.CLAMP)
            bgShader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(Ui.lighten(accent, 0.25f), Ui.darken(accent, 0.45f), Ui.darken(accent, 0.72f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            topShader = LinearGradient(rect.left, rect.top, rect.left, rect.centerY(), intArrayOf(Ui.withAlpha(Color.WHITE, 0.16f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            rimShader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(Ui.withAlpha(Color.WHITE, rimAlpha), Ui.withAlpha(Color.WHITE, 0.30f * rimAlpha), Ui.withAlpha(Ui.lighten(accent, 0.4f), 0.82f * rimAlpha)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        // Fine glow behind the art: a soft song-colour halo that breathes with the
        // beat and pumps with the low end when the bass switch is on.
        glow.shader = glowShader
        glow.alpha = (255f * (0.40f + 0.22f * beat + 0.30f * bass + if (strong) 0.10f else 0f)).coerceIn(0f, 1f).toInt()
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() * (0.81f + 0.020f * beat + 0.035f * bass), glow)
        glow.shader = null
        glow.alpha = 255
        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        canvas.clipPath(clipPath)
        val bmp = bitmap
        val shader = artShader
        if (bmp != null && shader != null) {
            val scale = maxOf(rect.width() / bmp.width, rect.height() / bmp.height)
            drawMatrix.setScale(scale, scale)
            drawMatrix.postTranslate(rect.centerX() - bmp.width * scale / 2f, rect.centerY() - bmp.height * scale / 2f)
            shader.setLocalMatrix(drawMatrix)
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
        // One thin clean rim. Solid white when idle; beat and bass add a gentle
        // song-colour breath without any thick blocky outline.
        rim.strokeWidth = (if (strong) 1.3f else 0.95f) * dm + 0.30f * beat * dm + 0.45f * bass * dm
        if (energy > 0.01f) {
            rim.shader = null
            rim.color = Ui.mix(
                Ui.withAlpha(Color.WHITE, rimAlpha),
                Ui.withAlpha(accent, (0.26f * energy).coerceIn(0f, 0.30f)),
                0.55f
            )
        } else {
            rim.shader = rimShader
        }
        canvas.drawRoundRect(rect, r, r, rim)
        rim.shader = null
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
