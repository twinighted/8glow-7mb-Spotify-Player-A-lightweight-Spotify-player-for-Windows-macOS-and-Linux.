package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.widget.TextView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.SpyLogger
import io.github.twinighted.rustifymobile.core.Track

internal fun nowPlayingUri(activity: MainActivity): String? =
    (activity.application as io.github.twinighted.rustifymobile.RustifyApp).controller.state.track?.uri

/**
 * Top scrim that fades the list content under the status bar. Drawn only over the
 * status bar and a short strip below it; it never takes touches and costs one rect.
 */
internal class TopFadeOverlay(context: Context) : View(context) {
    private val dm = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shader: LinearGradient? = null
    private var scrollPx = 0
    var topInsetPx: Int = 0

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }

    fun refreshLayout() {
        val lp = layoutParams
        if (lp != null) {
            val h = topInsetPx + (28f * dm).toInt()
            if (lp.height != h) {
                lp.height = h
                layoutParams = lp
            }
        }
        shader = null
        invalidate()
    }

    /** Fade appears only once the list scrolls, so a resting header stays undimmed. */
    fun setScroll(scroll: Int) {
        if (scroll != scrollPx) {
            scrollPx = scroll
            invalidate()
        }
    }

    private fun gradientFor(h: Float): LinearGradient = LinearGradient(
        0f, 0f, 0f, h,
        intArrayOf(0xF5000000.toInt(), 0xE8000000.toInt(), 0x00000000),
        floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shader = if (h > 0) gradientFor(h.toFloat()) else null
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        if (h <= 0f || width <= 0) return
        val strength = (scrollPx / (8f * dm)).coerceIn(0f, 1f)
        if (strength <= 0f) return
        val sh = shader ?: gradientFor(h).also { shader = it }
        paint.shader = sh
        paint.alpha = (255f * strength).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), h, paint)
        paint.alpha = 255
        paint.shader = null
    }
}

abstract class Screen(context: Context, protected val activity: MainActivity) : FrameLayout(context) {
    protected val dm = resources.displayMetrics.density
    protected val scroll = ScrollView(context)
    protected val content = LinearLayout(context)
    private val topFade = TopFadeOverlay(context)
    protected var topInset = 0
    protected var bottomInset = 0
    protected var accent: Int = Ui.GREEN
    protected var isVisible: Boolean = false
    protected var dirty: Boolean = true
    /** Accent changed while hidden: restyle the retained content on next show without a session reset. */
    protected var restyle: Boolean = false

