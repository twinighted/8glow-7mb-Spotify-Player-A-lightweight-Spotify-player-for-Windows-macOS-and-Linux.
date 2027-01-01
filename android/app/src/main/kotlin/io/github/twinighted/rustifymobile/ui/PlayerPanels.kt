package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Lyrics
import io.github.twinighted.rustifymobile.core.PlayerController
import io.github.twinighted.rustifymobile.core.SpyLogger
import io.github.twinighted.rustifymobile.core.Track

/** Shared small helpers for the player panels. */
internal object PanelUi {
    fun scrollColumn(context: Context): Pair<ScrollView, LinearLayout> {
        val dm = context.resources.displayMetrics.density
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (14f * dm).toInt()
            setPadding(p, p, p, p)
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return scroll to col
    }

    fun trackRow(
        context: Context,
        track: Track,
        accent: Int,
        isCurrent: Boolean = false,
        subtitleExtra: String = "",
        onClick: () -> Unit
    ): View {
        val dm = context.resources.displayMetrics.density
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "${track.title} by ${track.artist}" + if (isCurrent) ", now playing" else ""
            setOnClickListener {
                if (AppState.settings.hapticEverywhere) runCatching { io.github.twinighted.rustifymobile.core.BeatHaptic.tick() }
                SpyLogger.event("UI", "track_tap title=${track.title} artist=${track.artist} current=$isCurrent screen=${SpyLogger.currentScreen ?: "?"}")
                onClick()
            }
            val v = (8f * dm).toInt()
            setPadding(v, v, v, v)
        }
        val art = ArtView(context).apply {
            cornerDp = 12f
            insetDp = 5f
            this.accent = accent
            setTrack(track, accent)
        }
        row.addView(art, LinearLayout.LayoutParams((54f * dm).toInt(), (54f * dm).toInt()))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Small accent dot and tinted title mark the song that is playing now; no moving bars.
        val titleText = if (isCurrent) Ui.mix(Color.WHITE, accent, 0.42f) else Color.WHITE
        val title = Ui.label(context, track.title, 15f, titleText)
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (isCurrent) {
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accent)
                }
                contentDescription = "Now playing"
            }
            val d = (7f * dm).toInt().coerceAtLeast(2)
            val lpDot = LinearLayout.LayoutParams(d, d)
            lpDot.rightMargin = (6f * dm).toInt()
            titleRow.addView(dot, lpDot)
        }
        titleRow.addView(title)
        col.addView(titleRow)
        val sub = Ui.label(context, if (subtitleExtra.isNotEmpty()) "${track.artist} · $subtitleExtra" else track.artist, 12f, Color.WHITE, 0.68f)
        col.addView(sub)
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins((10f * dm).toInt(), 0, (6f * dm).toInt(), 0)
        row.addView(col, lp)
        val dur = Ui.label(context, io.github.twinighted.rustifymobile.core.Json.formatTime(track.durationMs), 12f, Color.WHITE, 0.55f)
        row.addView(dur)
        return row
    }
}

/**
 * Reference-style lyrics sheet: small art/title/artist/star/dots header,
 * large left-aligned lines with bright current lines and smooth scrolling,
 * English translations under original lines, globe and 文A buttons and a caption.
 */
