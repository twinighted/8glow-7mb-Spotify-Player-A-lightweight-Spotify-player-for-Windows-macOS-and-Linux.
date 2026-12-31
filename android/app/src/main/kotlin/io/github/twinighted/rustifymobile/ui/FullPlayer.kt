package io.github.twinighted.rustifymobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.RustifyApp
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Json
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track

/**
 * Reference-style full song player in the app's glass style: huge edge-to-edge
 * art behind the status bar fading into a misty song-colour wash, title/artist
 * with star and three-dot menu, note row, thin progress bar with times, wide
 * white transport controls, volume slider with speaker icons, and a bottom row
 * of lyrics, connect and queue. Lyrics, queue, DJ, connect and more open in a
 * rounded sheet above the player. Swipe the art left/right to change song and
 * swipe down to close the player.
 */
class FullPlayer(
    context: Context,
    private val app: RustifyApp,
    private val onMinimize: () -> Unit,
    private val onToast: (String) -> Unit
) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val controller get() = app.controller

    private val wash = PlayerWashView(context)
    private val heroArt = PlayerHeroArtView(context)
    private val mainScroll = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        clipToPadding = true
    }
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START
    }

    private val titleView = TextView(context).apply {
        typeface = Ui.font(context)
        textSize = 25f
        setTextColor(Color.WHITE)
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setShadowLayer(8f * dm, 0f, 2f * dm, 0x55000000)
    }
    private val artistView = Ui.label(context, "", 14.5f, Color.WHITE, 0.78f)
    private val likeBtn = GlassButton(context)
    private val moreBtn = GlassButton(context)
    private val seek = SeekBarView(context)
    private val elapsedView = Ui.label(context, "0:00", 12.5f, Color.WHITE, 0.8f)
    private val remainingView = Ui.label(context, "-0:00", 12.5f, Color.WHITE, 0.8f)
    private val shuffleBtn = GlassButton(context)
    private val repeatBtn = GlassButton(context)
    private val djBtn = GlassButton(context)
    private val prevBtn = GlassButton(context)
    private val playBtn = GlassButton(context)
    private val nextBtn = GlassButton(context)
    private val volumeSlider = GlassSlider(context)
    private val noticeView = Ui.pill(context, "", Ui.GREEN, 12f).apply {
        visibility = View.GONE
        gravity = Gravity.CENTER
    }
    private val noticeHide = Runnable { noticeView.visibility = View.GONE }
    private val bottomBar = LinearLayout(context)
    private val lyricsBtn = GlassButton(context)
    private val connectBtn = GlassButton(context)
    private val queueBtn = GlassButton(context)

    private val sheetScrim = FrameLayout(context)
    private val sheetCard = GlassCard(context).apply {
        cornerDp = 30f
        glowStrength = 0.85f
        isClickable = true
        setOnClickListener { }
    }
    private val sheetHandle = View(context)
    private val sheetHost = FrameLayout(context)
    private val lyricsPanel = LyricsPanel(
        context, controller,
        onLike = { toggleLike() },
        onMore = { openSheet("more") },
        onTranslateToggle = { toggleTranslation() },
        onInfo = { onToast(it) }
    )
    private val queuePanel = QueuePanel(context, controller)
    private val djPanel = DjPanel(context, controller)
    private val connectPanel = ConnectPanel(context, controller)
    private val morePanel = MorePanel(
        context,
        onDownload = { toggleDownload() },
        onShare = { copyLink() },
        onDj = { openSheet("dj") }
    )

    private var accent: Int = Ui.GREEN
    private var liked = false
    private var downloaded = false
    private var trackKey = ""
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var heroHeight = 0
    private var activePanel = ""
    private var translationOn = AppState.settings.translateLyrics
    private var lastSettingTranslate = AppState.settings.translateLyrics

    // Swipe state: down closes, left/right on the art changes song.
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var draggingDown = false
    private var downInArt = false
    private var horizontalDrag = false

    var isOpen: Boolean = false
        private set
    var sheetOpen: Boolean = false
        private set

    init {
        visibility = View.GONE
        setWillNotDraw(false)
        addView(wash, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(heroArt, LayoutParams(LayoutParams.MATCH_PARENT, (320f * dm).toInt()))
        addView(mainScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        mainScroll.addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Title and artist on the left, favourite star and three-dot menu on the right.
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleCol.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val lpArtist = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpArtist.topMargin = (2f * dm).toInt()
        titleCol.addView(artistView, lpArtist)
        val lpTitleCol = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpTitleCol.setMargins(0, 0, (6f * dm).toInt(), 0)
        titleRow.addView(titleCol, lpTitleCol)
        likeBtn.configure("star", null, 46f, false, accent, 20f)
        likeBtn.contentDescription = "Favourite"
        likeBtn.action = { toggleLike() }
        titleRow.addView(likeBtn)
        moreBtn.configure("more", null, 46f, false, accent, 20f)
        moreBtn.contentDescription = "More options"
        moreBtn.action = { openSheet("more") }
        val lpMore = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpMore.leftMargin = (4f * dm).toInt()
        titleRow.addView(moreBtn, lpMore)
        column.addView(titleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Small note icon row above the progress bar: shuffle, repeat, DJ.
        val noteRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        shuffleBtn.configure("shuffle", null, 38f, false, accent, 17f)
        shuffleBtn.contentDescription = "Shuffle"
        shuffleBtn.action = { controller.toggleShuffle() }
        noteRow.addView(shuffleBtn)
        repeatBtn.configure("repeat", null, 38f, false, accent, 17f)
        repeatBtn.contentDescription = "Repeat"
        repeatBtn.action = { controller.cycleRepeat() }
        val lpRepeat = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRepeat.leftMargin = (4f * dm).toInt()
        noteRow.addView(repeatBtn, lpRepeat)
        noteRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        djBtn.configure("dj", null, 38f, false, accent, 17f)
        djBtn.contentDescription = "DJ mix"
        djBtn.action = { openSheet("dj") }
        val lpDj = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpDj.leftMargin = (4f * dm).toInt()
        noteRow.addView(djBtn, lpDj)
        val lpNote = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNote.topMargin = (4f * dm).toInt()
        column.addView(noteRow, lpNote)

        // Thin rounded progress bar with elapsed time on the left and remaining on the right.
        seek.accent = accent
        seek.contentDescription = "Playback position"
        seek.onScrub = { preview ->
            val dur = controller.state.track?.durationMs ?: 0L
            if (preview != null) {
                elapsedView.text = Json.formatTime(preview)
                remainingView.text = if (dur > 0) "-" + Json.formatTime((dur - preview).coerceAtLeast(0)) else "--:--"
            } else {
                onProgress()
            }
        }
        seek.onSeek = { ms -> controller.seekTo(ms) }
        val lpSeek = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpSeek.topMargin = (4f * dm).toInt()
        column.addView(seek, lpSeek)
        val timesRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        elapsedView.gravity = Gravity.START
        remainingView.gravity = Gravity.END
        val lpElapsed = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpElapsed.setMargins((4f * dm).toInt(), 0, 0, 0)
        timesRow.addView(elapsedView, lpElapsed)
        val lpRemaining = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpRemaining.setMargins(0, 0, (4f * dm).toInt(), 0)
        timesRow.addView(remainingView, lpRemaining)
        column.addView(timesRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Inline notices (end of queue, like/download feedback) push the layout, never cover it.
        val lpNotice = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNotice.gravity = Gravity.CENTER_HORIZONTAL
        lpNotice.topMargin = (8f * dm).toInt()
        column.addView(noticeView, lpNotice)

        // Big centred white transport controls, spaced wide on the wash.
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        prevBtn.configure("prev", null, 62f, false, accent, 27f)
        prevBtn.contentDescription = "Previous song"
        prevBtn.action = { controller.previous() }
        playBtn.configure("play", null, 92f, true, accent, 36f)
        playBtn.contentDescription = "Play or pause"
        playBtn.action = { controller.togglePlay() }
        nextBtn.configure("next", null, 62f, false, accent, 27f)
        nextBtn.contentDescription = "Next song"
        nextBtn.action = { controller.next() }
        val lpPrev = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpPrev.rightMargin = (30f * dm).toInt()
        controls.addView(prevBtn, lpPrev)
        controls.addView(playBtn)
        val lpNext = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNext.leftMargin = (30f * dm).toInt()
        controls.addView(nextBtn, lpNext)
        val lpControls = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpControls.topMargin = (22f * dm).toInt()
        column.addView(controls, lpControls)

        // Volume slider with speaker icons at both ends.
        val volumeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        volumeRow.addView(SpeakerIcon(context, "speaker"))
        volumeSlider.accent = accent
        volumeSlider.contentDescription = "Volume"
        volumeSlider.onCommit = { v -> controller.setVolume(v) }
        val lpVol = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpVol.setMargins((4f * dm).toInt(), 0, (4f * dm).toInt(), 0)
        volumeRow.addView(volumeSlider, lpVol)
        volumeRow.addView(SpeakerIcon(context, "speaker_high"))
        val lpVolume = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpVolume.topMargin = (20f * dm).toInt()
        column.addView(volumeRow, lpVolume)

        // Bottom row of three icons: lyrics, connect to device, queue.
        bottomBar.orientation = LinearLayout.HORIZONTAL
        bottomBar.gravity = Gravity.CENTER
        lyricsBtn.configure("lyrics", null, 56f, false, accent, 24f)
        lyricsBtn.contentDescription = "Lyrics"
        lyricsBtn.action = { openSheet("lyrics") }
        bottomBar.addView(lyricsBtn)
        connectBtn.configure("connect", null, 56f, false, accent, 24f)
        connectBtn.contentDescription = "Connect to a device"
        connectBtn.action = { openSheet("connect") }
        val lpConnect = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpConnect.setMargins((34f * dm).toInt(), 0, (34f * dm).toInt(), 0)
        bottomBar.addView(connectBtn, lpConnect)
        queueBtn.configure("queue", null, 56f, false, accent, 24f)
        queueBtn.contentDescription = "Queue"
        queueBtn.action = { openSheet("queue") }
        bottomBar.addView(queueBtn)
        addView(bottomBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL })

        // Rounded panel sheet with drag handle and scrim.
        sheetScrim.setBackgroundColor(0x99000000.toInt())
        sheetScrim.isClickable = true
        sheetScrim.setOnClickListener { closeSheet() }
        addView(sheetScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetScrim.visibility = View.GONE

        val sheetRoot = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var handleDownRawY = 0f
        var handleDragging = false
        val handleArea = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Close panel"
            setOnClickListener { closeSheet() }
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        handleDownRawY = ev.rawY
                        handleDragging = false
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = ev.rawY - handleDownRawY
                        if (!handleDragging && dy > touchSlop) {
                            handleDragging = true
                            sheetCard.animate().cancel()
                            sheetScrim.animate().cancel()
                            sheetCard.translationY = 0f
                        }
                        if (handleDragging) {
                            val clamped = dy.coerceAtLeast(0f)
                            sheetCard.translationY = clamped
                            val h = sheetCard.height.coerceAtLeast(1)
                            sheetScrim.alpha = (1f - clamped / (h * 0.65f)).coerceIn(0.3f, 1f)
                            true
                        } else false
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (handleDragging) {
                            handleDragging = false
                            val dy = sheetCard.translationY
                            if (ev.actionMasked == MotionEvent.ACTION_UP && dy > 96f * dm) {
                                closeSheet()
                            } else {
                                sheetCard.animate().translationY(0f).setDuration(170L).setInterpolator(DecelerateInterpolator()).start()
                                sheetScrim.animate().alpha(1f).setDuration(170L).start()
                            }
                            true
                        } else false
                    }
                    else -> false
                }
            }
        }
        sheetHandle.layoutParams = LinearLayout.LayoutParams((42f * dm).toInt(), (4.5f * dm).toInt().coerceAtLeast(2))
        sheetHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 4f * dm
            setColor(Ui.withAlpha(Color.WHITE, 0.42f))
        }
        handleArea.addView(sheetHandle)
        sheetRoot.addView(handleArea, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (32f * dm).toInt()))
        sheetHost.addView(lyricsPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetHost.addView(queuePanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetHost.addView(djPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetHost.addView(connectPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetHost.addView(morePanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetRoot.addView(sheetHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        sheetCard.addView(sheetRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(sheetCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins((8f * dm).toInt(), (180f * dm).toInt(), (8f * dm).toInt(), (8f * dm).toInt())
        })
        sheetCard.visibility = View.GONE
        applyPanelVisibility()
        applyInsets()
    }

    private fun applyInsets() {
        heroArt.topInsetPx = topInsetPx
        heroArt.invalidate()
        updateLayoutMetrics()
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInsetPx && bottom == bottomInsetPx) return
        topInsetPx = top
        bottomInsetPx = bottom
        applyInsets()
    }

    private fun updateLayoutMetrics() {
        if (width <= 0 || height <= 0) return
        val maxH = (height * 0.64f).toInt()
        val minH = minOf((180f * dm).toInt(), height / 2)
        val want = minOf(width, maxH).coerceAtLeast(minH)
        if (want != heroHeight) {
            heroHeight = want
            (heroArt.layoutParams as? LayoutParams)?.let {
                it.height = want
                heroArt.layoutParams = it
            }
        }
        mainScroll.clipToPadding = true
        mainScroll.setPadding(0, (heroHeight - (16f * dm).toInt()).coerceAtLeast(0), 0, 0)
        column.setPadding((22f * dm).toInt(), (6f * dm).toInt(), (22f * dm).toInt(), bottomInsetPx + (104f * dm).toInt())
        (bottomBar.layoutParams as? LayoutParams)?.let {
            it.setMargins((18f * dm).toInt(), 0, (18f * dm).toInt(), bottomInsetPx + (10f * dm).toInt())
            bottomBar.layoutParams = it
        }
        (sheetCard.layoutParams as? LayoutParams)?.let {
            it.setMargins((8f * dm).toInt(), topInsetPx + (38f * dm).toInt(), (8f * dm).toInt(), bottomInsetPx + (8f * dm).toInt())
            sheetCard.layoutParams = it
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateLayoutMetrics()
    }

    // ---- Data binding ----

    fun bindTrack() {
        val t = controller.state.track
        hideNotice()
        accent = resolveAccent(t)
        if (AppState.settings.translateLyrics != lastSettingTranslate) {
            lastSettingTranslate = AppState.settings.translateLyrics
            translationOn = lastSettingTranslate
        }
        // Art loads and the idle animation runs only while the player is actually open.
        if (isOpen) {
            wash.setTrack(t, accent)
            heroArt.setTrack(t, accent)
        }
        titleView.text = t?.title ?: "Nothing playing"
        artistView.text = t?.artist ?: "Choose a song to begin."
        applyAccent()
        trackKey = t?.id ?: ""
        liked = t != null && Repo.liked(t)
        downloaded = t != null && t.id in app.store.downloadIds
        updateLike()
        updateVolume()
        if (t != null) {
            val key = t.id
            Repo.refreshLiked(t) { value ->
                if (key == trackKey) {
                    liked = value
                    updateLike()
                }
            }
        }
        // Hidden panels keep no rows or views up to date; the open sheet is bound lazily.
        if (sheetOpen) {
            when (activePanel) {
                "lyrics" -> bindLyrics()
                "queue" -> queuePanel.bind(accent)
                "connect" -> connectPanel.bind()
                "more" -> morePanel.bind(accent, downloaded)
            }
        }
        updatePlayback()
        onProgress()
    }

    /** Song palette accent; green only shows when nothing is playing. */
    private fun resolveAccent(t: Track?): Int = if (t != null) ImageLoader.accentFor(t) else Ui.GREEN

    private fun applyAccent() {
        likeBtn.setAccentColor(accent)
        moreBtn.setAccentColor(accent)
        seek.accent = accent
        shuffleBtn.setAccentColor(accent)
        repeatBtn.setAccentColor(accent)
        djBtn.setAccentColor(accent)
        prevBtn.setAccentColor(accent)
        playBtn.setAccentColor(accent)
        nextBtn.setAccentColor(accent)
        volumeSlider.accent = accent
        volumeSlider.invalidate()
        lyricsBtn.setAccentColor(accent)
        connectBtn.setAccentColor(accent)
        queueBtn.setAccentColor(accent)
        sheetCard.applyAccent(accent)
        djPanel.applyAccent(accent)
    }

    /** Shows a small inline notice under the times; it pushes the layout and never overlaps. */
    fun showNotice(message: String) {
        if (message.isEmpty() || !isOpen) return
        noticeView.text = message
        noticeView.visibility = View.VISIBLE
        removeCallbacks(noticeHide)
        postDelayed(noticeHide, 2800L)
    }

    private fun hideNotice() {
        removeCallbacks(noticeHide)
        noticeView.visibility = View.GONE
    }

    fun updatePlayback() {
        val s = controller.state
        playBtn.iconName = if (s.isPlaying) "pause" else "play"
        playBtn.invalidate()
        shuffleBtn.setActiveState(s.shuffle)
        repeatBtn.iconName = if (s.repeatMode == "track") "repeat1" else "repeat"
        repeatBtn.setActiveState(s.repeatMode != "off")
        repeatBtn.invalidate()
        updateVolume()
        if (isOpen) wash.setIdle(!s.isPlaying && AppState.settings.amoledIdle, animate = true)
        if (sheetOpen && activePanel == "connect") connectPanel.bind()
    }

    private fun updateVolume() {
        val v = controller.state.volume
        if (Math.abs(volumeSlider.value - v) > 0.005f) volumeSlider.setValueSilently(v)
    }

    fun onProgress() {
        val s = controller.state
        val t = s.track ?: run {
            elapsedView.text = "0:00"
            remainingView.text = "-0:00"
            return
        }
        val dur = t.durationMs
        val pos = controller.positionMs()
        seek.setProgress(pos, dur)
        val shown = seek.displayPosition()
        elapsedView.text = Json.formatTime(shown)
        remainingView.text = if (dur > 0) "-" + Json.formatTime((dur - shown).coerceAtLeast(0)) else "--:--"
        if (sheetOpen && activePanel == "lyrics") lyricsPanel.highlight(shown, true)
    }

    fun onLyricsChanged() {
        // Only build lyric rows while the lyrics sheet is actually open.
        if (isOpen && sheetOpen && activePanel == "lyrics") bindLyrics()
    }

    fun onQueueChanged() {
        if (isOpen && sheetOpen && activePanel == "queue") queuePanel.bind(accent)
    }

    private fun bindLyrics() {
        val showLyrics = isOpen && sheetOpen && activePanel == "lyrics"
        lyricsPanel.bind(controller.lyrics, controller.lyricsLoading, accent, translationOn, liked, downloaded, controller.state.track)
        lyricsPanel.highlight(controller.positionMs(), showLyrics)
    }

    private fun toggleTranslation() {
        translationOn = !translationOn
        val lyr = controller.lyrics
        if (translationOn && (lyr == null || !lyr.hasTranslation)) {
            // Ask the Rust core for the English translation (cached per song, no Premium needed).
            controller.reloadLyrics(true, force = true)
        } else {
            bindLyrics()
        }
    }

    private fun updateLike() {
        likeBtn.setActiveState(liked)
        likeBtn.contentDescription = if (liked) "Remove from Liked Songs" else "Add to Liked Songs"
        lyricsPanel.setLiked(liked)
    }

    private fun toggleLike() {
        val t = controller.state.track ?: return
        Repo.toggleLike(t) { result ->
            result.onSuccess {
                liked = it
                updateLike()
                onToast(if (it) "Added to Liked Songs" else "Removed from Liked Songs")
            }.onFailure {
                onToast(it.message ?: "Couldn't update Liked Songs.")
            }
        }
    }

    private fun toggleDownload() {
        val t = controller.state.track ?: return
        val key = t.id
        val removing = t.id in app.store.downloadIds
        onToast(if (removing) "Removing download…" else "Downloading audio…")
        Repo.toggleDownload(t) { result ->
            result.onSuccess {
                if (key == trackKey) {
                    downloaded = it
                    lyricsPanel.setDownloaded(it)
                    if (sheetOpen && activePanel == "more") morePanel.bind(accent, it)
                }
                onToast(if (it) "Saved for offline listening" else "Download removed")
            }.onFailure {
                onToast(it.message ?: "Couldn't download this song.")
            }
        }
    }

    private fun copyLink() {
        val t = controller.state.track ?: return
        val id = t.id
        if (id.isEmpty()) {
            onToast("This song has no Spotify link")
            return
        }
        val link = "https://open.spotify.com/track/$id"
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Spotify track", link))
            onToast("Link copied")
        }.onFailure { onToast("Couldn't copy the link") }
    }

    // ---- Sheet ----

    private fun applyPanelVisibility() {
        lyricsPanel.visibility = if (activePanel == "lyrics") View.VISIBLE else View.GONE
        queuePanel.visibility = if (activePanel == "queue") View.VISIBLE else View.GONE
        djPanel.visibility = if (activePanel == "dj") View.VISIBLE else View.GONE
        connectPanel.visibility = if (activePanel == "connect") View.VISIBLE else View.GONE
        morePanel.visibility = if (activePanel == "more") View.VISIBLE else View.GONE
    }

    private fun bindPanel(panel: String) {
        when (panel) {
            "lyrics" -> bindLyrics()
            "queue" -> queuePanel.bind(accent)
            "connect" -> connectPanel.bind()
            "more" -> morePanel.bind(accent, downloaded)
        }
    }

    fun openSheet(panel: String) {
        if (!isOpen) return
        if (panel != "lyrics" && panel != "queue" && panel != "dj" && panel != "connect" && panel != "more") return
        val already = sheetOpen
        sheetOpen = true
        activePanel = panel
        applyPanelVisibility()
        bottomBar.visibility = View.INVISIBLE
        bindPanel(panel)
        sheetScrim.animate().cancel()
        sheetCard.animate().cancel()
        if (!already) {
            sheetScrim.alpha = 0f
            sheetScrim.visibility = View.VISIBLE
            sheetCard.translationY = 760f * dm
            sheetCard.visibility = View.VISIBLE
            val on = GlassMotion.transitions()
            sheetScrim.animate().alpha(1f).setDuration(if (on) GlassMotion.duration(200L) else 0L).start()
            sheetCard.animate().translationY(0f).setDuration(if (on) GlassMotion.duration(270L) else 0L).setInterpolator(DecelerateInterpolator()).start()
        } else {
            // Switching panels during the opening animation must not freeze the sheet half-open.
            sheetScrim.visibility = View.VISIBLE
            sheetScrim.alpha = 1f
            sheetCard.visibility = View.VISIBLE
            sheetCard.translationY = 0f
        }
    }

    fun closeSheet() {
        if (!sheetOpen) return
        sheetOpen = false
        activePanel = ""
        applyPanelVisibility()
        bottomBar.visibility = View.VISIBLE
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
        val on = GlassMotion.transitions()
        sheetScrim.animate().alpha(0f).setDuration(if (on) GlassMotion.duration(180L) else 0L).withEndAction {
            if (!sheetOpen) {
                sheetScrim.visibility = View.GONE
                sheetScrim.alpha = 1f
            }
        }.start()
        sheetCard.animate().translationY(760f * dm).setDuration(if (on) GlassMotion.duration(210L) else 0L).setInterpolator(AccelerateInterpolator()).withEndAction {
            if (!sheetOpen) {
                sheetCard.visibility = View.GONE
                sheetCard.translationY = 0f
                lyricsPanel.clearRows()
            }
        }.start()
    }

    /** Back closes an open sheet first. Returns true when a sheet was closed. */
    fun closeSheetIfOpen(): Boolean {
        if (!sheetOpen) return false
        closeSheet()
        return true
    }

    private fun closeSheetImmediate() {
        // Always cancel any in-flight open/close animation, even if sheetOpen is already false.
        sheetOpen = false
        activePanel = ""
        applyPanelVisibility()
        bottomBar.visibility = View.VISIBLE
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
        sheetScrim.visibility = View.GONE
        sheetScrim.alpha = 1f
        sheetCard.visibility = View.GONE
        sheetCard.translationY = 0f
        lyricsPanel.clearRows()
    }

    // ---- Open / minimize (art grows in / shrinks back, wash fades to song colour) ----

    private fun cancelMotion() {
        animate().cancel()
        wash.animate().cancel()
        heroArt.animate().cancel()
        mainScroll.animate().cancel()
        bottomBar.animate().cancel()
    }

    private fun resetArtTransform() {
        heroArt.scaleX = 1f
        heroArt.scaleY = 1f
        heroArt.alpha = 1f
        heroArt.translationX = 0f
        heroArt.translationY = 0f
        heroArt.rotation = 0f
        wash.translationX = 0f
        mainScroll.translationX = 0f
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        visibility = View.VISIBLE
        mainScroll.scrollTo(0, 0)
        closeSheetImmediate()
        bindTrack()
        controller.loadQueue()
        cancelMotion()
        translationY = 0f
        alpha = 1f
        mainScroll.translationX = 0f
        wash.translationX = 0f
        if (width <= 0) {
            // First open: the player was GONE and has no size yet. Prepare the hidden state and
            // start the motion after layout so the art grows around its real centre.
            if (GlassMotion.transitions()) {
                heroArt.scaleX = 0.70f
                heroArt.scaleY = 0.70f
                heroArt.alpha = 0f
                heroArt.translationY = 30f * dm
                heroArt.rotation = 0f
                wash.alpha = 0f
                mainScroll.alpha = 0f
                mainScroll.translationY = 34f * dm
                bottomBar.alpha = 0f
            } else {
                wash.alpha = 1f
            }
            post { if (isOpen) startOpenMotion() }
            return
        }
        startOpenMotion()
    }

    private fun startOpenMotion() {
        if (!isOpen) return
        val on = GlassMotion.transitions()
        val hero = heroArt
        hero.pivotX = (if (hero.width > 0) hero.width else width.coerceAtLeast(1)) / 2f
        hero.pivotY = if (hero.height > 0) hero.height * 0.42f
            else (if (heroHeight > 0) heroHeight else (300f * dm).toInt()).toFloat() * 0.42f
        wash.alpha = if (on) 0f else 1f
        val artDur = GlassMotion.duration(460L)
        val fadeDur = GlassMotion.duration(360L)
        if (on) {
            hero.scaleX = 0.70f
            hero.scaleY = 0.70f
            hero.alpha = 0f
            hero.translationY = 30f * dm
            hero.rotation = 0f
            wash.animate().alpha(1f).setDuration(GlassMotion.duration(420L)).setInterpolator(DecelerateInterpolator()).start()
            hero.animate().scaleX(1f).scaleY(1f).alpha(1f).translationY(0f)
                .setDuration(artDur).setInterpolator(OvershootInterpolator(0.9f)).start()
            mainScroll.alpha = 0f
            mainScroll.translationY = 34f * dm
            mainScroll.animate().alpha(1f).translationY(0f).setDuration(fadeDur).setStartDelay(GlassMotion.duration(70L)).setInterpolator(DecelerateInterpolator()).start()
            bottomBar.alpha = 0f
            bottomBar.animate().alpha(1f).setDuration(fadeDur).setStartDelay(GlassMotion.duration(140L)).start()
        } else {
            resetArtTransform()
            wash.alpha = 1f
            mainScroll.alpha = 1f
            mainScroll.translationY = 0f
            bottomBar.alpha = 1f
        }
    }

    private fun finishMinimize() {
        if (isOpen) return
        cancelMotion()
        resetArtTransform()
        translationY = 0f
        alpha = 1f
        mainScroll.alpha = 1f
        mainScroll.translationY = 0f
        bottomBar.alpha = 1f
        wash.alpha = 1f
        visibility = View.GONE
        wash.release()
        heroArt.release()
    }

    fun minimize() {
        if (!isOpen) return
        isOpen = false
        draggingDown = false
        horizontalDrag = false
        tracking = false
        hideNotice()
        closeSheetImmediate()
        // Restore the header/tab chrome underneath while the art shrinks back and the sheet drops away.
        onMinimize()
        cancelMotion()
        if (!GlassMotion.transitions()) {
            finishMinimize()
            return
        }
        val dur = GlassMotion.duration(240L)
        heroArt.animate().scaleX(0.76f).scaleY(0.76f).alpha(0f).translationY(22f * dm)
            .setDuration(GlassMotion.duration(270L)).setInterpolator(AccelerateInterpolator()).start()
        mainScroll.animate().alpha(0f).translationY(16f * dm).setDuration(dur).setInterpolator(AccelerateInterpolator()).start()
        bottomBar.animate().alpha(0f).setDuration(dur).start()
        wash.animate().alpha(0f).setDuration(dur).start()
        val distance = (if (height > 0) height * 0.10f else 90f * dm).coerceAtLeast(40f * dm)
        animate().translationY(distance).alpha(0f).setDuration(dur).setInterpolator(AccelerateInterpolator())
            .withEndAction { if (!isOpen) finishMinimize() }.start()
    }

    fun release() {
        cancelMotion()
        hideNotice()
        closeSheetImmediate()
        isOpen = false
        finishMinimize()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            // No one-shot UI timer or dim animation keeps running while the app is hidden.
            stopMotionForPause()
        }
    }

    /** Stops all player motion when the app pauses or the screen goes off. */
    fun stopMotionForPause() {
        cancelMotion()
        // Sheet open/close animations and the handle spring run on the sheet views.
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
        if (sheetOpen) {
            sheetCard.visibility = View.VISIBLE
            sheetCard.translationY = 0f
            sheetScrim.visibility = View.VISIBLE
            sheetScrim.alpha = 1f
        } else {
            sheetCard.visibility = View.GONE
            sheetCard.translationY = 0f
            sheetScrim.visibility = View.GONE
            sheetScrim.alpha = 1f
        }
        hideNotice()
        wash.stopAnimations()
    }

    // ---- Swipe gestures: down closes, left/right on the art changes song ----

    private fun cancelMotionForDrag() {
        animate().cancel()
        wash.animate().cancel()
        heroArt.animate().cancel()
        mainScroll.animate().cancel()
        bottomBar.animate().cancel()
        alpha = 1f
        translationY = 0f
        wash.alpha = 1f
        mainScroll.alpha = 1f
        mainScroll.translationY = 0f
        bottomBar.alpha = 1f
        heroArt.scaleX = 1f
        heroArt.scaleY = 1f
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen || sheetOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                draggingDown = false
                horizontalDrag = false
                downInArt = ev.y <= (if (heroHeight > 0) heroHeight * 0.96f else 320f * dm)
                tracking = isOpen && !mainScroll.canScrollVertically(-1)
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingDown || horizontalDrag) return true
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (tracking && dy > touchSlop && dy > Math.abs(dx) * 1.25f) {
                    draggingDown = true
                    tracking = false
                    cancelMotionForDrag()
                    return true
                }
                if (downInArt && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.3f) {
                    horizontalDrag = true
                    tracking = false
                    cancelMotionForDrag()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return false
    }

    private fun springArtBack() {
        val on = GlassMotion.transitions()
        mainScroll.translationX = 0f
        wash.translationX = 0f
        if (!on) {
            resetArtTransform()
            return
        }
        heroArt.animate().translationX(0f).rotation(0f).alpha(1f).setDuration(190L).setInterpolator(DecelerateInterpolator()).start()
        wash.animate().alpha(1f).setDuration(190L).start()
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (sheetOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> when {
                draggingDown -> {
                    val dy = (ev.y - downY).coerceAtLeast(0f)
                    translationY = dy
                    alpha = 1f
                    val h = if (height > 0) height.toFloat() else 800f * dm
                    heroArt.alpha = (1f - dy / (h * 0.85f)).coerceIn(0.25f, 1f)
                }
                horizontalDrag -> {
                    val dx = ev.x - downX
                    val w = if (width > 0) width.toFloat() else 400f * dm
                    heroArt.translationX = dx
                    heroArt.rotation = (dx / w) * 8f
                    heroArt.alpha = (1f - Math.abs(dx) / w * 0.9f).coerceIn(0.35f, 1f)
                    wash.alpha = (1f - Math.abs(dx) / w * 0.35f).coerceAtLeast(0.65f)
                    mainScroll.translationX = dx * 0.05f
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingDown) {
                    draggingDown = false
                    val dy = translationY
                    if (ev.actionMasked == MotionEvent.ACTION_UP && (dy > height * 0.13f || dy > 240f * dm)) {
                        minimize()
                    } else {
                        if (GlassMotion.transitions()) {
                            animate().translationY(0f).alpha(1f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
                            heroArt.animate().alpha(1f).setDuration(180L).start()
                        } else {
                            translationY = 0f
                            alpha = 1f
                            heroArt.alpha = 1f
                        }
                    }
                } else if (horizontalDrag) {
                    horizontalDrag = false
                    val dx = ev.x - downX
                    val w = if (width > 0) width.toFloat() else 400f * dm
                    val threshold = maxOf(64f * dm, w * 0.15f)
                    val switch = ev.actionMasked == MotionEvent.ACTION_UP && Math.abs(dx) >= threshold
                    if (switch) {
                        if (dx < 0f) controller.next() else controller.previous()
                    }
                    springArtBack()
                }
            }
        }
        return true
    }
}

/** Small static speaker glyph for the volume row. */
private class SpeakerIcon(context: Context, private val name: String) : View(context) {
    private val dm = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (36f * dm).toInt()
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }
    override fun onDraw(canvas: Canvas) {
        paint.color = Ui.withAlpha(Color.WHITE, 0.8f)
        Icons.draw(canvas, name, width / 2f, height / 2f, (22f * dm), paint)
    }
}
