package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import io.github.twinighted.rustifymobile.core.SpyLogger

class GlassSwitch(context: Context) : View(context), GlassMotion.MotionAware, GlassSurface {
    var checked: Boolean = false
        private set
    var accent: Int = Ui.WHITE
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
        val settings = AppState.settings
        val pulse = if (settings.animations && settings.bpmPulse) BpmPulse.value else 0f
        val strong = settings.strongerOutlines
        val outline = settings.outlineOpacity
        val base = if (strong) 1f else (0.68f + 0.32f * outline).coerceIn(0f, 1f)
        rim.strokeWidth = (if (strong) 1.2f else 0.95f) * dm + 0.25f * pulse * dm
        rim.color = if (pulse > 0.01f) Ui.mix(
            Ui.withAlpha(Color.WHITE, base),
            Ui.withAlpha(accent, (0.20f * pulse).coerceIn(0f, 0.25f)),
            0.55f
        ) else Ui.mix(Ui.withAlpha(Color.WHITE, base), Ui.withAlpha(accent, if (knobT > 0.5f) 0.14f else 0f), if (knobT > 0.5f) 0.5f else 0f)
        canvas.drawRoundRect(rect, r, r, rim)
        if (strong) {
            rim.strokeWidth = 0.7f * dm
            rim.color = Ui.withAlpha(Ui.lighten(accent, 0.4f), 0.24f)
            rect.set(left + 1.2f * dm, top + 1.2f * dm, left + trackW - 1.2f * dm, top + trackH - 1.2f * dm)
            canvas.drawRoundRect(rect, r - 1.2f * dm, r - 1.2f * dm, rim)
            rect.set(left, top, left + trackW, top + trackH)
        }
        val knobR = 11f * dm
        val cx = left + knobR + 4f * dm + (trackW - knobR * 2f - 8f * dm) * knobT
        val cy = height / 2f
        // One soft knob fill and a fine glow; no extra highlight dot or inner ring.
        knob.color = Ui.withAlpha(accent, (0.22f + 0.10f * pulse) * knobT)
        canvas.drawCircle(cx, cy, knobR + (if (strong) 3.4f else 2.4f) * dm + 0.8f * pulse * dm, knob)
        knob.color = Color.WHITE
        canvas.drawCircle(cx, cy, knobR, knob)
    }

    /** Visible switch track bounds for weather drops. */
    override fun surfaceBounds(out: RectF): Boolean {
        if (width <= 0 || height <= 0) return false
        val trackH = 30f * dm
        val trackW = 52f * dm
        val left = (width - trackW) / 2f
        val top = (height - trackH) / 2f
        out.set(left, top, left + trackW, top + trackH)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> performClick()
            MotionEvent.ACTION_DOWN -> return true
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!isEnabled) return false
        toggle()
        return true
    }

    @Suppress("DEPRECATION") // Platform-only shell: no non-deprecated checked setter exists on minSdk 33 without AndroidX.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checked
        info.isClickable = true
        info.isEnabled = isEnabled
    }

    private fun toggle() {
        if (AppState.settings.hapticEverywhere) runCatching { BeatHaptic.tick() }
        val old = checked
        checked = !checked
        SpyLogger.event("UI", "toggle name=${contentDescription ?: tag ?: "GlassSwitch"} old=$old new=$checked screen=${SpyLogger.currentScreen ?: "?"}")
        onChange?.invoke(checked)
        animator?.cancel()
        animator = null
        val target = if (checked) 1f else 0f
        if (!GlassMotion.enabled()) {
            knobT = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(knobT, target).apply {
            duration = GlassMotion.duration(180L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                knobT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMotionStopped() {
        animator?.cancel()
        animator = null
        knobT = if (checked) 1f else 0f
        invalidate()
    }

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
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
