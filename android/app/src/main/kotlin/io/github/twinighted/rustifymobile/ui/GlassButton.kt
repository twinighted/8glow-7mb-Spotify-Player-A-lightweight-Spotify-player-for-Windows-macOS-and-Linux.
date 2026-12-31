package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.view.View
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState

/**
 * Rounded liquid-glass pill button with glow and a bright rim. Works as a round
 * icon button (circle) or a text pill. The press animation runs only while pressed.
 */
class GlassButton(context: Context) : View(context) {
    var iconName: String? = null
    var text: String? = null
    var filled: Boolean = false
    var active: Boolean = false
    var accent: Int = Ui.GREEN
    var glyphDp: Float = 22f
    var sizeDp: Float = 56f
    var textSp: Float = 15f
    var glowDp: Float = 5f
    var action: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private var pressT = 0f
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedFilled = false
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var bodyShader: LinearGradient? = null
    private var highlightShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var pressAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
    }

    fun configure(icon: String?, label: String?, size: Float, filled: Boolean = false, accent: Int = Ui.GREEN, glyph: Float = 22f) {
        this.iconName = icon
        this.text = label
        this.sizeDp = size
        this.filled = filled
        this.accent = accent
        this.glyphDp = glyph
        requestLayout()
        invalidate()
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    fun setActiveState(on: Boolean) {
        if (active != on) {
            active = on
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dm = density
        val h = (sizeDp * dm).toInt() + paddingTop + paddingBottom
        val width: Int = if (text.isNullOrEmpty()) {
            h
        } else {
            textPaint.textSize = Ui.sp(context, textSp)
            val tw = textPaint.measureText(text) + (if (iconName != null) glyphDp * dm + 8f * dm else 0f)
            (tw + 44f * dm).toInt().coerceAtLeast(h)
        }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val dm = density
        val glow = glowDp * dm
        val left = paddingLeft + glow
        val top = paddingTop + glow
        val right = width - paddingRight - glow
        val bottom = height - paddingBottom - glow
        if (right <= left || bottom <= top) return
        val radius = (bottom - top) / 2f
        val outline = AppState.settings.outlineOpacity
        val glass = AppState.settings.glassOpacity
        val clear = AppState.settings.transparentGlass
        val pulse = if (AppState.settings.bpmPulse) BpmPulse.value else 0f
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f

        // Soft glow: layered translucent rounded rects. Cheap, no blur pass.
        if (filled || active || pressT > 0.01f || pulse > 0.01f) {
            val strength = (if (filled) 0.55f else 0.25f) + pressT * 0.45f + (if (active) 0.25f else 0f) + pulse * 0.55f
            for (i in 2 downTo 1) {
                val grow = glow * (0.35f + i * 0.32f) * (1f + pulse * 0.25f)
                rect.set(left - grow, top - grow, right + grow, bottom + grow)
                glowPaint.color = Ui.withAlpha(accent, (0.15f * strength * (3 - i) / 2f).coerceIn(0f, 0.5f))
                glowPaint.style = Paint.Style.FILL
                canvas.drawRoundRect(rect, radius + grow, radius + grow, glowPaint)
            }
        }

        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedFilled != filled || cachedGlass != glass || cachedOutline != outline || cachedClear != clear) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedFilled = filled; cachedGlass = glass; cachedOutline = outline; cachedClear = clear
            val baseTop: Int
            val baseMid: Int
            val baseBottom: Int
            val topAlpha: Float
            val bottomAlpha: Float
            if (clear && !filled) {
                // Clear glass: no song-colour tint or frost, only a faint white sheen and bright rim.
                baseTop = Color.WHITE
                baseMid = Ui.mix(Color.WHITE, accent, 0.05f)
                baseBottom = Color.WHITE
                topAlpha = (0.035f + glass * 0.30f).coerceIn(0.02f, 0.34f)
                bottomAlpha = (0.015f + glass * 0.14f).coerceIn(0.01f, 0.18f)
            } else {
                baseTop = if (filled) Ui.lighten(accent, 0.42f) else Ui.mix(accent, Color.WHITE, 0.10f)
                baseMid = if (filled) accent else Ui.mix(accent, Color.BLACK, 0.16f)
                baseBottom = if (filled) Ui.darken(accent, 0.28f) else Ui.darken(accent, 0.45f)
                topAlpha = if (filled) 0.96f else (0.30f + glass * 1.15f).coerceIn(0.12f, 0.86f)
                bottomAlpha = if (filled) 0.92f else (0.14f + glass * 0.9f).coerceIn(0.08f, 0.72f)
            }
            bodyShader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(Ui.withAlpha(baseTop, topAlpha), Ui.withAlpha(baseMid, (topAlpha + bottomAlpha) / 2f), Ui.withAlpha(baseBottom, bottomAlpha)),
                floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
            )
            val highlightTop = when {
                filled -> 0.34f
                clear -> 0.24f + glass * 0.24f
                else -> 0.20f + glass * 0.3f
            }
            highlightShader = LinearGradient(
                left, top, left, top + (bottom - top) * 0.5f,
                intArrayOf(Ui.withAlpha(Color.WHITE, highlightTop), Ui.withAlpha(Color.WHITE, 0f)),
                null, Shader.TileMode.CLAMP
            )
            rimShader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(
                    Ui.withAlpha(Color.WHITE, 0.92f * outline),
                    Ui.withAlpha(Color.WHITE, 0.22f * outline),
                    Ui.withAlpha(if (clear && !filled) Color.WHITE else Ui.lighten(accent, 0.5f), 0.78f * outline)
                ),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
            )
        }
        rect.set(left, top, right, bottom)
        // Glass body.
        fillPaint.shader = bodyShader
        canvas.drawRoundRect(rect, radius, radius, fillPaint)

        // Inner liquid highlight at the top edge.
        rect.set(left + 2.2f * dm, top + 1.8f * dm, right - 2.2f * dm, top + (bottom - top) * 0.46f)
        fillPaint.shader = highlightShader
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        fillPaint.shader = null

        // Bright rim: white at the top-left, fading, stronger at the bottom-right.
        rect.set(left, top, right, bottom)
        rimPaint.strokeWidth = 1.5f * dm
        rimPaint.shader = rimShader
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
        rimPaint.shader = null
        // BPM pulse: the outline and glow brighten in the song colour on the beat.
        if (pulse > 0.01f) {
            rimPaint.color = Ui.withAlpha(accent, (0.58f * pulse * (0.35f + 0.65f * outline)).coerceIn(0f, 0.75f))
            rimPaint.strokeWidth = (1.5f + 1.1f * pulse) * dm
            canvas.drawRoundRect(rect, radius, radius, rimPaint)
        }

        if (pressT > 0.01f) {
            fillPaint.color = Ui.withAlpha(Color.WHITE, 0.10f * pressT)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }

        // Foreground: icon and/or text.
        val iconColor = if (filled) Ui.readableOn(accent) else Color.WHITE
        iconPaint.color = Ui.withAlpha(iconColor, if (isEnabled) 1f else 0.4f)
        iconPaint.shader = null
        val hasIcon = !iconName.isNullOrEmpty()
        val hasText = !text.isNullOrEmpty()
        if (hasIcon && hasText) {
            textPaint.textSize = Ui.sp(context, textSp)
            textPaint.color = Ui.withAlpha(iconColor, if (isEnabled) 1f else 0.4f)
            val iconSize = glyphDp * dm
            val gap = 8f * dm
            val tw = textPaint.measureText(text)
            val total = iconSize + gap + tw
            val startX = cx - total / 2f
            Icons.draw(canvas, iconName!!, startX + iconSize / 2f, cy, iconSize * 0.86f, iconPaint, active)
            val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(text!!, startX + iconSize + gap + tw / 2f, baseline, textPaint)
        } else if (hasIcon) {
            Icons.draw(canvas, iconName!!, cx, cy, glyphDp * dm, iconPaint, active)
        } else if (hasText) {
            textPaint.textSize = Ui.sp(context, textSp)
            textPaint.color = Ui.withAlpha(iconColor, if (isEnabled) 1f else 0.4f)
            val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(text!!, cx, baseline, textPaint)
        }
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> animatePress(1f)
            android.view.MotionEvent.ACTION_UP -> {
                animatePress(0f)
                if (event.x >= 0 && event.x <= width && event.y >= 0 && event.y <= height) performClick()
            }
            android.view.MotionEvent.ACTION_CANCEL -> animatePress(0f)
        }
        return true
    }

    override fun performClick(): Boolean {
        val handled = super.performClick()
        action?.invoke()
        return handled || action != null
    }

    private fun animatePress(target: Float) {
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressT, target).apply {
            duration = if (target > 0f) 90L else 150L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pressT = it.animatedValue as Float
                scaleX = 1f - 0.07f * pressT
                scaleY = 1f - 0.07f * pressT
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
        pressAnimator?.cancel()
        pressAnimator = null
        super.onDetachedFromWindow()
    }
}
