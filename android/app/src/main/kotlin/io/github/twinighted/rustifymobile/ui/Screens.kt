package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.Track

abstract class Screen(context: Context, protected val activity: MainActivity) : FrameLayout(context) {
    protected val dm = resources.displayMetrics.density
    protected val scroll = ScrollView(context)
    protected val content = LinearLayout(context)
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

    protected fun trackRow(track: Track, accentColor: Int, onClick: () -> Unit): View = PanelUi.trackRow(context, track, accentColor, onClick)

    protected fun simpleRow(title: String, subtitle: String, artUrl: String, colorHex: String?, accentColor: Int, onClick: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "$title, $subtitle"
            setOnClickListener { onClick() }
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

    protected fun spacer(heightDp: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (heightDp * dm).toInt())
    }
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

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
