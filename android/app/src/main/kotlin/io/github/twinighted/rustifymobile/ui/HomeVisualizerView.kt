package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState

/**
 * Compact Home header visualizer: six rounded bars that breathe smoothly with
 * the bass, mid and treble bands and the shared beat. It uses the song accent
 * colour, or the custom colour picked in Settings. Nothing plays: the bars rest
 * low and still. No timer runs while Home is hidden.
 */
internal class HomeVisualizerView(context: Context, accentColor: Int) : View(context) {
    private val dm = resources.displayMetrics.density
    private var accent: Int = accentColor
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val levels = FloatArray(BARS) { 0.22f }
    private val targets = FloatArray(BARS)
    private val idleShape = floatArrayOf(0.26f, 0.48f, 0.34f, 0.62f, 0.40f, 0.24f)
    private var cachedColorHex = ""
    private var cachedCustomColor = 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (66f * dm).toInt()
        val h = (34f * dm).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    private fun activeColor(): Int {
        val s = AppState.settings
        if (s.homeVisualizerMode == "custom") {
            val hex = s.homeVisualizerColor
            if (hex != cachedColorHex) {
                cachedColorHex = hex
                cachedCustomColor = runCatching { Color.parseColor(hex) }.getOrNull() ?: 0
            }
            if (cachedCustomColor != 0) return cachedCustomColor
        }
        return accent
    }

    private fun buildTargets(playing: Boolean) {
        if (!playing) {
            for (i in 0 until BARS) targets[i] = idleShape[i]
            return
        }
        val s = AppState.settings
        val beat = if (s.animations && s.bpmPulse) BpmPulse.value else 0f
        val low = BpmPulse.bass
        val midLevel = BpmPulse.mid
        val high = BpmPulse.treble
        // A little sway per bar so the six bars feel like one moving wave.
        val wave = 0.5f + 0.5f * kotlin.math.sin(beat * Math.PI.toFloat() * 2f)
        targets[0] = (0.22f + low * 0.62f + beat * 0.12f).coerceIn(0.12f, 1f)
        targets[1] = (0.20f + low * 0.42f + midLevel * 0.32f + wave * 0.08f).coerceIn(0.12f, 1f)
        targets[2] = (0.18f + midLevel * 0.58f + beat * 0.16f).coerceIn(0.12f, 1f)
        targets[3] = (0.20f + midLevel * 0.34f + high * 0.34f + wave * 0.10f).coerceIn(0.12f, 1f)
        targets[4] = (0.18f + high * 0.56f + beat * 0.10f).coerceIn(0.12f, 1f)
        targets[5] = (0.20f + high * 0.30f + low * 0.20f).coerceIn(0.12f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = AppState.settings
        if (!s.homeVisualizer) return
        val playing = BpmPulse.value > 0.001f || BpmPulse.bass > 0.001f || BpmPulse.mid > 0.001f || BpmPulse.treble > 0.001f
        buildTargets(playing)
        val color = activeColor()
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 3f * dm
        val barW = ((w - gap * (BARS - 1)) / BARS).coerceAtLeast(1.5f * dm)
        val minH = 3f * dm
        val maxH = h.coerceAtLeast(minH)
        val cy = h / 2f
        for (i in 0 until BARS) {
            // Smooth attack and a softer release while playing. When stopped, rest
            // exactly on the idle shape so one final redraw leaves no stuck motion.
            val target = targets[i]
            if (!playing) levels[i] = target
            else levels[i] += (target - levels[i]) * if (target > levels[i]) 0.42f else 0.22f
            val lv = levels[i].coerceIn(0.06f, 1f)
            val bh = (minH + (maxH - minH) * lv).coerceAtMost(maxH)
            val left = i * (barW + gap)
            val right = left + barW
            rect.set(left, cy - bh / 2f, right, cy + bh / 2f)
            val alpha = if (playing) 0.92f else 0.62f
            paint.color = Ui.withAlpha(color, alpha)
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.homeVisualizer }
        BpmPulse.registerLevel(this) { AppState.settings.homeVisualizer }
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) invalidate()
    }

    private companion object {
        const val BARS = 6
    }
}