class LyricsPanel(
    context: Context,
    private val controller: PlayerController,
    private val onLike: () -> Unit,
    private val onMore: () -> Unit,
    private val onTranslateToggle: () -> Unit,
    private val onInfo: (String) -> Unit
) : LinearLayout(context) {
    private val dm = resources.displayMetrics.density
    private val headerArt = ArtView(context).apply { cornerDp = 12f; insetDp = 3f }
    private val titleView = Ui.label(context, "", 16f, Color.WHITE).apply { maxLines = 1 }
    private val artistView = Ui.label(context, "", 12f, Color.WHITE, 0.68f).apply { maxLines = 1 }
    private val starBtn = GlassButton(context)
    private val moreBtn = GlassButton(context)
    private val linesScroll = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        clipToPadding = true
        val v = (10f * dm).toInt()
        setPadding(0, v, 0, v)
    }
    private val linesColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START
        setPadding((20f * dm).toInt(), (4f * dm).toInt(), (20f * dm).toInt(), (14f * dm).toInt())
    }
    private val globeBtn = GlassButton(context)
    private val translateBtn = GlassButton(context)
    private val caption = Ui.label(context, "", 12f, Color.WHITE, 0.64f).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = null
    }
    private val rowViews = ArrayList<LinearLayout>()
    private val origViews = ArrayList<TextView>()
    private val transViews = ArrayList<TextView>()
    private var boundLyrics: Lyrics? = null
    private var boundLoading = false
    private var translationOn = true
    private var downloaded = false
    private var activeIndex = -1
    private var accent = Ui.GREEN
    private var trackKey = ""
    private var showLanguage = false
    private var needsRebuild = true
    private var pendingScrollIndex = -1
    private var centered = false

    init {
        orientation = LinearLayout.VERTICAL
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = (16f * dm).toInt()
            setPadding(p, (2f * dm).toInt(), p, (6f * dm).toInt())
        }
        headerArt.layoutParams = LinearLayout.LayoutParams((44f * dm).toInt(), (44f * dm).toInt())
        header.addView(headerArt)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        texts.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        texts.addView(artistView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val lpTexts = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpTexts.setMargins((10f * dm).toInt(), 0, (4f * dm).toInt(), 0)
        header.addView(texts, lpTexts)
        starBtn.configure("star", null, 40f, false, accent, 18f)
        starBtn.contentDescription = "Favourite"
        starBtn.action = { onLike() }
        header.addView(starBtn)
        moreBtn.configure("more", null, 40f, false, accent, 18f)
        moreBtn.contentDescription = "More options"
        moreBtn.action = { onMore() }
        header.addView(moreBtn)
        addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        linesScroll.addView(linesColumn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(linesScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = (14f * dm).toInt()
            setPadding(p, (6f * dm).toInt(), p, (18f * dm).toInt())
        }
        globeBtn.configure("globe", null, 42f, false, accent, 19f)
        globeBtn.contentDescription = "Lyrics language"
        globeBtn.action = {
            val lang = languageName(boundLyrics?.language.orEmpty())
            if (lang.isEmpty()) onInfo("Language is not detected for this song.")
            else {
                showLanguage = !showLanguage
                updateFooter()
            }
        }
        footer.addView(globeBtn)
        val lpCaption = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpCaption.setMargins((8f * dm).toInt(), 0, (8f * dm).toInt(), 0)
        footer.addView(caption, lpCaption)
        translateBtn.configure("translate", null, 42f, false, accent, 19f)
        translateBtn.contentDescription = "Translate lyrics to English"
        translateBtn.action = { onTranslateToggle() }
        footer.addView(translateBtn)
        addView(footer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun bindHeader(track: Track?, accentColor: Int, liked: Boolean) {
        accent = accentColor
        val key = (track?.id ?: "") + "|" + (track?.artUrl ?: "")
        headerArt.accent = accentColor
        if (key != trackKey) {
            trackKey = key
            headerArt.setTrack(track, accentColor)
        }
        titleView.text = track?.title ?: "Nothing playing"
        artistView.text = track?.artist ?: ""
        starBtn.setAccentColor(accentColor)
        moreBtn.setAccentColor(accentColor)
        globeBtn.setAccentColor(accentColor)
        translateBtn.setAccentColor(accentColor)
        setLiked(liked)
    }

    fun setLiked(liked: Boolean) {
        starBtn.setActiveState(liked)
        starBtn.invalidate()
    }

    fun setDownloaded(value: Boolean) {
        if (downloaded == value) return
        downloaded = value
        updateFooter()
    }

    fun bind(lyrics: Lyrics?, loading: Boolean, accentColor: Int, translationOn: Boolean, liked: Boolean, downloaded: Boolean, track: Track?) {
        val translationChanged = this.translationOn != translationOn
        this.translationOn = translationOn
        this.downloaded = downloaded
        bindHeader(track, accentColor, liked)
        val centerWanted = AppState.settings.lyricsCentered
        if (needsRebuild || boundLyrics !== lyrics || boundLoading != loading || centered != centerWanted) {
            centered = centerWanted
            boundLyrics = lyrics
            boundLoading = loading
            needsRebuild = false
            activeIndex = -1
            showLanguage = false
            rebuild(lyrics, loading)
        } else if (translationChanged) {
            applyTranslationVisibility()
            applyHighlight(controller.positionMs(), false, force = true)
        }
        updateFooter()
    }

    /** Frees the per-line TextViews while the sheet is closed to keep memory low. */
    fun clearRows() {
        linesColumn.removeAllViews()
        rowViews.clear()
        origViews.clear()
        transViews.clear()
        boundLyrics = null
        boundLoading = false
        activeIndex = -1
        pendingScrollIndex = -1
        needsRebuild = true
    }

    /** Scroll target that keeps the current row below the list top and fully inside the sheet. */
    private fun scrollTargetFor(row: View): Int {
        val rowTop = row.top + linesColumn.top
        val rowBottom = rowTop + row.height
        val padTop = linesScroll.paddingTop
        val padBottom = linesScroll.paddingBottom
        val viewport = (linesScroll.height - padTop - padBottom).coerceAtLeast(1)
        val desired = rowTop - (viewport - row.height) / 3
        val maxContent = (linesColumn.height + padTop + padBottom - linesScroll.height).coerceAtLeast(0)
        // Never scroll so far that the row top goes under the header/list padding.
        val maxToKeepTop = (rowTop - padTop - (2f * dm).toInt()).coerceAtLeast(0)
        val maxAllowed = minOf(maxContent, maxToKeepTop)
        val minToKeepBottom = (rowBottom - linesScroll.height + padBottom).coerceAtLeast(0)
        val minAllowed = minOf(minToKeepBottom, maxAllowed)
        return desired.coerceIn(minAllowed, maxAllowed)
    }

    private val postedScroll = object : Runnable {
        override fun run() {
            val idx = pendingScrollIndex
            if (idx < 0 || idx != activeIndex || idx !in rowViews.indices) return
            val row = rowViews[idx]
            if (row.height <= 0 || linesScroll.height <= 0) {
                // Wait for the sheet's first layout pass, then place the current line.
                if (isShown && linesScroll.isAttachedToWindow && activeIndex == idx) linesScroll.post(this)
                return
            }
            pendingScrollIndex = -1
            linesScroll.smoothScrollTo(0, scrollTargetFor(row))
        }
    }

    private fun applyLineAlignment() {
        linesColumn.gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
        for (row in rowViews) row.gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
        for (v in origViews) {
            v.gravity = if (centered) Gravity.CENTER else Gravity.START
            v.textAlignment = if (centered) View.TEXT_ALIGNMENT_CENTER else View.TEXT_ALIGNMENT_VIEW_START
        }
        for (v in transViews) {
            v.gravity = if (centered) Gravity.CENTER else Gravity.START
            v.textAlignment = if (centered) View.TEXT_ALIGNMENT_CENTER else View.TEXT_ALIGNMENT_VIEW_START
        }
    }

    /** Crisp lyric text: plain TextView, no shadow, no software layer, safe side padding. */
    private fun lyricText(text: CharSequence, sizeSp: Float, alpha: Float, centeredNow: Boolean, topPadDp: Float = 0f): TextView =
        TextView(context).apply {
            this.text = text
            typeface = Ui.font(context)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(Ui.withAlpha(Color.WHITE, alpha))
            gravity = if (centeredNow) Gravity.CENTER else Gravity.START
            textAlignment = if (centeredNow) View.TEXT_ALIGNMENT_CENTER else View.TEXT_ALIGNMENT_VIEW_START
            includeFontPadding = false
            maxLines = 6
            ellipsize = null
            setLineSpacing(2f * dm, 1f)
            val hp = (4f * dm).toInt()
            setPadding(hp, (topPadDp * dm).toInt(), hp, 0)
            setShadowLayer(0f, 0f, 0f, 0)
            setBackgroundColor(Color.TRANSPARENT)
            paint.isSubpixelText = true
            setLayerType(View.LAYER_TYPE_NONE, null)
        }

    private fun rebuild(lyrics: Lyrics?, loading: Boolean) {
        linesColumn.removeAllViews()
        rowViews.clear()
        origViews.clear()
        transViews.clear()
        centered = AppState.settings.lyricsCentered
        linesColumn.gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
        if (loading) {
            addStatus("Finding lyrics…", null)
            return
        }
        if (lyrics == null || lyrics.isEmpty) {
            val msg = lyrics?.error ?: if (lyrics?.instrumental == true) "Instrumental track" else "Lyrics unavailable"
            addStatus(msg, if (lyrics?.instrumental != true && lyrics?.error != null) "Try again" else null)
            return
        }
        if (lyrics.instrumental) {
            addStatus("Instrumental track", null)
            return
        }
        val items = if (lyrics.synced.isNotEmpty()) {
            lyrics.synced
        } else {
            lyrics.plain.mapIndexed { i, s -> io.github.twinighted.rustifymobile.core.LyricLine(-1L, s, lyrics.plainTranslations.getOrElse(i) { "" }) }
        }
        for (line in items) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
                val hp = (6f * dm).toInt()
                val vp = (9f * dm).toInt()
                setPadding(hp, vp, hp, vp)
                if (line.timeMs >= 0) {
                    isClickable = true
                    contentDescription = "Seek to ${line.text}"
                    setOnClickListener {
                        SpyLogger.event("UI", "lyric_seek targetMs=${line.timeMs} title=${controller.state.track?.title ?: ""} screen=${SpyLogger.currentScreen ?: "player"}")
                        controller.seekTo(line.timeMs)
                    }
                }
            }
            val orig = lyricText(line.text, 21f, 0.56f, centered).apply {
                setTextColor(Ui.withAlpha(Color.WHITE, 0.56f))
            }
            val trans = lyricText(line.translation, 14f, 0.44f, centered, topPadDp = 3f).apply {
                visibility = if (translationOn && line.translation.isNotBlank()) View.VISIBLE else View.GONE
            }
            row.addView(orig, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(trans, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            rowViews.add(row)
            origViews.add(orig)
            transViews.add(trans)
            linesColumn.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        applyLineAlignment()
    }

    private fun applyTranslationVisibility() {
        for (i in transViews.indices) {
            transViews[i].visibility = if (translationOn && transViews[i].text.isNotBlank()) View.VISIBLE else View.GONE
        }
    }

    private fun addStatus(message: String, retryLabel: String?) {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val p = (14f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(Ui.plainLabel(context, message, 15f, Color.WHITE, 0.75f).apply {
            gravity = Gravity.CENTER
            maxLines = 3
        })
        if (retryLabel != null) {
            val btn = GlassButton(context).apply {
                configure("repeat", retryLabel, 42f, false, accent, 16f)
                textSp = 14f
                action = {
                    SpyLogger.event("UI", "lyrics_reload translation=$translationOn screen=${SpyLogger.currentScreen ?: "player"}")
                    controller.reloadLyrics(translationOn, force = translationOn)
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (8f * dm).toInt()
            col.addView(btn, lp)
        }
        linesColumn.addView(col, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private var pulsedIndex = -1

    /** Current lyric line pulses on the real playback beat when the setting is on. */
    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        val s = AppState.settings
        val on = s.animations && s.bpmPulse && s.pulseLyrics
        val idx = if (on) activeIndex else -1
        if (pulsedIndex != idx && pulsedIndex in origViews.indices) {
            val old = origViews[pulsedIndex]
            old.scaleX = 1f
            old.scaleY = 1f
            old.alpha = 1f
        }
        if (idx in origViews.indices) {
            val v = origViews[idx]
            val pulse = BpmPulse.value
            // Small uniform scale around the line's own centre: the reserved 20 dp
            // side padding and clip below keep it inside the lyrics sheet only.
            val k = 1f + 0.018f * pulse.coerceIn(0f, 1f)
            v.pivotX = v.width.coerceAtLeast(1) / 2f
            v.pivotY = v.height.coerceAtLeast(1) / 2f
            v.scaleX = k
            v.scaleY = k
            v.alpha = 0.86f + 0.14f * pulse
        }
        pulsedIndex = idx
        super.dispatchDraw(canvas)
    }

    override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
        // The lyrics list is always clipped to its own sheet viewport, so a pulsing
        // line can never grow past the card edge or over the title/footer rows.
        if (child === linesScroll) {
            val save = canvas.save()
            canvas.clipRect(
                child.left.toFloat(), child.top.toFloat(),
                child.right.toFloat(), child.bottom.toFloat()
            )
            val ok = super.drawChild(canvas, child, drawingTime)
            canvas.restoreToCount(save)
            return ok
        }
        return super.drawChild(canvas, child, drawingTime)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.animations && AppState.settings.bpmPulse && AppState.settings.pulseLyrics }
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }

    /** Moves highlight and scrolls the current line into place. Called from the progress tick only. */
    fun highlight(positionMs: Long, autoScroll: Boolean) {
        applyHighlight(positionMs, autoScroll, force = false)
    }

    private fun applyHighlight(positionMs: Long, autoScroll: Boolean, force: Boolean) {
        val lyrics = boundLyrics ?: return
        if (lyrics.synced.isEmpty() || origViews.isEmpty()) return
        val idx = lyrics.lineIndexAt(positionMs)
        if (!force && idx == activeIndex) {
            // Reopening the panel before its first layout pass keeps the pending scroll.
            if (autoScroll && pendingScrollIndex == idx) linesScroll.post(postedScroll)
            return
        }
        activeIndex = idx
        for (i in origViews.indices) {
            val active = i == idx
            origViews[i].setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (active) 26f else 21f)
            origViews[i].setTextColor(Ui.withAlpha(Color.WHITE, if (active) 1f else if (i < idx) 0.36f else 0.56f))
            transViews[i].setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (active) 16f else 14f)
            transViews[i].setTextColor(Ui.withAlpha(Color.WHITE, if (active) 0.86f else 0.44f))
        }
        if (autoScroll && idx in rowViews.indices) {
            val row = rowViews[idx]
            if (linesScroll.height > 0 && row.height > 0) {
                pendingScrollIndex = -1
                linesScroll.smoothScrollTo(0, scrollTargetFor(row))
            } else {
                // Rows rebuilt a moment ago are not laid out yet: scroll after the layout pass.
                pendingScrollIndex = idx
                linesScroll.post(postedScroll)
            }
        } else {
            pendingScrollIndex = -1
        }
    }

    private fun updateFooter() {
        val lyrics = boundLyrics
        val has = lyrics?.hasTranslation == true
        val lang = languageName(lyrics?.language.orEmpty())
        val text = when {
            showLanguage && lang.isNotEmpty() -> "$lang lyrics"
            boundLoading -> "Finding lyrics…"
            translationOn && has -> "Translated to English"
            downloaded -> "Lyrics saved with this download"
            translationOn && !has && lang.equals("English", true) -> "English lyrics"
            translationOn && !has && lang.isNotEmpty() -> "Original lyrics · No English translation"
            !translationOn && has -> "Tap translate for English"
            else -> "Original lyrics"
        }
        caption.text = text
        globeBtn.setActiveState(showLanguage)
        globeBtn.invalidate()
        translateBtn.setActiveState(translationOn)
        translateBtn.filled = translationOn && has
        translateBtn.invalidate()
    }

    private fun languageName(code: String): String {
        val c = code.trim().lowercase().substringBefore('-').substringBefore('_')
        if (c.isEmpty()) return ""
        if (c == "en") return "English"
        return when (c) {
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese"
            "es" -> "Spanish"
            "fr" -> "French"
            "de" -> "German"
            "pt" -> "Portuguese"
            "it" -> "Italian"
            "ru" -> "Russian"
            "ar" -> "Arabic"
            "hi" -> "Hindi"
            "th" -> "Thai"
            "vi" -> "Vietnamese"
            "id" -> "Indonesian"
            "tr" -> "Turkish"
            "nl" -> "Dutch"
            "pl" -> "Polish"
            "sv" -> "Swedish"
            "uk" -> "Ukrainian"
            "ms" -> "Malay"
            "fil" -> "Filipino"
            "tl" -> "Filipino"
            else -> c.uppercase()
        }
    }
}

/** Sleep timer length picker, opened by holding the moon button in the full player. */
class SleepTimerPanel(
    context: Context,
    private val controller: PlayerController,
    private val onChanged: () -> Unit
) : ScrollView(context) {
    private val dm = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18f * dm).toInt()
        setPadding(p, p, p, p)
    }
    private val statusView = Ui.label(context, "", 18f, Color.WHITE)
    private val chipsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val options = listOf(0 to "Off", 5 to "5 min", 10 to "10 min", 15 to "15 min", 30 to "30 min", 45 to "45 min", 60 to "60 min")
    private val chips = LinkedHashMap<Int, GlassButton>()
    private var accent = Ui.GREEN

    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        column.addView(Ui.label(context, "SLEEP TIMER", 11.5f, Color.WHITE, 0.62f).apply { letterSpacing = 0.12f })
        column.addView(statusView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8f * dm).toInt() })
        column.addView(Ui.label(
            context,
            "Fades the volume out over about 6 seconds and then stops playback. Tap the moon button to turn the timer on or off; hold it to choose a different length. This is the same timer as Settings > Sleep timer.",
            13f, Color.WHITE, 0.68f
        ).apply {
            maxLines = 5
            ellipsize = null
            setLineSpacing(2f * dm, 1f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (6f * dm).toInt() }
        })
        for ((mins, label) in options) {
            val chip = GlassButton(context).apply {
                configure(null, label, 36f, false, Ui.GREEN)
                textSp = 12.5f
                contentDescription = if (mins == 0) "Turn sleep timer off" else "Set sleep timer to $mins minutes"
                action = {
                    SpyLogger.event("UI", "sleep_timer_pick min=$mins screen=${SpyLogger.currentScreen ?: "player"}")
                    controller.setSleepTimer(mins)
                    bind(accent)
                    onChanged()
                }
            }
            chips[mins] = chip
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (6f * dm).toInt()
            chipsRow.addView(chip, lp)
        }
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipsRow)
        }
        column.addView(chipScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (10f * dm).toInt() })
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(accentColor: Int) {
        accent = accentColor
        val remain = controller.sleepTimerRemainingMinutes()
        val selected = controller.sleepTimerMinutes()
        statusView.text = if (remain > 0) "Sleep timer set for $remain more minutes." else "Sleep timer off."
        val selectedMins = if (remain > 0) selected else 0
        for ((mins, chip) in chips) {
            val filledChip = mins == selectedMins
            chip.accent = accentColor
            chip.filled = filledChip
            chip.active = filledChip
            chip.invalidate()
        }
    }
}

