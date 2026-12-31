package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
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
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Track

/** Translucent glass card with a bright rim and soft accent glow. */
class GlassCard(context: Context) : android.widget.FrameLayout(context) {
    var accent: Int = Ui.GREEN
    var cornerDp: Float = 24f
    var glowStrength: Float = 0.5f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var bodyShader: LinearGradient? = null
    private var highlightShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null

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
        val r = cornerDp * dm
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val glass = AppState.settings.glassOpacity
        val outline = AppState.settings.outlineOpacity
        val clear = AppState.settings.transparentGlass
        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedGlass != glass || cachedOutline != outline || cachedClear != clear) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedGlass = glass; cachedOutline = outline; cachedClear = clear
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
                        Ui.withAlpha(Color.WHITE, 0.90f * outline),
                        Ui.withAlpha(Color.WHITE, 0.22f * outline),
                        Ui.withAlpha(Color.WHITE, 0.72f * outline)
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
                        Ui.withAlpha(Color.WHITE, 0.80f * outline),
                        Ui.withAlpha(Ui.lighten(accent, 0.3f), 0.18f * outline),
                        Ui.withAlpha(Ui.lighten(accent, 0.55f), 0.62f * outline)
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
        rim.strokeWidth = 1.4f * dm
        rim.shader = rimShader
        canvas.drawRoundRect(rect, r, r, rim)
        rim.shader = null
    }
}

/** On/off switch with a sliding knob. Animates only while toggling. */
class GlassSwitch(context: Context) : View(context) {
    var checked: Boolean = false
        private set
    var accent: Int = Ui.GREEN
    var onChange: ((Boolean) -> Unit)? = null