    init {
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.isVerticalScrollBarEnabled = false
        content.orientation = LinearLayout.VERTICAL
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topFade, LayoutParams(LayoutParams.MATCH_PARENT, 0).apply { gravity = Gravity.TOP })
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ -> topFade.setScroll(scrollY) }
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInset && bottom == bottomInset) return
        topInset = top
        bottomInset = bottom
        applyInsets()
    }

    protected open fun applyInsets() {
        // The ScrollView viewport starts below the status bar/cutout and ends above
        // the tab bar. clipToPadding keeps every scrolled row inside this box,
        // so no row ever draws under the clock or the tab bar.
        scroll.clipToPadding = true
        scroll.setPadding(0, topInset, 0, bottomInset)
        content.setPadding((20f * dm).toInt(), (14f * dm).toInt(), (20f * dm).toInt(), (16f * dm).toInt())
        topFade.topInsetPx = topInset
        topFade.refreshLayout()
    }

    open fun onShown() {
        isVisible = true
        if (dirty) {
            dirty = false
            restyle = false
            refresh()
        }
    }

    open fun onHidden() {
        isVisible = false
    }

    fun markDirty(refreshNow: Boolean = true) {
        dirty = true
        if (refreshNow && isVisible) {
            dirty = false
            refresh()
        }
    }

    open fun refresh() {}

    /** Re-renders the retained list so the now-playing dot follows the current song. */
    open fun refreshNowPlaying() {}

    open fun applyAccent(color: Int) {
        if (accent == color) return
        accent = color
        onAccentChanged()
    }

    /** Called when the global accent changed; screens re-tint their persistent views here. */
    protected open fun onAccentChanged() {}

    // ---- Shared building blocks ----

    protected fun artThumb(artUrl: String, colorHex: String?, accentColor: Int, sizeDp: Int): ArtView {
        val thumb = ArtView(context).apply {
            cornerDp = 14f
            insetDp = 4f
            accent = accentColor
            setTrack(
                Track(
                    id = artUrl.ifEmpty { "placeholder" }, uri = "", title = "", artist = "", artistId = "",
                    album = "", albumId = "", artUrl = artUrl, durationMs = 0L, colorHex = colorHex
                ),
                accentColor
            )
        }
        thumb.layoutParams = LinearLayout.LayoutParams((sizeDp * dm).toInt(), (sizeDp * dm).toInt())
        return thumb
    }

    protected fun currentTrackUri(): String? = nowPlayingUri(activity)

    protected fun trackRow(
        track: Track,
        accentColor: Int,
        isCurrent: Boolean = false,
        subtitleExtra: String = "",
        onClick: () -> Unit
    ): View = PanelUi.trackRow(context, track, accentColor, isCurrent, subtitleExtra, onClick)

    protected fun simpleRow(title: String, subtitle: String, artUrl: String, colorHex: String?, accentColor: Int, onClick: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "$title, $subtitle"
            setOnClickListener {
                if (AppState.settings.hapticEverywhere) runCatching { io.github.twinighted.rustifymobile.core.BeatHaptic.tick() }
                SpyLogger.event("UI", "row_tap title=$title subtitle=$subtitle screen=${SpyLogger.currentScreen ?: "?"}")
                onClick()
            }
            val v = (8f * dm).toInt()
            setPadding(v, v, v, v)
        }
        row.addView(artThumb(artUrl, colorHex, accentColor, 58))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        col.addView(Ui.label(context, title, 15.5f, Color.WHITE))
        col.addView(Ui.label(context, subtitle, 12.5f, Color.WHITE, 0.68f))
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins((10f * dm).toInt(), 0, 0, 0)
        row.addView(col, lp)
        return row
    }

    protected fun sectionTitle(text: String): TextView = Ui.label(context, text, 19f, Color.WHITE, 0.96f).apply {
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = (18f * dm).toInt()
        lp.bottomMargin = (4f * dm).toInt()
        layoutParams = lp
        val p = (6f * dm).toInt()
        setPadding(p, 0, p, 0)
    }

    protected fun smallTitle(text: String): TextView = Ui.label(context, text, 11.5f, Color.WHITE, 0.62f).apply {
        letterSpacing = 0.12f
        val p = (8f * dm).toInt()
        setPadding(p, (10f * dm).toInt(), p, (4f * dm).toInt())
    }

    protected fun messageCard(text: String): View = messageCardView(context, accent, text)

    protected fun errorCard(text: String, retryLabel: String = "Retry", onRetry: () -> Unit): View =
        messageCardView(context, accent, text, retryLabel, onRetry)

    /**
     * Home header: the Spotify logo and word "Spotify" (never Rustify) plus the
     * round account button with the small cached profile picture. Both pulse in
     * the song-art colour while a song plays and stay white when nothing plays.
     */
    protected fun spotifyHeader(subtitle: String, onAccount: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        col.addView(SpotifyBrandView(context, accent), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (38f * dm).toInt().coerceAtLeast((38f * dm).toInt())))
        col.addView(Ui.label(context, subtitle, 12.5f, Color.WHITE, 0.68f))
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (AppState.settings.homeVisualizer) {
            val visualizer = HomeVisualizerView(context, accent)
            val lpVis = LinearLayout.LayoutParams((66f * dm).toInt(), (34f * dm).toInt())
            lpVis.rightMargin = (10f * dm).toInt()
            row.addView(visualizer, lpVis)
        }
        val avatar = AvatarView(context).apply {
            setAccentColor(accent)
            setAvatar(AppState.avatarUrl, AppState.profileName)
            contentDescription = "Account and profile"
            setOnClickListener {
                if (AppState.settings.hapticEverywhere) runCatching { io.github.twinighted.rustifymobile.core.BeatHaptic.tick() }
                SpyLogger.event("UI", "tap button=account screen=${SpyLogger.currentScreen ?: "?"}")
                onAccount()
            }
        }
        val lpAvatar = LinearLayout.LayoutParams((46f * dm).toInt(), (46f * dm).toInt())
        row.addView(avatar, lpAvatar)
        return row
    }

    protected fun header(title: String, subtitle: String, actionIcon: String?, actionDesc: String?, onAction: (() -> Unit)?): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        col.addView(Ui.label(context, title, 27f, Color.WHITE))
        col.addView(Ui.label(context, subtitle, 12.5f, Color.WHITE, 0.68f))
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (actionIcon != null && onAction != null) {
            val btn = GlassButton(context).apply {
                configure(actionIcon, null, 48f, false, accent, 21f)
                contentDescription = actionDesc
                action = onAction
            }
            row.addView(btn)
        }
        return row
    }

    protected fun chipButton(label: String, active: Boolean, onClick: () -> Unit): GlassButton =
        GlassButton(context).apply {
            configure(null, label, 40f, active, accent)
            textSp = 13f
            this.active = active
            contentDescription = label
            action = onClick
        }

    protected fun chipRow(chips: List<GlassButton>): View {
        val hscroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        for (c in chips) {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (6f * dm).toInt()
            row.addView(c, lp)
        }
        hscroll.addView(row)
        return hscroll
    }

    /** Chip row that wraps onto more lines so no chip is ever cut off at the right edge. */
    protected fun wrapChipRow(chips: List<GlassButton>): View {
        val flow = ChipFlowLayout(context).apply {
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        for (c in chips) flow.addView(c)
        return flow
    }

    protected fun spacer(heightDp: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (heightDp * dm).toInt())
    }
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

