package io.github.twinighted.rustifymobile.ui
import kotlin.math.pow

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import io.github.twinighted.rustifymobile.core.AppState

/** Shared look-and-feel tokens: Fredoka One, True Black, song colours and glass math. */
object Ui {
    const val GREEN = 0xFF1ED760.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    private var cachedFont: Typeface? = null

    /** Text size choice for Settings and list labels: 0.9 (small), 1.0 (normal), 1.12 (large). */
    @Volatile
    var textScale: Float = 1f

    fun applyTextScale(size: String) {
        textScale = when (size) {
            "small" -> 0.90f
            "large" -> 1.12f
            else -> 1f
        }
    }

    fun font(context: Context): Typeface {
        cachedFont?.let { return it }
        val tf = context.applicationContext.resources.getFont(io.github.twinighted.rustifymobile.R.font.fredoka_one)
        cachedFont = tf
        return tf
    }

    fun dp(context: Context, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics)

    fun dp(context: Context, value: Int): Int = dp(context, value.toFloat()).toInt()

    fun sp(context: Context, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics)

    /**
     * Outline strength used by every glass rim. The stored slider value stays 0..1
     * (0..100 on screen), but each step now means twice the old strength: 50 gives
     * the old 100, and 100 reaches 2x the old maximum. Clamped so nothing overflows.
     */
    const val OUTLINE_MAX = 2f

    fun outlineStrength(stored: Float): Float {
        val v = if (stored.isFinite()) stored else 0f
        return (v * 2f).coerceIn(0f, OUTLINE_MAX)
    }

    /** Extra strength above the old 100 maximum, 0..1, for width and glow growth. */
    fun outlineExtra(stored: Float): Float = (outlineStrength(stored) - 1f).coerceIn(0f, 1f)

    /** Stroke width multiplier: 1x up to new 50 (old 100), up to 1.55x at new 100 (old 200). */
    fun outlineWidth(stored: Float): Float = 1f + 0.55f * outlineExtra(stored)

    /** Rim alpha from stored outline strength and stronger-outline; 0.72/0.28 or 0.68/0.32 soft scale. */
    fun outlineRimAlpha(stored: Float, strong: Boolean, soft: Boolean = false): Float =
        if (strong) 1f else ((if (soft) 0.68f else 0.72f) + (if (soft) 0.32f else 0.28f) * outlineStrength(stored)).coerceIn(0f, 1f)

    fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    fun mix(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val aa = Color.alpha(a); val ba = Color.alpha(b)
        val ar = Color.red(a); val br = Color.red(b)
        val ag = Color.green(a); val bg = Color.green(b)
        val ab = Color.blue(a); val bb = Color.blue(b)
        return Color.argb(
            (aa + (ba - aa) * f).toInt(),
            (ar + (br - ar) * f).toInt(),
            (ag + (bg - ag) * f).toInt(),
            (ab + (bb - ab) * f).toInt()
        )
    }

    fun lighten(color: Int, amount: Float): Int = mix(color, WHITE, amount)
    fun darken(color: Int, amount: Float): Int = mix(color, Color.BLACK, amount)

    fun luminance(color: Int): Float {
        fun ch(v: Int): Float {
            val s = v / 255f
            return if (s <= 0.03928f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
        }
        return 0.2126f * ch(Color.red(color)) + 0.7152f * ch(Color.green(color)) + 0.0722f * ch(Color.blue(color))
    }

    fun readableOn(background: Int): Int = if (luminance(background) > 0.55f) 0xFF121216.toInt() else WHITE

    fun rotateHue(color: Int, degrees: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + degrees + 360f) % 360f
        return Color.HSVToColor(hsv)
    }