    private val dm = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var knobT = 0f
    private var animator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
    }

    fun setCheckedSilently(value: Boolean) {
        checked = value
        knobT = if (value) 1f else 0f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize((56f * dm).toInt(), widthMeasureSpec), resolveSize((40f * dm).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val trackH = 30f * dm
        val trackW = 52f * dm
        val left = (width - trackW) / 2f
        val top = (height - trackH) / 2f
        rect.set(left, top, left + trackW, top + trackH)
        val r = trackH / 2f
        val offColor = Ui.withAlpha(Ui.mix(Color.BLACK, accent, 0.2f), 0.45f)
        val onColor = Ui.withAlpha(accent, 0.92f)
        fill.color = Ui.mix(offColor, onColor, knobT)
        canvas.drawRoundRect(rect, r, r, fill)
        val pulse = if (AppState.settings.bpmPulse) BpmPulse.value else 0f
        rim.strokeWidth = 1.4f * dm
        rim.color = Ui.withAlpha(Color.WHITE, (0.28f + 0.4f * knobT) * AppState.settings.outlineOpacity)
        canvas.drawRoundRect(rect, r, r, rim)
        if (pulse > 0.01f) {
            rim.color = Ui.withAlpha(accent, (0.58f * pulse * (0.35f + 0.65f * AppState.settings.outlineOpacity)).coerceIn(0f, 0.75f))
            rim.strokeWidth = (1.4f + 1.0f * pulse) * dm
            canvas.drawRoundRect(rect, r, r, rim)
        }
        val knobR = 11f * dm
        val cx = left + knobR + 4f * dm + (trackW - knobR * 2f - 8f * dm) * knobT
        val cy = height / 2f
        knob.color = Ui.withAlpha(accent, 0.45f * knobT)
        canvas.drawCircle(cx, cy, knobR + 4f * dm, knob)
        knob.color = Color.WHITE
        canvas.drawCircle(cx, cy, knobR, knob)
        knob.color = Ui.withAlpha(Color.WHITE, 0.6f)
        canvas.drawCircle(cx - knobR * 0.28f, cy - knobR * 0.3f, knobR * 0.42f, knob)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> performClick()
            MotionEvent.ACTION_DOWN -> return true
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        toggle()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checked
        info.isClickable = true
    }

    private fun toggle() {
        checked = !checked
        onChange?.invoke(checked)
        animator?.cancel()
        animator = ValueAnimator.ofFloat(knobT, if (checked) 1f else 0f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                knobT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}

/** Horizontal slider 0..1 with drag support. */
class GlassSlider(context: Context) : View(context) {
    var value: Float = 0f
    var accent: Int = Ui.GREEN
    var onChange: ((Float) -> Unit)? = null
    var onCommit: ((Float) -> Unit)? = null

    private val dm = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var dragging = false
    private var fillShader: LinearGradient? = null
    private var cachedAccent = 0
    private var cachedW = 0

    init {
        isClickable = true
    }

    fun setValueSilently(v: Float) {
        value = v.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize((240f * dm).toInt(), widthMeasureSpec), resolveSize((44f * dm).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 12f * dm
        val cy = height / 2f
        val left = pad
        val right = width - pad
        val h = 8f * dm
        rect.set(left, cy - h / 2f, right, cy + h / 2f)
        track.color = Ui.withAlpha(Color.WHITE, 0.18f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, track)
        val x = left + (right - left) * value
        rect.set(left, cy - h / 2f, x.coerceAtLeast(left + h), cy + h / 2f)
        if (fillShader == null || cachedAccent != accent || cachedW != width) {
            cachedAccent = accent; cachedW = width
            fillShader = LinearGradient(left, 0f, right, 0f, intArrayOf(Ui.withAlpha(accent, 0.85f), Ui.lighten(accent, 0.45f)), null, Shader.TileMode.CLAMP)
        }
        fill.shader = fillShader
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fill)
        fill.shader = null
        val r = (if (dragging) 10f else 8f) * dm
        val pulse = if (AppState.settings.bpmPulse) BpmPulse.value else 0f
        thumb.color = Ui.withAlpha(accent, 0.35f + 0.35f * pulse)
        canvas.drawCircle(x, cy, r + (4.5f + 3.5f * pulse) * dm, thumb)
        thumb.color = Color.WHITE
        canvas.drawCircle(x, cy, r, thumb)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, value)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        if (value < 1f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (value > 0f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val v = args?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: return false
                setValueFromAccessibility(v.coerceIn(0f, 1f))
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                setValueFromAccessibility((value + 0.05f).coerceAtMost(1f))
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                setValueFromAccessibility((value - 0.05f).coerceAtLeast(0f))
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    private fun setValueFromAccessibility(v: Float) {
        if (v == value) return
        value = v
        invalidate()
        onChange?.invoke(value)
        onCommit?.invoke(value)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pad = 12f * dm
        val left = pad
        val right = width - pad
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                update(event.x, left, right, false)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) update(event.x, left, right, false)
            MotionEvent.ACTION_UP -> if (dragging) {
                update(event.x, left, right, true)
                dragging = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                invalidate()
            }
        }
        return true
    }

    private fun update(x: Float, left: Float, right: Float, commit: Boolean) {
        value = ((x - left) / (right - left)).coerceIn(0f, 1f)
        invalidate()
        onChange?.invoke(value)
        if (commit) onCommit?.invoke(value)
    }
}

/** Progress bar with drag-to-seek. Shows a preview while dragging. */
class SeekBarView(context: Context) : View(context) {
    var positionMs: Long = 0L
    var durationMs: Long = 0L
    var accent: Int = Ui.GREEN
    var onSeek: ((Long) -> Unit)? = null
    var onScrub: ((Long?) -> Unit)? = null

    private val dm = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private var dragging = false
    private var dragFraction = 0f
    private var fillShader: LinearGradient? = null
    private var cachedAccent = 0
    private var cachedW = 0

    fun setProgress(position: Long, duration: Long) {
        positionMs = position.coerceAtLeast(0)
        durationMs = duration.coerceAtLeast(0)
        if (!dragging) invalidate()
    }

    fun displayPosition(): Long =
        if (dragging && durationMs > 0) (durationMs * dragFraction).toLong() else positionMs

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize((240f * dm).toInt(), widthMeasureSpec), resolveSize((40f * dm).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 12f * dm
        val cy = height / 2f
        val left = pad
        val right = width - pad
        val h = 7f * dm
        val fraction = if (dragging) dragFraction else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        rect.set(left, cy - h / 2f, right, cy + h / 2f)
        track.color = Ui.withAlpha(Color.WHITE, 0.20f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, track)
        // Glass rim on the rail.
        rim.strokeWidth = 1f * dm
        rim.color = Ui.withAlpha(Color.WHITE, 0.22f * AppState.settings.outlineOpacity)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, rim)
        val x = left + (right - left) * fraction
        if (fraction > 0.002f) {
            if (fillShader == null || cachedAccent != accent || cachedW != width) {
                cachedAccent = accent; cachedW = width
                fillShader = LinearGradient(left, 0f, right, 0f, intArrayOf(accent, Ui.lighten(accent, 0.55f)), null, Shader.TileMode.CLAMP)
            }
            rect.set(left, cy - h / 2f, x.coerceAtLeast(left + h), cy + h / 2f)
            fill.shader = fillShader
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fill)
            fill.shader = null
        }
        val pulse = if (AppState.settings.bpmPulse) BpmPulse.value else 0f
        val thumbR = (if (dragging) 10f else 7.5f) * dm
        thumb.color = Ui.withAlpha(accent, 0.45f + 0.35f * pulse)
        canvas.drawCircle(x, cy, thumbR + (5f + 3.5f * pulse) * dm, thumb)
        thumb.color = Color.WHITE
        canvas.drawCircle(x, cy, thumbR, thumb)
        rim.strokeWidth = 1.4f * dm
        rim.color = if (pulse > 0.01f) Ui.withAlpha(accent, 0.35f + 0.5f * pulse) else Ui.withAlpha(Color.WHITE, 0.85f)
        rim.style = Paint.Style.STROKE
        canvas.drawCircle(x, cy, thumbR - 0.7f * dm, rim)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        val frac = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, frac)
        if (durationMs > 0) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            if (frac < 1f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            if (frac > 0f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean {
        if (durationMs <= 0) return super.performAccessibilityAction(action, args)
        when (action) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val v = args?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: return false
                onSeek?.invoke((durationMs * v.coerceIn(0f, 1f)).toLong())
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                onSeek?.invoke((positionMs + durationMs / 20).coerceAtMost(durationMs))
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                onSeek?.invoke((positionMs - durationMs / 20).coerceAtLeast(0))
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs <= 0) return false
        val pad = 12f * dm
        val left = pad
        val right = width - pad
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                dragFraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                onScrub?.invoke((durationMs * dragFraction).toLong())
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                dragFraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                onScrub?.invoke((durationMs * dragFraction).toLong())
                invalidate()
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                dragFraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                dragging = false
                val target = (durationMs * dragFraction).toLong()
                onScrub?.invoke(null)
                onSeek?.invoke(target)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                onScrub?.invoke(null)
                invalidate()
            }
        }
        return true
    }
}

