package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader

/**
 * Round account button for the header. Shows the signed-in Spotify profile picture
 * (small, cached, loaded off the main thread) or a clean glass circle with a person
 * icon fallback. One soft fill, one rim and a subtle glow: no inner ring.
 */
class AvatarView(context: Context) : View(context), GlassMotion.MotionAware {
    var accent: Int = Ui.WHITE

    private val dm = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val circle = RectF()
    private val circlePath = Path()
    private val shaderMatrix = Matrix()
    private var bitmapShader: BitmapShader? = null
    private var bitmap: Bitmap? = null
    private var url: String = ""
    private var name: String = ""
    private var bodyShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Account and profile"
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            bodyShader = null
            rimShader = null
            if (RenderGate.foreground) invalidate()
        }
    }

    /** Sets the profile picture URL and display name; empty URL shows the person fallback. */
    fun setAvatar(newUrl: String, displayName: String = name) {
        name = displayName
        contentDescription = if (displayName.isBlank()) "Account and profile" else "Account: $displayName"
        if (newUrl == url) {
            if (RenderGate.foreground) invalidate()
            return
        }
        url = newUrl
        bitmap = null
        bitmapShader = null
        if (RenderGate.foreground) invalidate()
        if (newUrl.isEmpty()) return
        ImageLoader.get(newUrl, 128) { bmp ->
            if (url == newUrl) {
                bitmap = bmp
                bitmapShader = bmp?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
                if (RenderGate.foreground) invalidate()
            }
        }
    }


    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = (44f * dm).toInt()
        setMeasuredDimension(resolveSize(side, widthMeasureSpec), resolveSize(side, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val glowPad = 5f * dm
        val cx = width / 2f
        val cy = height / 2f
        val r = side / 2f - glowPad
        if (r <= 0f) return
        val cxB = cx
        val cyB = cy
        circle.set(cxB - r, cyB - r, cxB + r, cyB + r)
        val settings = AppState.settings
        val outline = Ui.outlineStrength(settings.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(settings.outlineOpacity)
        val glass = settings.glassOpacity
        val clear = settings.transparentGlass
        val pulse = if (settings.bpmPulse) BpmPulse.value else 0f
        val pulseCol = BpmPulse.pulseColor(accent)

        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != accent ||
            cachedGlass != glass || cachedOutline != outline || cachedClear != clear) {
            cachedW = width; cachedH = height; cachedAccent = accent
            cachedGlass = glass; cachedOutline = outline; cachedClear = clear
            val base = if (clear) Color.WHITE else Ui.mix(accent, Color.WHITE, 0.18f)
            val bottom = if (clear) Color.WHITE else Ui.darken(accent, 0.35f)
            val a = if (clear) (0.08f + glass * 0.34f).coerceIn(0.04f, 0.34f)
            else (0.28f + glass * 0.75f).coerceIn(0.18f, 0.82f)
            bodyShader = LinearGradient(circle.left, circle.top, circle.right, circle.bottom,
                intArrayOf(Ui.withAlpha(base, a), Ui.withAlpha(bottom, a * 0.86f)), null, Shader.TileMode.CLAMP)
            rimShader = LinearGradient(circle.left, circle.top, circle.right, circle.bottom,
                intArrayOf(
                    Ui.withAlpha(Color.WHITE, (0.9f * outline).coerceIn(0f, 1f)),
                    Ui.withAlpha(Color.WHITE, (0.22f * outline).coerceIn(0f, 0.5f)),
                    Ui.withAlpha(Ui.lighten(accent, 0.5f), (0.78f * outline).coerceIn(0f, 0.95f))
                ),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }

        // Soft outer glow only; skipped while the app is hidden or the screen is off.
        if (RenderGate.effectsAllowed(this)) {
            glow.color = Ui.withAlpha(pulseCol, (0.16f + 0.26f * pulse + 0.10f * glass).coerceIn(0f, 0.5f))
            canvas.drawCircle(cxB, cyB, r + 3.2f * dm, glow)
        }

        // Single fill: profile bitmap or glass fallback.
        val bmp = bitmap
        val sh = bitmapShader
        if (bmp != null && sh != null) {
            val save = canvas.save()
            circlePath.reset()
            circlePath.addCircle(cxB, cyB, r, Path.Direction.CW)
            canvas.clipPath(circlePath)
            val scale = maxOf(circle.width() / bmp.width, circle.height() / bmp.height)
            shaderMatrix.setScale(scale, scale)
            shaderMatrix.postTranslate(cxB - bmp.width * scale / 2f, cyB - bmp.height * scale / 2f)
            sh.setLocalMatrix(shaderMatrix)
            bitmapPaint.shader = sh
            canvas.drawRect(circle, bitmapPaint)
            bitmapPaint.shader = null
            canvas.restoreToCount(save)
        } else {
            fill.shader = bodyShader
            canvas.drawCircle(cxB, cyB, r, fill)
            fill.shader = null
            iconPaint.color = Ui.withAlpha(Color.WHITE, 0.86f)
            Icons.draw(canvas, "account", cxB, cyB, r * 1.20f, iconPaint)
        }

        // One clean rim; the glass gradient stays underneath and the beat adds a
        // smooth song-colour glow on top. No shader switch at a threshold.
        rim.shader = rimShader
        rim.strokeWidth = 1.5f * dm * outlineWidth
        canvas.drawCircle(cxB, cyB, r, rim)
        rim.shader = null
        if (pulse > 0.001f) {
            rim.strokeWidth = ((1.6f + 0.5f * pulse) * dm * outlineWidth).coerceAtMost(3.0f * dm)
            rim.color = Ui.withAlpha(pulseCol, (0.55f * pulse * (0.35f + 0.65f * outline)).coerceIn(0f, 0.88f))
            canvas.drawCircle(cxB, cyB, r, rim)
            rim.strokeWidth = 1.5f * dm * outlineWidth
        }
        rim.color = Color.WHITE
    }

    override fun onMotionStopped() {
        if (RenderGate.foreground) invalidate()
    }

    /** Only the beat pulse changes this avatar; it does not need idle glass frames. */
    override fun needsIdleFrame(): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
        GlassMotion.register(this)
        EffectSurfaces.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        GlassMotion.unregister(this)
        EffectSurfaces.unregister(this)
        super.onDetachedFromWindow()
    }
}