/** Three-dot menu sheet with the rest of the full-player actions. */
class MorePanel(
    context: Context,
    private val onDownload: () -> Unit,
    private val onShare: () -> Unit,
    private val onDj: () -> Unit
) : ScrollView(context) {
    private val dm = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18f * dm).toInt()
        setPadding(p, (8f * dm).toInt(), p, p)
    }
    private val downloadBtn = GlassButton(context)
    private var accent = Ui.GREEN

    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        column.addView(Ui.label(context, "More options", 11.5f, Color.WHITE, 0.62f).apply { letterSpacing = 0.12f })
        downloadBtn.configure("download", "Download", 46f, false, accent, 18f)
        downloadBtn.textSp = 14f
        downloadBtn.action = {
            SpyLogger.event("UI", "more_download screen=${SpyLogger.currentScreen ?: "player"}")
            onDownload()
        }
        column.addView(downloadBtn, rowLp())
        val share = GlassButton(context).apply {
            configure("share", "Copy song link", 46f, false, accent, 18f)
            textSp = 14f
            action = {
                SpyLogger.event("UI", "more_share screen=${SpyLogger.currentScreen ?: "player"}")
                onShare()
            }
        }
        column.addView(share, rowLp())
        val dj = GlassButton(context).apply {
            configure("dj", "Build DJ mix", 46f, false, accent, 18f)
            textSp = 14f
            action = {
                SpyLogger.event("UI", "more_dj screen=${SpyLogger.currentScreen ?: "player"}")
                onDj()
            }
        }
        column.addView(dj, rowLp())
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun rowLp(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = (8f * dm).toInt()
    }

    fun bind(accentColor: Int, downloaded: Boolean) {
        accent = accentColor
        downloadBtn.setAccentColor(accentColor)
        downloadBtn.iconName = if (downloaded) "downloaded" else "download"
        downloadBtn.text = if (downloaded) "Remove download" else "Download for offline"
        downloadBtn.requestLayout()
        downloadBtn.invalidate()
    }
}

