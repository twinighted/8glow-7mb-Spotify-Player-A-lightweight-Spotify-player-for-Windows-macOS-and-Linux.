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
    private var dragStartedAt = 0L
    private var lastDragLogAt = 0L
    private var lastDragPosMs = 0L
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
        // Thin glass rim on the rail, solid white when idle.
        val settings = AppState.settings
        val strong = settings.strongerOutlines
        val rimAlpha = if (strong) 1f else (0.68f + 0.32f * settings.outlineOpacity).coerceIn(0f, 1f)
        rim.strokeWidth = (if (strong) 1.1f else 0.85f) * dm
        rim.color = Ui.withAlpha(Color.WHITE, rimAlpha * 0.86f)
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
        val pulse = if (settings.animations && settings.bpmPulse) BpmPulse.value else 0f
        val thumbR = (if (dragging) 10f else 7.5f) * dm
        // Fine glow plus thin rim: no fat ring around the knob.
        val maxGlow = minOf(cy, x, width - x) - 1f * dm
        val glowR = (thumbR + (if (strong) 3.2f else 2.2f) * dm + 1.0f * pulse * dm).coerceAtMost(maxGlow).coerceAtLeast(thumbR)
        thumb.color = Ui.withAlpha(accent, (0.18f + 0.10f * pulse).coerceIn(0f, 0.32f))
        canvas.drawCircle(x, cy, glowR, thumb)
        thumb.color = Color.WHITE
        canvas.drawCircle(x, cy, thumbR, thumb)
        rim.strokeWidth = ((if (strong) 1.15f else 0.9f) + 0.25f * pulse) * dm
        rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, rimAlpha), Ui.withAlpha(accent, 0.20f * pulse), 0.5f)
        rim.style = Paint.Style.STROKE
        canvas.drawCircle(x, cy, thumbR - rim.strokeWidth / 2f, rim)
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
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, frac)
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
                val target = (durationMs * v.coerceIn(0f, 1f)).toLong()
                SpyLogger.event("UI", "seek_a11y type=set posMs=${positionMs} targetMs=$target durMs=$durationMs screen=${SpyLogger.currentScreen ?: "?"}")
                onSeek?.invoke(target)
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                val target = (positionMs + durationMs / 20).coerceAtMost(durationMs)
                SpyLogger.event("UI", "seek_a11y type=fwd posMs=${positionMs} targetMs=$target durMs=$durationMs screen=${SpyLogger.currentScreen ?: "?"}")
                onSeek?.invoke(target)
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                val target = (positionMs - durationMs / 20).coerceAtLeast(0)
                SpyLogger.event("UI", "seek_a11y type=back posMs=${positionMs} targetMs=$target durMs=$durationMs screen=${SpyLogger.currentScreen ?: "?"}")
                onSeek?.invoke(target)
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
                if (AppState.settings.hapticEverywhere) runCatching { BeatHaptic.tick() }
                dragging = true
                dragStartedAt = android.os.SystemClock.elapsedRealtime()
                lastDragLogAt = 0L
                parent?.requestDisallowInterceptTouchEvent(true)
                dragFraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                lastDragPosMs = (durationMs * dragFraction).toLong()
                SpyLogger.event("UI", "seek_start posMs=$positionMs targetMs=${lastDragPosMs} durMs=$durationMs screen=${SpyLogger.currentScreen ?: "?"}")
                onScrub?.invoke(lastDragPosMs)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                dragFraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                lastDragPosMs = (durationMs * dragFraction).toLong()
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastDragLogAt >= 100L) {
                    lastDragLogAt = now
                    SpyLogger.event("UI", "seek_drag targetMs=${lastDragPosMs} durMs=$durationMs screen=${SpyLogger.currentScreen ?: "?"}")
                }
                onScrub?.invoke(lastDragPosMs)
                invalidate()
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                dragFraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                dragging = false
                val target = (durationMs * dragFraction).toLong()
                val dur = android.os.SystemClock.elapsedRealtime() - dragStartedAt
                SpyLogger.event("UI", "seek_end posMs=$positionMs targetMs=$target durMs=$durationMs dragMs=$dur screen=${SpyLogger.currentScreen ?: "?"}")
                if (dur > 600L) SpyLogger.slow("seekDrag", "seekBar", dur, "targetMs=$target durMs=$durationMs")
                onScrub?.invoke(null)
                onSeek?.invoke(target)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                SpyLogger.event("UI", "seek_cancel posMs=$positionMs targetMs=${lastDragPosMs} durMs=$durationMs screen=${SpyLogger.currentScreen ?: "?"}")
                onScrub?.invoke(null)
                invalidate()
            }
        }
        return true
    }
}
