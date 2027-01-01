package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.core.AppState

/**
 * First-run starter guide. A short glass-card flow that explains the app and
 * where the main settings live. It never changes a setting: shader effects and
 * haptics stay off until the user turns them on inside Settings.
 *
 * The guide has no timers or frame callbacks. Only the normal GlassMotion
 * button motion runs while it is visible.
 */
class SetupGuideView(context: Context) : FrameLayout(context) {
    /** Called with true on Finish (go Home) and false on Skip. */
    var onClosed: ((Boolean) -> Unit)? = null

    private data class Step(val title: String, val body: String)

    private val steps = listOf(
        Step(
            "Your account",
            "Sign in with your Spotify account; your sign-in tokens stay on this phone."
        ),
        Step(
            "Song colours",
            "Song colour takes the look from the album art, or pick Custom colour and set Outline opacity."
        ),
        Step(
            "Animations",
            "Open Animations for the master switch, speed, text and thumbnail pulses, haptic ticks and Hide tab labels."
        ),
        Step(
            "Shader and weather effects",
            "Shader and weather effects are off by default; this will increase GPU load and decrease battery life."
        ),
        Step(
            "Sound",
            "Turn on Volume normalise to level quiet songs with Spotify track loudness; audio quality stays fixed at 160 kbps."
        ),
        Step(
            "Downloads and cache",
            "Set the cache limit and use Clear cache; saved downloads are kept."
        ),
        Step(
            "Bottom bar",
            "Choose Home, Search and Library for the bottom bar and hide labels if you like; Settings always stays."
        ),
        Step(
            "Discord status",
            "Discord status is never faked and needs your own Discord Application ID plus Discord sign-in; tokens stay on this phone."
        ),
        Step(
            "Media controls",
            "Use the notification, lock screen and HyperOS island controls while music plays."
        ),
        Step(
            "Sleep timer",
            "Set a sleep timer to fade out the volume and stop playback."
        ),
        Step(
            "Wrapped",
            "Wrapped keeps local-only listening stats on this phone, shows your top songs and artists, and uses no timers when stopped."
        )
    )

    private val dm = resources.displayMetrics.density
    private var stepIndex = 0

    private val stepLabel: TextView = label(12f, 0.62f).apply {
        letterSpacing = 0.08f
    }
    private val titleView: TextView = label(23f, 0.98f).apply {
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setLineSpacing(0f, 0.96f)
    }
    private val bodyView: TextView = label(15f, 0.80f).apply {
        maxLines = 6
        ellipsize = null
        setLineSpacing(2f * dm, 1f)
    }
    private val skipButton: GlassButton = GlassButton(context)
    private val backButton: GlassButton = GlassButton(context)
    private val nextButton: GlassButton = GlassButton(context)

    init {
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setBackgroundColor(0xCC000000.toInt())
        contentDescription = "Starter setup guide"

        val card = GlassCard(context).apply {
            cornerDp = 26f
            accent = Ui.WHITE
            contentDescription = "Setup guide card"
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (22f * dm).toInt()
            setPadding(p, (20f * dm).toInt(), p, (18f * dm).toInt())
        }
        column.addView(stepLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val lpTitle = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpTitle.topMargin = (10f * dm).toInt()
        column.addView(titleView, lpTitle)
        val lpBody = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBody.topMargin = (10f * dm).toInt()
        column.addView(bodyView, lpBody)

        // A small fixed-height scroll area keeps the card usable on very short screens.
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val maxScroll = (resources.displayMetrics.heightPixels * 0.58f).toInt().coerceAtLeast((180f * dm).toInt())
        card.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, maxScroll))

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        configureButton(skipButton, "Skip", false)
        configureButton(backButton, "Back", false)
        configureButton(nextButton, "Next", true)
        skipButton.contentDescription = "Skip setup guide"
        backButton.contentDescription = "Previous setup step"
        nextButton.contentDescription = "Next setup step"

        val lpSkip = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val lpBack = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val lpNext = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f)
        lpBack.leftMargin = (6f * dm).toInt()
        lpNext.leftMargin = (6f * dm).toInt()
        buttons.addView(skipButton, lpSkip)
        buttons.addView(backButton, lpBack)
        buttons.addView(nextButton, lpNext)
        val lpButtons = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpButtons.topMargin = (14f * dm).toInt()
        card.addView(buttons, lpButtons)

        val screenW = resources.displayMetrics.widthPixels
        val cardW = minOf(screenW - (24f * dm).toInt(), (430f * dm).toInt()).coerceAtLeast(1)
        addView(card, LayoutParams(
            cardW,
            LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ).apply {
            val side = (14f * dm).toInt()
            leftMargin = side
            rightMargin = side
        })

        skipButton.action = { close(false) }
        backButton.action = { if (stepIndex > 0) goTo(stepIndex - 1) }
        nextButton.action = {
            if (stepIndex >= steps.lastIndex) close(true) else goTo(stepIndex + 1)
        }
        renderStep()
    }

    private fun label(sizeSp: Float, alpha: Float): TextView = Ui.pulseableText(context, guard = true).apply {
        typeface = Ui.font(context)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp * Ui.textScale)
        setTextColor(Ui.withAlpha(Color.WHITE, alpha))
        includeFontPadding = false
        gravity = Gravity.START
    }

    private fun configureButton(button: GlassButton, text: String, filled: Boolean) {
        button.configure(null, text, 42f, filled, guideAccent())
        button.textSp = 13.5f
        button.glowDp = 4f
    }

    private fun guideAccent(): Int {
        // Neutral white unless the user picked a custom colour; never green while nothing plays.
        return AppState.settings.accentColor(Ui.WHITE)
    }

    private fun goTo(index: Int) {
        stepIndex = index.coerceIn(0, steps.lastIndex)
        renderStep()
    }

    private fun renderStep() {
        val step = steps[stepIndex]
        val accent = guideAccent()
        stepLabel.text = "SETUP GUIDE  ·  ${stepIndex + 1} / ${steps.size}"
        titleView.text = step.title
        bodyView.text = step.body
        skipButton.setAccentColor(accent)
        backButton.setAccentColor(accent)
        nextButton.setAccentColor(accent)
        backButton.visibility = if (stepIndex > 0) View.VISIBLE else View.INVISIBLE
        backButton.isEnabled = stepIndex > 0
        backButton.alpha = if (stepIndex > 0) 1f else 0f
        val last = stepIndex >= steps.lastIndex
        nextButton.configure(null, if (last) "Finish" else "Next", 42f, last, accent)
        nextButton.textSp = 13.5f
        nextButton.glowDp = 4f
        nextButton.contentDescription = if (last) "Finish setup guide and go to Home" else "Next setup step"
        contentDescription = "Starter setup guide, step ${stepIndex + 1} of ${steps.size}"
    }

    private fun close(finished: Boolean) {
        val cb = onClosed
        hide()
        cb?.invoke(finished)
    }

    /** Shows the guide from the first step. */
    fun show() {
        stepIndex = 0
        renderStep()
        visibility = View.VISIBLE
        bringToFront()
        requestLayout()
    }

    /** Hides the guide; no timer or callback keeps running. */
    fun hide() {
        visibility = View.GONE
    }

    fun isShowing(): Boolean = visibility == View.VISIBLE

    /** Swallows taps outside the card so screens behind the guide never react. */
    override fun onTouchEvent(event: MotionEvent): Boolean = true
}