/** Rounded album art with a song-colour glow. Bitmaps are compressed (RGB_565). */
class ArtView(context: Context) : View(context) {
    var accent: Int = Ui.GREEN
    var cornerDp: Float = 28f
    var insetDp: Float = 10f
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
            bitmap = null
            artShader = null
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
        val px = maxOf(w, h).coerceIn(48, 1024)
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
        val outline = AppState.settings.outlineOpacity
        if (glowShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedOutline != outline) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedOutline = outline
            glowShader = RadialGradient(rect.centerX(), rect.centerY(), rect.width() * 0.85f, intArrayOf(Ui.withAlpha(accent, 0.55f), Ui.withAlpha(accent, 0.16f), Color.TRANSPARENT), floatArrayOf(0.55f, 0.8f, 1f), Shader.TileMode.CLAMP)
            bgShader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(Ui.lighten(accent, 0.25f), Ui.darken(accent, 0.45f), Ui.darken(accent, 0.72f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            topShader = LinearGradient(rect.left, rect.top, rect.left, rect.centerY(), intArrayOf(Ui.withAlpha(Color.WHITE, 0.16f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            rimShader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, intArrayOf(Ui.withAlpha(Color.WHITE, 0.85f * outline), Ui.withAlpha(Color.WHITE, 0.12f), Ui.withAlpha(Ui.lighten(accent, 0.4f), 0.7f * outline)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        // Glow behind the art.
        glow.shader = glowShader
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() * 0.85f, glow)
        glow.shader = null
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
        rim.strokeWidth = 1.6f * dm
        rim.shader = rimShader
        canvas.drawRoundRect(rect, r, r, rim)
        rim.shader = null
    }
}

/** Full-bleed song-colour gradient. Fades to True Black when idle and AMOLED is on. */
class SongBackgroundView(context: Context) : View(context) {
    var accent: Int = Ui.GREEN
        private set
    var dim: Float = 0.55f
    private var idleT = 0f
    private var idleAnimator: ValueAnimator? = null
    private var idle = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var base: Shader? = null
    private var glowTop: Shader? = null
    private var glowBottom: Shader? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0

    fun applyAccent(color: Int) {
        if (color != accent) {
            accent = color
            base = null
            invalidate()
        }
    }

    fun setIdle(isIdle: Boolean, animate: Boolean) {
        if (idle == isIdle) return
        idle = isIdle
        val target = if (isIdle) 1f else 0f
        if (!animate) {
            idleAnimator?.cancel()
            idleT = target
            invalidate()
            return
        }
        idleAnimator?.cancel()
        idleAnimator = ValueAnimator.ofFloat(idleT, target).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                idleT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun snapIdle(isIdle: Boolean) = setIdle(isIdle, false)

    private fun buildShaders(w: Int, h: Int) {
        val a = accent
        val deep = Ui.darken(a, 0.62f)
        val deeper = Ui.darken(a, 0.86f)
        base = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(Ui.darken(a, dim * 0.25f), deep, deeper, Color.BLACK), floatArrayOf(0f, 0.38f, 0.72f, 1f), Shader.TileMode.CLAMP)
        glowTop = RadialGradient(w * 0.18f, h * 0.12f, w * 1.15f, intArrayOf(Ui.withAlpha(Ui.lighten(a, 0.25f), 0.55f), Ui.withAlpha(a, 0.12f), Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        glowBottom = RadialGradient(w * 0.92f, h * 0.86f, w * 1.05f, intArrayOf(Ui.withAlpha(Ui.rotateHue(a, 34f), 0.34f), Ui.withAlpha(a, 0.05f), Color.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        cachedW = w; cachedH = h; cachedAccent = a
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (base == null || cachedW != w || cachedH != h || cachedAccent != accent) buildShaders(w, h)
        canvas.drawColor(Color.BLACK)
        val vis = 1f - idleT
        if (vis > 0.005f) {
            val s = canvas.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (vis * 255f).toInt())
            paint.shader = base
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = glowTop
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = glowBottom
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null
            canvas.restoreToCount(s)
        }
        // When idle with AMOLED on, the screen is True Black: no ember, so AMOLED pixels stay off.
    }

    override fun onDetachedFromWindow() {
        idleAnimator?.cancel()
        idleAnimator = null
        super.onDetachedFromWindow()
    }
}
