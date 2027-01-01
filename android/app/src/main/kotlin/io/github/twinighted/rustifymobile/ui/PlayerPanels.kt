package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Lyrics
import io.github.twinighted.rustifymobile.core.PlayerController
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

    fun trackRow(context: Context, track: Track, accent: Int, onClick: () -> Unit): View {
        val dm = context.resources.displayMetrics.density
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "${track.title} by ${track.artist}"
            setOnClickListener { onClick() }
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
        val title = Ui.label(context, track.title, 15f, Color.WHITE)
        val sub = Ui.label(context, track.artist, 12f, Color.WHITE, 0.68f)
        col.addView(title)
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
        setPadding(0, (4f * dm).toInt(), 0, (4f * dm).toInt())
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
            setPadding(p, (6f * dm).toInt(), p, (10f * dm).toInt())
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
        if (needsRebuild || boundLyrics !== lyrics || boundLoading != loading) {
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
            val target = (row.top + linesColumn.top - (linesScroll.height - row.height) / 3).coerceAtLeast(0)
            linesScroll.smoothScrollTo(0, target)
        }
    }

    private fun rebuild(lyrics: Lyrics?, loading: Boolean) {
        linesColumn.removeAllViews()
        rowViews.clear()
        origViews.clear()
        transViews.clear()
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
                gravity = Gravity.START
                val hp = (2f * dm).toInt()
                val vp = (9f * dm).toInt()
                setPadding(hp, vp, hp, vp)
                if (line.timeMs >= 0) {
                    isClickable = true
                    contentDescription = "Seek to ${line.text}"
                    setOnClickListener { controller.seekTo(line.timeMs) }
                }
            }
            val orig = Ui.pulseableText(context).apply {
                text = line.text
                typeface = Ui.font(context)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 21f)
                setTextColor(Ui.withAlpha(Color.WHITE, 0.56f))
                gravity = Gravity.START
                includeFontPadding = false
                maxLines = 6
                ellipsize = null
                setLineSpacing(2f * dm, 1f)
            }
            val trans = Ui.pulseableText(context).apply {
                text = line.translation
                typeface = Ui.font(context)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Ui.withAlpha(Color.WHITE, 0.44f))
                gravity = Gravity.START
                includeFontPadding = false
                maxLines = 6
                ellipsize = null
                setPadding(0, (3f * dm).toInt(), 0, 0)
                visibility = if (translationOn && line.translation.isNotBlank()) View.VISIBLE else View.GONE
            }
            row.addView(orig, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(trans, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            rowViews.add(row)
            origViews.add(orig)
            transViews.add(trans)
            linesColumn.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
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
                action = { controller.reloadLyrics(translationOn, force = translationOn) }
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
            val k = 1f + 0.038f * pulse
            v.pivotX = 0f
            v.pivotY = v.height.coerceAtLeast(1) / 2f
            v.scaleX = k
            v.scaleY = k
            v.alpha = 0.86f + 0.14f * pulse
        }
        pulsedIndex = idx
        super.dispatchDraw(canvas)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.pulseLyrics }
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
                val target = (row.top + linesColumn.top - (linesScroll.height - row.height) / 3).coerceAtLeast(0)
                linesScroll.smoothScrollTo(0, target)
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
            translationOn && !has && lang.isNotEmpty() && !lang.equals("English", true) -> "Original lyrics · No English translation"
            has -> "Tap translate for English"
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

/** Connect sheet content: this build plays on this phone only. */
class ConnectPanel(context: Context, private val controller: PlayerController) : ScrollView(context) {
    private val dm = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18f * dm).toInt()
        setPadding(p, p, p, p)
    }
    private val statusView = Ui.label(context, "", 20f, Color.WHITE)
    private val subView = Ui.label(context, "", 13.5f, Color.WHITE, 0.72f).apply {
        maxLines = 5
        ellipsize = null
        setLineSpacing(2f * dm, 1f)
    }

    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        column.addView(Ui.label(context, "Connect to a device", 11.5f, Color.WHITE, 0.62f).apply { letterSpacing = 0.12f })
        column.addView(statusView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8f * dm).toInt() })
        column.addView(subView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (6f * dm).toInt() })
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind() {
        val s = controller.state
        statusView.text = when {
            s.isPlaying -> "Playing on this phone"
            s.track != null -> "Paused on this phone"
            else -> "Nothing playing"
        }
        subView.text = if (s.track != null) {
            "Audio plays on this phone itself. The system media panel, lock screen and quick settings tile control this playback. Spotify Connect output switching is not part of this build, so nothing is sent to another speaker."
        } else {
            "Audio plays on this phone itself. Spotify Connect output switching is not part of this build, so nothing is sent to another speaker."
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
        downloadBtn.action = { onDownload() }
        column.addView(downloadBtn, rowLp())
        val share = GlassButton(context).apply {
            configure("share", "Copy song link", 46f, false, accent, 18f)
            textSp = 14f
            action = { onShare() }
        }
        column.addView(share, rowLp())
        val dj = GlassButton(context).apply {
            configure("dj", "Build DJ mix", 46f, false, accent, 18f)
            textSp = 14f
            action = { onDj() }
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
                action = { controller.clearUpcoming() }
            }
            val lpClear = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpClear.rightMargin = (4f * dm).toInt()
            headerRow.addView(clearBtn, lpClear)
            column.addView(headerRow)
            val list = ArrayList(upcoming)
            for ((i, t) in list.withIndex()) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val trackView = PanelUi.trackRow(context, t, accent) { controller.playTracks(list, i) }
                row.addView(trackView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val canUp = i > 0 && queueRowsCanSwap(t, list[i - 1])
                val up = GlassButton(context).apply {
                    configure("chevron_down", null, 34f, false, accent, 14f)
                    rotation = 180f
                    contentDescription = if (canUp) "Move ${t.title} up in the queue" else "${t.title} cannot move up in this queue"
                    isEnabled = canUp
                    alpha = if (canUp) 1f else 0.35f
                    action = { if (canUp) controller.moveQueueItem(i, i - 1) }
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
                    action = { if (canDown) controller.moveQueueItem(i, i + 1) }
                }
                val lpDown = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lpDown.leftMargin = (2f * dm).toInt()
                row.addView(down, lpDown)
                column.addView(row)
            }
        }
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
            action = { startMix() }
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