/** Spotify logo mark and word in the song accent (white when idle), with a soft beat pulse. */
private class SpotifyBrandView(context: Context, accentColor: Int) : android.view.View(context) {
    private val dm = resources.displayMetrics.density
    private var accent: Int = accentColor
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Ui.font(context), Typeface.BOLD)
        textSize = Ui.sp(context, 27f)
    }

    init {
        contentDescription = "Spotify"
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        textPaint.textSize = Ui.sp(context, 27f)
        val w = (32f * dm + textPaint.measureText("Spotify") + 12f * dm).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize((38f * dm).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val s = AppState.settings
        val pulse = if (s.bpmPulse && s.pulseAllText) BpmPulse.value else if (s.bpmPulse) BpmPulse.value * 0.6f else 0f
        val c = accent
        val cy = height / 2f
        if (pulse > 0.01f) {
            glowPaint.color = Ui.withAlpha(c, (0.20f * pulse).coerceIn(0f, 0.25f))
            canvas.drawCircle(15f * dm, cy, (16f + 3f * pulse) * dm, glowPaint)
        }
        iconPaint.color = c
        Icons.draw(canvas, "spotify", 15f * dm, cy, 24f * dm, iconPaint)
        textPaint.textSize = Ui.sp(context, 27f)
        textPaint.color = c
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText("Spotify", 33f * dm, baseline, textPaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }
}

/**
 * Small wrapping chip container: places chips left to right and starts a new
 * line when the next chip would pass the right edge. Chips keep their measured
 * size, so every label stays fully inside the card and the screen.
 */
internal class ChipFlowLayout(context: Context) : android.view.ViewGroup(context) {
    private val gapPx = (6f * context.resources.displayMetrics.density + 0.5f).toInt()
    private val rowGapPx = (4f * context.resources.displayMetrics.density + 0.5f).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val maxWidth = if (widthMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val childWidthSpec = MeasureSpec.makeMeasureSpec(maxWidth.coerceAtLeast(0), MeasureSpec.AT_MOST)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var x = 0
        var rowHeight = 0
        var totalHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            child.measure(childWidthSpec, childHeightSpec)
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > 0 && x + cw > maxWidth) {
                totalHeight += rowHeight + rowGapPx
                x = 0
                rowHeight = 0
            }
            if (cw > maxWidth) {
                // Very wide chip: constrain it to the row and let it ellipsize inside its own space.
                child.measure(MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.EXACTLY), childHeightSpec)
            }
            x += child.measuredWidth + gapPx
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        totalHeight += rowHeight
        val w = if (widthMode == MeasureSpec.UNSPECIFIED) {
            (x - if (childCount > 0) gapPx else 0).coerceAtLeast(0)
        } else {
            MeasureSpec.getSize(widthMeasureSpec)
        }
        setMeasuredDimension(w, totalHeight + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val contentLeft = paddingLeft
        val contentRight = r - l - paddingRight
        var x = contentLeft
        var y = paddingTop
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > contentLeft && x + cw > contentRight) {
                x = contentLeft
                y += rowHeight + rowGapPx
                rowHeight = 0
            }
            child.layout(x, y, x + cw, y + ch)
            x += cw + gapPx
            rowHeight = maxOf(rowHeight, ch)
        }
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
}

internal fun messageCardView(
    context: Context,
    accent: Int,
    text: String,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null
): View {
    val dm = context.resources.displayMetrics.density
    val card = GlassCard(context).apply {
        cornerDp = 22f
        this.accent = accent
    }
    val col = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        val p = (20f * dm).toInt()
        setPadding(p, p, p, p)
    }
    val tv = Ui.label(context, text, 14.5f, Color.WHITE, 0.80f).apply {
        gravity = Gravity.CENTER
        maxLines = 5
        ellipsize = null
    }
    col.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    if (retryLabel != null && onRetry != null) {
        val icon = if (retryLabel == "Sign in") "spotify" else "repeat"
        val retry = GlassButton(context).apply {
            configure(icon, retryLabel, 42f, false, accent, 16f)
            textSp = 13.5f
            contentDescription = retryLabel
            action = onRetry
        }
        val lpRetry = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRetry.topMargin = (10f * dm).toInt()
        col.addView(retry, lpRetry)
    }
    card.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    lp.topMargin = (8f * dm).toInt()
    card.layoutParams = lp
    return card
}