/** Up next queue with the current song pinned on top. */
class QueuePanel(context: Context, private val controller: PlayerController) : ScrollView(context) {
    private val dm = resources.displayMetrics.density
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var accent = Ui.GREEN

    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun bind(accentColor: Int) {
        accent = accentColor
        column.removeAllViews()
        val state = controller.state
        val current = state.track
        val upcoming = controller.queue
        if (current == null) {
            val empty = Ui.label(context, "Nothing playing yet. Pick a song to start the queue.", 14f, Color.WHITE, 0.7f).apply {
                gravity = Gravity.CENTER
                setPadding(0, (28f * dm).toInt(), 0, 0)
            }
            column.addView(empty)
            return
        }
        val pad = (8f * dm).toInt()
        column.setPadding(pad, pad, pad, pad)
        column.addView(sectionLabel("NOW PLAYING"))
        column.addView(PanelUi.trackRow(context, current, accent) { controller.togglePlay() })
        val totalLeftMs = upcoming.sumOf { it.durationMs.coerceAtLeast(0L) }
        val nextTitle = if (upcoming.isEmpty()) "NEXT UP · EMPTY"
            else "NEXT UP · ${upcoming.size} ${if (upcoming.size == 1) "SONG" else "SONGS"} · ${formatLeft(totalLeftMs)} LEFT"
        if (upcoming.isEmpty()) {
            column.addView(sectionLabel(nextTitle))
            val hint = Ui.label(context, "Start a DJ mix or play a playlist to add more songs.", 13f, Color.WHITE, 0.62f).apply {
                setPadding(pad, pad, pad, pad)
                maxLines = 2
            }
            column.addView(hint)
        } else {
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val nextLabel = Ui.label(context, nextTitle, 11f, Color.WHITE, 0.6f).apply {
                letterSpacing = 0.08f
                maxLines = 2
                ellipsize = null
                val p = (8f * dm).toInt()
                setPadding(p, (10f * dm).toInt(), p, (4f * dm).toInt())
            }
            headerRow.addView(nextLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val clearBtn = GlassButton(context).apply {
                configure("close", null, 34f, false, accent, 14f)
                contentDescription = "Clear up next without stopping the current song"
                action = {
                    SpyLogger.event("UI", "queue_clear screen=${SpyLogger.currentScreen ?: "player"}")
                    controller.clearUpcoming()
                }
            }
            val lpClear = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpClear.rightMargin = (4f * dm).toInt()
            headerRow.addView(clearBtn, lpClear)
            column.addView(headerRow)
            column.addView(Ui.label(
                context,
                "Press and hold a song, then drag it to reorder. Swipe a song left or right to remove it. Undo stays for a few seconds after a change.",
                12f, Color.WHITE, 0.6f
            ).apply {
                setPadding(pad, (2f * dm).toInt(), pad, (4f * dm).toInt())
                maxLines = 4
                ellipsize = null
                setLineSpacing(1f * dm, 1f)
            })
            val list = ArrayList(upcoming)
            for ((i, t) in list.withIndex()) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val trackView = PanelUi.trackRow(context, t, accent) { controller.playTracks(list, i) }
                attachQueueRowGestures(trackView, i, list)
                row.addView(trackView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val canUp = i > 0 && queueRowsCanSwap(t, list[i - 1])
                val up = GlassButton(context).apply {
                    configure("chevron_down", null, 34f, false, accent, 14f)
                    rotation = 180f
                    contentDescription = if (canUp) "Move ${t.title} up in the queue" else "${t.title} cannot move up in this queue"
                    isEnabled = canUp
                    alpha = if (canUp) 1f else 0.35f
                    action = {
                        if (canUp) {
                            SpyLogger.event("UI", "queue_move index=$i to=${i - 1} screen=${SpyLogger.currentScreen ?: "player"}")
                            controller.moveQueueItem(i, i - 1)
                        }
                    }
                }
                val lpUp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lpUp.leftMargin = (2f * dm).toInt()
                row.addView(up, lpUp)
                val canDown = i < list.size - 1 && queueRowsCanSwap(t, list[i + 1])
                val down = GlassButton(context).apply {
                    configure("chevron_down", null, 34f, false, accent, 14f)
                    contentDescription = if (canDown) "Move ${t.title} down in the queue" else "${t.title} cannot move down in this queue"
                    isEnabled = canDown
                    alpha = if (canDown) 1f else 0.35f
                    action = {
                        if (canDown) {
                            SpyLogger.event("UI", "queue_move index=$i to=${i + 1} screen=${SpyLogger.currentScreen ?: "player"}")
                            controller.moveQueueItem(i, i + 1)
                        }
                    }
                }
                val lpDown = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lpDown.leftMargin = (2f * dm).toInt()
                row.addView(down, lpDown)
                column.addView(row)
            }
        }
    }

    /**
     * Queue row touch: hold and drag vertically to reorder, swipe left or right to
     * remove, and a plain tap still plays that song. The arrow buttons stay too.
     */
    private fun attachQueueRowGestures(view: View, index: Int, list: List<Track>) {
        val dm = resources.displayMetrics.density
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var mode = 0 // 0 = tap, 1 = horizontal swipe, 2 = vertical drag
        var target = index
        var rowStep = 1f
        var pressRunnable: Runnable? = null
        view.setOnClickListener(null)
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    mode = 0
                    target = index
                    v.animate().cancel()
                    v.translationX = 0f
                    v.translationY = 0f
                    v.alpha = 1f
                    rowStep = (v.height.coerceAtLeast(1) + (12f * dm).toInt()).toFloat()
                    val startDrag = Runnable {
                        if (mode == 0) {
                            mode = 2
                            v.alpha = 0.86f
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    pressRunnable = startDrag
                    v.postDelayed(startDrag, 260L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (mode == 0) {
                        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                            mode = 1
                            pressRunnable?.let { v.removeCallbacks(it) }
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                            // Vertical move before the hold: let the page scroll normally.
                            pressRunnable?.let { v.removeCallbacks(it) }
                        }
                    }
                    if (mode == 1) {
                        v.translationX = dx
                        v.alpha = (1f - Math.abs(dx) / (v.width.coerceAtLeast(1) * 0.75f)).coerceIn(0.25f, 1f)
                    } else if (mode == 2) {
                        v.translationY = dy
                        val steps = Math.round(dy / rowStep)
                        target = (index + steps).coerceIn(0, list.size - 1)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pressRunnable?.let { v.removeCallbacks(it) }
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                        v.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(120).start()
                        mode = 0
                        return@setOnTouchListener true
                    }
                    when (mode) {
                        1 -> {
                            val dx = ev.rawX - downX
                            val row = list.getOrNull(index)
                            val canRemove = row != null && !row.queueFixed
                            if (canRemove && Math.abs(dx) > v.width * 0.30f) {
                                val dir = if (dx > 0) 1 else -1
                                v.animate().translationX(dir * v.width.toFloat()).alpha(0f).setDuration(140).withEndAction {
                                    controller.removeQueueItem(index) { ok ->
                                        // A refused remove never leaves the row invisible.
                                        if (!ok) v.animate().translationX(0f).alpha(1f).setDuration(140).start()
                                    }
                                }.start()
                            } else {
                                v.animate().translationX(0f).alpha(1f).setDuration(140).start()
                            }
                        }
                        2 -> {
                            v.animate().translationY(0f).alpha(1f).setDuration(140).start()
                            if (target != index && canDragTo(list, index, target)) controller.moveQueueItem(index, target)
                        }
                        else -> {
                            if (Math.abs(ev.rawX - downX) < slop && Math.abs(ev.rawY - downY) < slop) controller.playTracks(list, index)
                        }
                    }
                    mode = 0
                    true
                }
                else -> false
            }
        }
    }

