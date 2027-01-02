package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import io.github.twinighted.rustifymobile.core.AppState

class GlassCard(context: Context) : android.widget.FrameLayout(context) {
    var accent: Int = Ui.GREEN
    var cornerDp: Float = 24f
    var glowStrength: Float = 0.5f
    /** False hides the glass fill, rim and sheen (used for the transparent lyrics sheet). */
    var drawGlassBackground: Boolean = true
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    /** Dark translucent wash drawn when the glass background is off (lyrics sheet). */
    var sheetDim: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field != v) { field = v; invalidate() }
        }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var cachedStrong = false
    private var bodyShader: LinearGradient? = null
    private var highlightShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var sheetHighlightShader: LinearGradient? = null
    private var cachedSheetH = 0

    init {
        setWillNotDraw(false)
    }

    fun applyAccent(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dm = resources.displayMetrics.density
        if (!drawGlassBackground) {
            if (sheetDim > 0.001f && width > 0 && height > 0) {
                val r = cornerDp * dm
                rect.set(0f, 0f, width.toFloat(), height.toFloat())
                fill.shader = null
                fill.color = Color.argb((sheetDim * 255f).toInt().coerceIn(0, 255), 5, 6, 9)
                canvas.drawRoundRect(rect, r, r, fill)
                // Faint top sheen keeps the panel from looking flat.
                if (sheetHighlightShader == null || cachedSheetH != height) {
                    cachedSheetH = height
                    sheetHighlightShader = LinearGradient(
                        0f, 0f, 0f, height * 0.40f,
                        intArrayOf(Ui.withAlpha(Color.WHITE, 0.07f), Color.TRANSPARENT),
                        null, Shader.TileMode.CLAMP
                    )
                }
                fill.shader = sheetHighlightShader
                canvas.drawRoundRect(rect, r, r, fill)
                fill.shader = null
            }
            return
        }
        val r = cornerDp * dm
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val glass = AppState.settings.glassOpacity
        val outline = Ui.outlineStrength(AppState.settings.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(AppState.settings.outlineOpacity)
        val strong = AppState.settings.strongerOutlines
        val rimAlpha = Ui.outlineRimAlpha(AppState.settings.outlineOpacity, strong)
        val clear = AppState.settings.transparentGlass
        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedGlass != glass || cachedOutline != outline || cachedClear != clear || cachedStrong != strong) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedGlass = glass; cachedOutline = outline; cachedClear = clear; cachedStrong = strong
            if (clear) {
                val topAlpha = (0.025f + glass * glowStrength * 0.30f).coerceIn(0.02f, 0.28f)
                val botAlpha = (0.012f + glass * 0.14f).coerceIn(0.01f, 0.16f)
                bodyShader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, topAlpha),
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.04f), botAlpha)
                    ),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                )
                highlightShader = LinearGradient(
                    0f, 0f, 0f, height * 0.46f,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.16f + glass * 0.16f), Ui.withAlpha(Color.WHITE, 0f)),
                    null, Shader.TileMode.CLAMP
                )
                rimShader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, rimAlpha),
                        Ui.withAlpha(Color.WHITE, (0.36f * rimAlpha).coerceIn(0f, 1f)),
                        Ui.withAlpha(Color.WHITE, (0.86f * rimAlpha).coerceIn(0f, 1f))
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            } else {
                val topAlpha = (0.06f + glass * glowStrength * 0.9f).coerceIn(0.06f, 0.62f)
                val botAlpha = (0.05f + glass * 0.55f).coerceIn(0.04f, 0.42f)
                bodyShader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.25f), topAlpha),
                        Ui.withAlpha(Ui.mix(Color.BLACK, accent, 0.25f), botAlpha)
                    ),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
                )
                highlightShader = LinearGradient(
                    0f, 0f, 0f, height * 0.42f,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.10f + glass * 0.18f), Ui.withAlpha(Color.WHITE, 0f)),
                    null, Shader.TileMode.CLAMP
                )
                rimShader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, rimAlpha),
                        Ui.withAlpha(Ui.lighten(accent, 0.3f), (0.30f * rimAlpha).coerceIn(0f, 1f)),
                        Ui.withAlpha(Ui.lighten(accent, 0.55f), (0.80f * rimAlpha).coerceIn(0f, 1f))
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            }
        }
        fill.shader = bodyShader
        canvas.drawRoundRect(rect, r, r, fill)
        // Top highlight.
        rect.set(2f * dm, 1.5f * dm, width - 2f * dm, height * 0.42f)
        fill.shader = highlightShader
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        rim.strokeWidth = (if (strong) 1.35f else 1.0f) * dm * outlineWidth
        rim.shader = rimShader
        canvas.drawRoundRect(rect, r, r, rim)
        rim.shader = null
        if (RenderGate.effectsAllowed(this) && (strong || outlineExtra > 0.01f)) {
            // A fine inner light line gives the stronger-outline setting a clean glow.
            rim.strokeWidth = (0.8f + 0.25f * outlineExtra) * dm
            rim.color = Ui.withAlpha(Ui.lighten(accent, 0.45f), (0.26f * (if (strong) 1f else outlineExtra)).coerceIn(0f, 0.5f))
            rect.set(1.4f * dm, 1.4f * dm, width - 1.4f * dm, height - 1.4f * dm)
            canvas.drawRoundRect(rect, (r - 1.4f * dm).coerceAtLeast(0f), (r - 1.4f * dm).coerceAtLeast(0f), rim)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            rim.color = Color.WHITE
        }
    }
}
