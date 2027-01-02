package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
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
    /** True adds a capped blurred backdrop inside this card only (Settings and player controls). */
    var frosted: Boolean = false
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
    private val loc = IntArray(2)
    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clipPath = Path()
    private val fullRect = RectF()

    init {
        setWillNotDraw(false)
    }

    fun applyAccent(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    /**
     * Capped frosted blur behind this card only. It shares one throttled
     * half-size window backdrop between all cards, uses the tab-bar blur
     * strength and RenderEffect pattern, and stops when the app is hidden.
     */
    private fun drawFrosted(canvas: Canvas, r: Float, dm: Float) {
        if (!RenderGate.effectsAllowed(this)) return
        val strength = AppState.settings.tabBlurStrength.coerceIn(0f, 1f)
        if (strength <= 0.001f) return
        val now = SystemClock.uptimeMillis()
        val base = GlassBackdrop.snapshot(now) ?: return
        if (base.isRecycled) return
        // One shared small softened copy for every card, cached per backdrop and
        // strength. Stronger slider = smaller downsample = softer blur.
        val soft = GlassBackdrop.softSnapshot(now, strength) ?: base
        getLocationInWindow(loc)
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(clipPath)
        fullRect.set(0f, 0f, base.width * 2f, base.height * 2f)
        blurPaint.alpha = 255
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        canvas.drawBitmap(soft, null, fullRect, blurPaint)
        canvas.restoreToCount(save)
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
        if (frosted) drawFrosted(canvas, r, dm)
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

/** Shared throttled half-size window backdrop for frosted GlassCards. Set once by MainActivity. */
object GlassBackdrop {
    @Volatile
    var provider: (() -> Bitmap?)? = null
    private var cached: Bitmap? = null
    private var cachedAt = 0L
    private var windowW = 0
    private var windowH = 0
    private var capturing = false

    @Synchronized
    fun noteWindow(w: Int, h: Int) {
        if (w > 0 && h > 0 && (w != windowW || h != windowH)) {
            windowW = w
            windowH = h
            cached?.let { if (!it.isRecycled) it.recycle() }
            cached = null
        }
    }

    private var softBitmap: Bitmap? = null
    private var softGeneration = -1L
    private var softStrength = -1f
    private var generation = 0L

    @Synchronized
    fun softSnapshot(now: Long, strength: Float): Bitmap? {
        val base = snapshot(now) ?: return null
        if (base.isRecycled) return null
        if (softGeneration == generation && softStrength == strength && softBitmap?.isRecycled == false) return softBitmap
        softGeneration = generation
        softStrength = strength
        softBitmap?.let { if (!it.isRecycled) it.recycle() }
        val div = 1f + 9f * strength
        val tw = maxOf(8, (base.width / div).toInt())
        val th = maxOf(4, (base.height / div).toInt())
        softBitmap = runCatching { Bitmap.createScaledBitmap(base, tw, th, true) }.getOrNull()
        return softBitmap ?: base
    }

    /** Frees the shared capture and soft copy when memory is low or the app leaves the screen. */
    @Synchronized
    fun release() {
        cached?.let { if (!it.isRecycled) it.recycle() }
        cached = null
        softBitmap?.let { if (!it.isRecycled) it.recycle() }
        softBitmap = null
        softGeneration = -1L
        softStrength = -1f
        cachedAt = 0L
    }

    @Synchronized
    fun snapshot(now: Long): Bitmap? {
        val cur = cached
        if (cur != null && !cur.isRecycled && now - cachedAt < 650L) return cur
        // Drawing the backdrop can draw a glass card again. Never capture recursively.
        if (capturing) return cur?.takeIf { !it.isRecycled }
        capturing = true
        val fresh = try { runCatching { provider?.invoke() }.getOrNull() } finally { capturing = false }
        if (fresh == null || fresh.isRecycled) return cur?.takeIf { !it.isRecycled }
        cur?.let { if (it !== fresh && !it.isRecycled) it.recycle() }
        cached = fresh
        cachedAt = now
        generation++
        return fresh
    }
}
