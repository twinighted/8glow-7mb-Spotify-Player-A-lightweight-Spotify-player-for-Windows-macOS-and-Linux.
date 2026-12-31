package io.github.twinighted.rustifymobile.ui
import kotlin.math.pow

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

/** Shared look-and-feel tokens: Fredoka One, True Black, song colours and glass math. */
object Ui {
    const val GREEN = 0xFF1ED760.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    private var cachedFont: Typeface? = null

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
        TextView(context).apply {
            this.text = text
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(withAlpha(color, alpha))
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

    /** Translucent input field used by Search, DJ, Custom CSS and Login. */
    fun glassInput(context: Context, hint: String): android.widget.EditText =
        android.widget.EditText(context).apply {
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(WHITE)
            setHintTextColor(withAlpha(WHITE, 0.5f))
            this.hint = hint
            isSingleLine = true
            includeFontPadding = false
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 22f)
                setColor(withAlpha(mix(WHITE, GREEN, 0.12f), 0.14f))
                setStroke(dp(context, 1.3f).toInt(), withAlpha(WHITE, 0.42f))
            }
            val px = dp(context, 18f).toInt()
            val py = dp(context, 12f).toInt()
            setPadding(px, py, px, py)
        }

    /** Small glass pill label (badges, tags). */
    fun pill(context: Context, text: CharSequence, accent: Int, textSizeSp: Float = 11.5f): TextView =
        TextView(context).apply {
            this.text = text
            typeface = font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            setTextColor(withAlpha(WHITE, 0.92f))
            letterSpacing = 0.08f
            includeFontPadding = false
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(context, 20f)
                setColor(withAlpha(mix(accent, WHITE, 0.10f), 0.26f))
                setStroke(dp(context, 1.2f).toInt(), withAlpha(WHITE, 0.55f))
            }
            val px = dp(context, 14f).toInt()
            val py = dp(context, 6f).toInt()
            setPadding(px, py, px, py)
        }
}
