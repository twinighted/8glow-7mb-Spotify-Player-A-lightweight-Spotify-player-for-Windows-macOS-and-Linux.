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
import io.github.twinighted.rustifymobile.core.SpyLogger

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
    private var dragStartedAt = 0L
    private var lastDragLogAt = 0L
    private var lastDragValue = 0f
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
        val strong = settings.strongerOutlines
        val outline = settings.outlineOpacity
        val base = if (strong) 1f else (0.68f + 0.32f * outline).coerceIn(0f, 1f)
        // Thin track rim stays solid white when idle; the beat only breathes it slightly.
        rect.set(left, cy - h / 2f, right, cy + h / 2f)
        rim.strokeWidth = (if (strong) 1.1f else 0.85f) * dm
        rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, base), Ui.withAlpha(accent, 0.18f * pulse), 0.45f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, rim)
        // Never let the pulsing glow grow past the view edge (it would clip into a
        // half-circle shard at the ends of the slider).
        val maxR = minOf(cy, x, width - x) - 1f * dm
        val glowR = (r + (if (strong) 3.0f else 2.0f) * dm + 1.0f * pulse * dm).coerceAtMost(maxR).coerceAtLeast(r)
        thumb.color = Ui.withAlpha(accent, (0.20f + 0.10f * pulse).coerceIn(0f, 0.34f))
        canvas.drawCircle(x, cy, glowR, thumb)
        thumb.color = Color.WHITE
        canvas.drawCircle(x, cy, r, thumb)
        rim.strokeWidth = (if (strong) 1.2f else 0.9f) * dm
        rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, base), Ui.withAlpha(accent, 0.22f * pulse), 0.5f)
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
        val old = value
        value = v
        SpyLogger.event("UI", "slider_a11y name=${contentDescription ?: tag ?: "GlassSlider"} old=${"%.3f".format(old)} new=${"%.3f".format(value)} screen=${SpyLogger.currentScreen ?: "?"}")
        invalidate()
        onChange?.invoke(value)
        onCommit?.invoke(value)
    }

    private fun sliderName(): String = (contentDescription ?: tag ?: "GlassSlider").toString()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pad = 12f * dm
        val left = pad
        val right = width - pad
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (AppState.settings.hapticEverywhere) runCatching { BeatHaptic.tick() }
                dragging = true
                dragStartedAt = android.os.SystemClock.elapsedRealtime()
                lastDragLogAt = 0L
                parent?.requestDisallowInterceptTouchEvent(true)
                update(event.x, left, right, false)
                lastDragValue = value
                SpyLogger.event("UI", "slider_start name=${sliderName()} value=${"%.3f".format(value)} screen=${SpyLogger.currentScreen ?: "?"}")
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                update(event.x, left, right, false)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastDragLogAt >= 100L) {
                    lastDragLogAt = now
                    lastDragValue = value
                    SpyLogger.event("UI", "slider name=${sliderName()} value=${"%.3f".format(value)} screen=${SpyLogger.currentScreen ?: "?"}")
                }
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                update(event.x, left, right, true)
                dragging = false
                val dur = android.os.SystemClock.elapsedRealtime() - dragStartedAt
                SpyLogger.event("UI", "slider_end name=${sliderName()} old=${"%.3f".format(lastDragValue)} value=${"%.3f".format(value)} durMs=$dur screen=${SpyLogger.currentScreen ?: "?"}")
                if (dur > 600L) SpyLogger.slow("slider", sliderName(), dur, "value=${"%.3f".format(value)}")
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) SpyLogger.event("UI", "slider_cancel name=${sliderName()} value=${"%.3f".format(value)} screen=${SpyLogger.currentScreen ?: "?"}")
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
