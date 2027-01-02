package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic

class GlassSlider(context: Context) : View(context) {
    var value: Float = 0f
    var accent: Int = Ui.WHITE
    var onChange: ((Float) -> Unit)? = null
    var onCommit: ((Float) -> Unit)? = null

    private val dm = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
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
        val settings = AppState.settings
        val pulse = if (settings.animations && settings.bpmPulse) BpmPulse.value else 0f
        val pulseCol = BpmPulse.pulseColor(accent)
        val strong = settings.strongerOutlines
        val outline = Ui.outlineStrength(settings.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(settings.outlineOpacity)
        val base = Ui.outlineRimAlpha(settings.outlineOpacity, strong, soft = true)
        // Thin track rim stays solid white when idle; the beat only breathes it slightly.
        rect.set(left, cy - h / 2f, right, cy + h / 2f)
        rim.strokeWidth = (if (strong) 1.1f else 0.85f) * dm * outlineWidth
        rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, base), Ui.withAlpha(pulseCol, (0.58f + 0.14f * outlineExtra) * pulse), 0.55f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, rim)
        // Never let the pulsing glow grow past the view edge (it would clip into a
        // half-circle shard at the ends of the slider).
        val maxR = minOf(cy, x, width - x) - 1f * dm
        val glowR = (r + (if (strong) 3.0f else 2.0f) * dm + 1.0f * pulse * dm).coerceAtMost(maxR).coerceAtLeast(r)
        if (RenderGate.effectsAllowed(this)) {
            thumb.color = Ui.withAlpha(pulseCol, (0.22f + 0.22f * pulse).coerceIn(0f, 0.46f))
            canvas.drawCircle(x, cy, glowR, thumb)
        }
        thumb.color = Color.WHITE
        canvas.drawCircle(x, cy, r, thumb)
        rim.strokeWidth = (if (strong) 1.2f else 0.9f) * dm * outlineWidth
        rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, base), Ui.withAlpha(pulseCol, (0.60f + 0.14f * outlineExtra) * pulse), 0.55f)
        canvas.drawCircle(x, cy, r - rim.strokeWidth / 2f, rim)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
        EffectSurfaces.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        EffectSurfaces.unregister(this)
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, value)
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
                if (AppState.settings.hapticEverywhere) runCatching { BeatHaptic.tick() }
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