    fun label(context: Context, text: CharSequence, sizeSp: Float, color: Int, alpha: Float = 1f): TextView =
        PulseTextView(context).apply {
            this.text = text
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp * textScale)
            setTextColor(withAlpha(color, alpha))
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            reservePulseRoom = true
        }

    /**
     * Label with the original sizing and no pulse-room inset. Used only for the
     * lyrics status note so the lyrics sheet stays exactly as it was.
     */
    fun plainLabel(context: Context, text: CharSequence, sizeSp: Float, color: Int, alpha: Float = 1f): TextView =
        PulseTextView(context).apply {
            this.text = text
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(withAlpha(color, alpha))
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

    /** Translucent input field used by Search, DJ, playlist creation and Login. */
    fun glassInput(context: Context, hint: String): android.widget.EditText =
        android.widget.EditText(context).apply {
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textScale)
            setTextColor(WHITE)
            setHintTextColor(withAlpha(WHITE, 0.5f))
            this.hint = hint
            isSingleLine = true
            includeFontPadding = false
            val s = AppState.settings
            val clear = s.transparentGlass
            val glass = s.glassOpacity
            val fillAlpha = if (clear) (0.03f + glass * 0.16f).coerceIn(0.02f, 0.20f) else (0.06f + glass * 0.36f).coerceIn(0.05f, 0.34f)
            val rimAlpha = (0.24f + outlineStrength(s.outlineOpacity) * 0.42f).coerceIn(0.20f, 1f)
            val outlineWidth = outlineWidth(s.outlineOpacity)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 22f)
                setColor(withAlpha(mix(Color.WHITE, Color.BLACK, 0.2f), fillAlpha))
                setStroke(dp(context, (1.3f * outlineWidth).coerceAtMost(2.4f)).toInt(), withAlpha(WHITE, rimAlpha))
            }
            val px = dp(context, 18f).toInt()
            val py = dp(context, 12f).toInt()
            setPadding(px, py, px, py)
        }

    /**
     * Plain TextView that also pulses with the beat when All-text pulse is on.
     * `guard` adds pulse room on the left and right so a pulsing label never
     * gets clipped by its parent. Lyrics call this without `guard` so their
     * layout stays exactly the same.
     */
    fun pulseableText(context: Context, guard: Boolean = false): TextView = PulseTextView(context).apply {
        reservePulseRoom = guard
    }

    /**
     * Text label that pulses gently on the beat when Settings > Animations > All-text
     * pulse is on. It registers with the shared beat clock in a separate low-priority
     * set, so no extra redraws happen while the setting is off.
     *
     * With `reservePulseRoom` on, the label keeps a small left/right inset. Scaling
     * happens around the label centre and the largest pulse stays inside the label
     * bounds, so glyphs never clip at the left or right edge.
     */
    private class PulseTextView(context: Context) : TextView(context) {
        var reservePulseRoom: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                applyPulseRoom()
            }

        private val pulseRoomPx: Int
            get() = (6f * resources.displayMetrics.density + 0.5f).toInt()

        init {
            applyPulseRoom()
        }

        private fun applyPulseRoom() {
            if (!reservePulseRoom) return
            val room = pulseRoomPx
            val l = maxOf(paddingLeft, room)
            val r = maxOf(paddingRight, room)
            if (l != paddingLeft || r != paddingRight) {
                super.setPadding(l, paddingTop, r, paddingBottom)
            }
        }

        override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
            if (reservePulseRoom) {
                val room = pulseRoomPx
                super.setPadding(maxOf(left, room), top, maxOf(right, room), bottom)
            } else {
                super.setPadding(left, top, right, bottom)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val s = AppState.settings
            if (s.animations && s.bpmPulse && s.pulseAllText) {
                val p = BpmPulse.value
                if (p > 0.01f) {
                    val save = canvas.save()
                    // 2.8% growth keeps the text inside the 6 dp pulse room on both sides.
                    val k = 1f + 0.028f * p.coerceIn(0f, 1f)
                    canvas.scale(k, k, width / 2f, height / 2f)
                    super.onDraw(canvas)
                    canvas.restoreToCount(save)
                    return
                }
            }
            super.onDraw(canvas)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            BpmPulse.registerPulseText(this)
        }

        override fun onDetachedFromWindow() {
            BpmPulse.unregisterPulseText(this)
            super.onDetachedFromWindow()
        }
    }

    /** Small glass pill label (badges, tags) with a subtle idle sheen and rim breathing. */
    fun pill(context: Context, text: CharSequence, accent: Int, textSizeSp: Float = 11.5f): TextView =
        PillTextView(context, accent).apply {
            this.text = text
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            setTextColor(withAlpha(WHITE, 0.94f))
            letterSpacing = 0.08f
            includeFontPadding = false
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 1f, 0x55000000)
            val px = dp(context, 14f).toInt()
            val py = dp(context, 6f).toInt()
            setPadding(px, py, px, py)
        }
}