    /** Drag may cross only rows of the same source group that are not pinned. */
    private fun canDragTo(list: List<Track>, from: Int, to: Int): Boolean {
        val a = list.getOrNull(from) ?: return false
        val b = list.getOrNull(to) ?: return false
        if (a.queueFixed || b.queueFixed || a.queueGroup != b.queueGroup) return false
        val lo = Math.min(from, to)
        val hi = Math.max(from, to)
        for (k in lo..hi) {
            val row = list[k]
            if (row.queueFixed || row.queueGroup != a.queueGroup) return false
        }
        return true
    }

    /** Total time left in the queue as a short label such as "12 min" or "1 h 05 min". */
    private fun formatLeft(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val totalMin = (totalSec + 30L) / 60L
        if (totalMin <= 0L) return "<1 min"
        val h = totalMin / 60L
        val m = totalMin % 60L
        return if (h > 0L) "$h h ${m.toString().padStart(2, '0')} min" else "$totalMin min"
    }

    /** Rows can swap only inside the same source group (user queue, context or autoplay) and never with a pinned row. */
    private fun queueRowsCanSwap(a: Track, b: Track): Boolean =
        !a.queueFixed && !b.queueFixed && a.queueGroup == b.queueGroup

    private fun sectionLabel(text: String): TextView = Ui.label(context, text, 11f, Color.WHITE, 0.6f).apply {
        letterSpacing = 0.12f
        val p = (8f * dm).toInt()
        setPadding(p, (10f * dm).toInt(), p, (4f * dm).toInt())
    }
}