/** Glass pill background with slow idle sheen; text is drawn by TextView on top. */
private class PillTextView(context: Context, var accent: Int) : TextView(context), GlassMotion.MotionAware {
    private val dm = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clipPath = android.graphics.Path()
    private var shader: LinearGradient? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedClear = false
    private var sweepShader: android.graphics.SweepGradient? = null
    private val sweepMatrix = android.graphics.Matrix()
    private var sweepAccent = 0
    private var sweepAlpha = -1f
    private var sweepW = 0
    private var sweepH = 0

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) {
            super.onDraw(canvas)
            return
        }
        val s = AppState.settings
        val r = h / 2f
        val glass = s.glassOpacity
        val outline = Ui.outlineStrength(s.outlineOpacity)
        val clear = s.transparentGlass
        val time = GlassMotion.timeSec
        val idleOn = GlassMotion.enabled()
        val breath = if (idleOn && GlassMotion.press()) 0.5f + 0.5f * kotlin.math.sin(time * 1.5f + (accent % 17).toFloat()) else 0f
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        if (shader == null || cachedW != w || cachedH != h || cachedAccent != accent || cachedGlass != glass || cachedClear != clear) {
            cachedW = w; cachedH = h; cachedAccent = accent; cachedGlass = glass; cachedClear = clear
            val top = if (clear) Color.WHITE else Ui.mix(accent, Color.WHITE, 0.14f)
            val bottom = if (clear) Color.WHITE else Ui.mix(accent, Color.BLACK, 0.20f)
            val a = if (clear) (0.06f + glass * 0.30f).coerceIn(0.03f, 0.30f) else (0.20f + glass * 0.70f).coerceIn(0.14f, 0.68f)
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(Ui.withAlpha(top, a), Ui.withAlpha(bottom, a * 0.82f)), null, Shader.TileMode.CLAMP)
        }
        // Gentle breathing glow behind the pill while idle.
        if (breath > 0.005f && RenderGate.effectsAllowed(this)) {
            val grow = (1.5f + 2f * breath) * dm
            rect.set(-grow, -grow, w + grow, h + grow)
            glow.color = Ui.withAlpha(accent, (0.10f * breath * (0.4f + glass)).coerceIn(0f, 0.22f))
            canvas.drawRoundRect(rect, r + grow, r + grow, glow)
            rect.set(0f, 0f, w.toFloat(), h.toFloat())
        }
        fill.shader = shader
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null
        // Slow sheen moving across the glass (clipped to the pill).
        if (idleOn && GlassMotion.ripple()) {
            val save = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
            canvas.clipPath(clipPath)
            val period = 6f
            val phase = (time % period) / period
            val x = -h + (w + 2f * h) * phase
            val band = 9f * dm
            canvas.save()
            canvas.rotate(-16f, w / 2f, h / 2f)
            fill.color = Ui.withAlpha(Color.WHITE, (0.08f + glass * 0.10f).coerceIn(0f, 0.20f))
            canvas.drawRect(x - band, -h.toFloat(), x, h * 2f, fill)
            fill.color = Ui.withAlpha(Color.WHITE, (0.03f + glass * 0.05f).coerceIn(0f, 0.10f))
            canvas.drawRect(x - band * 2f, -h.toFloat(), x - band, h * 2f, fill)
            canvas.restore()
            canvas.restoreToCount(save)
        }
        // Rim with soft idle shimmer.
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = 1f + 0.55f * outlineExtra
        rim.strokeWidth = 1.2f * dm * outlineWidth
        rim.color = Ui.withAlpha(Color.WHITE, (outline * (0.72f + 0.16f * breath)).coerceIn(0f, 0.9f))
        canvas.drawRoundRect(rect, r, r, rim)
        if (idleOn && GlassMotion.ripple()) {
            val shimmer = ((0.20f + 0.18f * breath) * (0.45f + glass * 0.7f)).coerceIn(0f, 0.42f)
            if (sweepShader == null || sweepW != w || sweepH != h || sweepAccent != accent || sweepAlpha != shimmer) {
                sweepW = w; sweepH = h; sweepAccent = accent; sweepAlpha = shimmer
                // One cached sweep; rotation is a local matrix, so no gradient per frame.
                sweepShader = android.graphics.SweepGradient(
                    w / 2f, h / 2f,
                    intArrayOf(Color.TRANSPARENT, Ui.withAlpha(Color.WHITE, shimmer), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f)
                )
            }
            sweepMatrix.setRotate(time * 30f, w / 2f, h / 2f)
            sweepShader?.setLocalMatrix(sweepMatrix)
            rim.shader = sweepShader
            rim.strokeWidth = 1.6f * dm * outlineWidth
            canvas.drawRoundRect(rect, r, r, rim)
            rim.shader = null
        }
        // Pills and chips keep their text at a fixed size. Scaling the text inside a
        // tight pill clipped glyph edges during the beat pulse; the glass rim and glow
        // still pulse, so the chip stays lively without cutting any letters.
        super.onDraw(canvas)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        GlassMotion.register(this)
        BpmPulse.registerPulseText(this)
    }

    override fun onDetachedFromWindow() {
        GlassMotion.unregister(this)
        BpmPulse.unregisterPulseText(this)
        super.onDetachedFromWindow()
    }

    override fun needsIdleFrame(): Boolean = GlassMotion.press() || GlassMotion.ripple()

    override fun onMotionStopped() {}
}