/** DJ panel: builds a mix from recent, top and liked songs. */
class DjPanel(context: Context, private val controller: PlayerController) : ScrollView(context) {
    private val dm = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((14f * dm).toInt(), (14f * dm).toInt(), (14f * dm).toInt(), (14f * dm).toInt())
    }
    private val status: TextView
    private val build: GlassButton
    private var accent = Ui.GREEN

    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        val intro = Ui.label(context, "DJ builds a mix from your recent, top and liked songs and shuffles it for this session.", 13f, Color.WHITE, 0.72f).apply {
            maxLines = 3
        }
        column.addView(intro)
        build = GlassButton(context).apply {
            configure("dj", "Build DJ mix", 50f, true, accent, 20f)
            contentDescription = "Build DJ mix"
            action = {
                SpyLogger.event("UI", "dj_start_mix screen=${SpyLogger.currentScreen ?: "player"}")
                startMix()
            }
        }
        val lpBtn = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBtn.topMargin = (10f * dm).toInt()
        column.addView(build, lpBtn)
        status = Ui.label(context, "", 13f, Color.WHITE, 0.8f).apply {
            maxLines = 3
            val p = (8f * dm).toInt()
            setPadding(p, p, p, p)
        }
        column.addView(status)
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun startMix() {
        status.text = "DJ is choosing music…"
        controller.startDjMix { error ->
            status.text = error ?: "DJ mix started. Your playback settings return when you play something else."
        }
    }

    fun applyAccent(color: Int) {
        if (accent == color) return
        accent = color
        build.setAccentColor(color)
    }
}
