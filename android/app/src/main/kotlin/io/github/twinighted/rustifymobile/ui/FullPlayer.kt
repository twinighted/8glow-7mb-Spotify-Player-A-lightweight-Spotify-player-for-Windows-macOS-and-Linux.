package io.github.twinighted.rustifymobile.ui
import io.github.twinighted.rustifymobile.core.Ui_Color

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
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
 * The full song player. Big album art over the song-colour glow, glass pill
 * controls, synced lyrics, queue, canvas, DJ and swipe-down to the mini player.
 */
class FullPlayer(
    context: Context,
    private val app: RustifyApp,
    private val onMinimize: () -> Unit,
    private val onToast: (String) -> Unit
) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val controller get() = app.controller

    private val bg = SongBackgroundView(context).apply { dim = 0.28f }
    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private val closeBtn = GlassButton(context)
    private val shareBtn = GlassButton(context)
    private val contextLabel = Ui.label(context, "NOW PLAYING", 11f, Color.WHITE, 0.75f).apply { letterSpacing = 0.14f }
    private val deviceLabel = Ui.label(context, "", 12.5f, Color.WHITE, 0.64f)
    private val badge = Ui.pill(context, "SPOTIFY CONNECT", Ui.GREEN, 11f)
    private val noticeView = Ui.pill(context, "", Ui.GREEN, 12f).apply {
        visibility = View.GONE
        gravity = Gravity.CENTER
    }
    private val noticeHide = Runnable { noticeView.visibility = View.GONE }
    private val art = ArtView(context).apply { cornerDp = 30f }
    private val titleView = TextView(context).apply {
        typeface = Ui.font(context)
        textSize = 25f
        setTextColor(Color.WHITE)
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setShadowLayer(8f * dm, 0f, 2f * dm, 0x55000000)
    }
    private val artistView = Ui.label(context, "", 15f, Color.WHITE, 0.82f)
    private val likeBtn = GlassButton(context)
    private val downloadBtn = GlassButton(context)
    private val seek = SeekBarView(context)
    private val elapsedView = Ui.label(context, "0:00", 13f, Color.WHITE, 0.82f)
    private val remainingView = Ui.label(context, "-0:00", 13f, Color.WHITE, 0.82f)
    private val shuffleBtn = GlassButton(context)
    private val prevBtn = GlassButton(context)
    private val playBtn = GlassButton(context)
    private val nextBtn = GlassButton(context)
    private val repeatBtn = GlassButton(context)
    private val lyricsChip = GlassButton(context)
    private val queueChip = GlassButton(context)
    private val canvasChip = GlassButton(context)
    private val djChip = GlassButton(context)
    private val panelCard = GlassCard(context).apply {
        cornerDp = 26f
        glowStrength = 0.8f
    }
    private val panelHost = FrameLayout(context)
    private val lyricsPanel = LyricsPanel(context, controller)
    private val queuePanel = QueuePanel(context, controller)
    private val canvasPanel = CanvasPanel(context)
    private val djPanel = DjPanel(context, controller)

    private var accent: Int = Ui.GREEN
    private var activePanel = "lyrics"
    private var liked = false
    private var downloaded = false
    private var trackKey = ""
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var artSizePx = 0

    // Swipe-down state.
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var draggingDown = false

    var isOpen: Boolean = false
        private set

    init {
        visibility = View.GONE
        setWillNotDraw(false)
        addView(bg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        scroll.addView(column, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Header row.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        closeBtn.configure("chevron_down", null, 46f, false, accent, 22f)
        closeBtn.contentDescription = "Minimize player"
        closeBtn.action = { minimize() }
        header.addView(closeBtn)
        val headerText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        contextLabel.gravity = Gravity.CENTER
        deviceLabel.gravity = Gravity.CENTER
        headerText.addView(contextLabel)
        headerText.addView(deviceLabel)
        header.addView(headerText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        shareBtn.configure("share", null, 46f, false, accent, 20f)
        shareBtn.contentDescription = "Copy song link"
        shareBtn.action = { copyLink() }
        header.addView(shareBtn)
        val lpHeader = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        column.addView(header, lpHeader)

        // Demo / device badge.
        val badgeRow = LinearLayout(context).apply { gravity = Gravity.CENTER }
        badgeRow.addView(badge)
        val lpBadge = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBadge.topMargin = (2f * dm).toInt()
        column.addView(badgeRow, lpBadge)

        // Album art.
        val lpArt = LinearLayout.LayoutParams(artSizePx.coerceAtLeast((200f * dm).toInt()), artSizePx.coerceAtLeast((200f * dm).toInt()))
        lpArt.topMargin = (8f * dm).toInt()
        column.addView(art, lpArt)

        // Title, artist, like, download.
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleCol.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        titleCol.addView(artistView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val lpTitleCol = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpTitleCol.setMargins((8f * dm).toInt(), 0, (4f * dm).toInt(), 0)
        titleRow.addView(titleCol, lpTitleCol)
        likeBtn.configure("heart", null, 48f, false, accent, 21f)
        likeBtn.contentDescription = "Favourite"
        likeBtn.action = { toggleLike() }
        titleRow.addView(likeBtn)
        downloadBtn.configure("download", null, 48f, false, accent, 21f)
        downloadBtn.contentDescription = "Download for offline listening"
        downloadBtn.action = { toggleDownload() }
        titleRow.addView(downloadBtn)
        val lpTitleRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpTitleRow.topMargin = (2f * dm).toInt()
        column.addView(titleRow, lpTitleRow)

        // Progress bar and times.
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
        lpSeek.topMargin = (8f * dm).toInt()
        column.addView(seek, lpSeek)
        val timesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        elapsedView.gravity = Gravity.START
        remainingView.gravity = Gravity.END
        val lpElapsed = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpElapsed.setMargins((12f * dm).toInt(), 0, 0, 0)
        timesRow.addView(elapsedView, lpElapsed)
        val lpRemaining = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpRemaining.setMargins(0, 0, (12f * dm).toInt(), 0)
        timesRow.addView(remainingView, lpRemaining)
        column.addView(timesRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Short notices (end of queue, like/download feedback) sit in the column so
        // they push the layout instead of covering the lyrics panel.
        val lpNotice = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNotice.gravity = Gravity.CENTER_HORIZONTAL
        lpNotice.topMargin = (6f * dm).toInt()
        column.addView(noticeView, lpNotice)

        // Transport controls: round glass pills with glow and bright rims.
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        shuffleBtn.configure("shuffle", null, 48f, false, accent, 19f)
        shuffleBtn.contentDescription = "Shuffle"
        shuffleBtn.action = { controller.toggleShuffle() }
        prevBtn.configure("prev", null, 62f, false, accent, 25f)
        prevBtn.contentDescription = "Previous song"
        prevBtn.action = { controller.previous() }
        playBtn.configure("play", null, 86f, true, accent, 34f)
        playBtn.contentDescription = "Play or pause"
        playBtn.action = { controller.togglePlay() }
        nextBtn.configure("next", null, 62f, false, accent, 25f)
        nextBtn.contentDescription = "Next song"
        nextBtn.action = { controller.next() }
        repeatBtn.configure("repeat", null, 48f, false, accent, 19f)
        repeatBtn.contentDescription = "Repeat"
        repeatBtn.action = { controller.cycleRepeat() }
        fun addControl(v: View) {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins((2f * dm).toInt(), 0, (2f * dm).toInt(), 0)
            controls.addView(v, lp)
        }
        addControl(shuffleBtn)
        addControl(prevBtn)
        addControl(playBtn)
        addControl(nextBtn)
        addControl(repeatBtn)
        val lpControls = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpControls.topMargin = (2f * dm).toInt()
        column.addView(controls, lpControls)

        // Panel chips.
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun chip(btn: GlassButton, icon: String, label: String, key: String) {
            btn.configure(icon, label, 40f, false, accent, 15f)
            btn.textSp = 12.5f
            btn.contentDescription = "$label panel"
            btn.action = {
                activePanel = key
                applyPanelState()
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins((3f * dm).toInt(), 0, (3f * dm).toInt(), 0)
            chips.addView(btn, lp)
        }
        chip(lyricsChip, "lyrics", "Lyrics", "lyrics")
        chip(queueChip, "queue", "Queue", "queue")
        chip(canvasChip, "canvas", "Canvas", "canvas")
        chip(djChip, "dj", "DJ", "dj")
        val lpChips = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpChips.topMargin = (6f * dm).toInt()
        column.addView(chips, lpChips)

        // Panel card.
        panelCard.addView(panelHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        panelHost.addView(lyricsPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        panelHost.addView(queuePanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        panelHost.addView(canvasPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        panelHost.addView(djPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val lpPanel = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpPanel.topMargin = (4f * dm).toInt()
        lpPanel.height = (320f * dm).toInt()
        column.addView(panelCard, lpPanel)

        applyPanelState()
        applyInsets()
    }

    private fun applyInsets() {
        scroll.clipToPadding = true
        scroll.setPadding(0, topInsetPx, 0, 0)
        column.setPadding((18f * dm).toInt(), (4f * dm).toInt(), (18f * dm).toInt(), bottomInsetPx + (24f * dm).toInt())
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInsetPx && bottom == bottomInsetPx) return
        topInsetPx = top
        bottomInsetPx = bottom
        applyInsets()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            val want = minOf(w - (86f * dm).toInt(), (336f * dm).toInt()).coerceAtLeast((180f * dm).toInt())
            if (want != artSizePx) {
                artSizePx = want
                (art.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.width = want
                    lp.height = want
                    art.layoutParams = lp
                }
            }
        }
    }

    // ---- Data binding ----

    fun bindTrack() {
        val state = controller.state
        val t = state.track
        hideNotice()
        accent = resolveAccent(t)
        bg.applyAccent(accent)
        art.accent = accent
        art.setTrack(t, accent)
        titleView.text = t?.title ?: "Nothing playing"
        artistView.text = t?.artist ?: "Choose a song to begin."
        applyAccent()
        trackKey = t?.id ?: ""
        liked = t != null && Repo.liked(t)
        downloaded = t != null && t.id in app.store.downloadIds
        updateLike()
        updateDownload()
        if (t != null) {
            val key = t.id
            Repo.refreshLiked(t) { value ->
                if (key == trackKey) {
                    liked = value
                    updateLike()
                }
            }
        }
        applyCanvasSetting()
        lyricsPanel.bind(controller.lyrics, controller.lyricsLoading, accent)
        queuePanel.bind(accent)
        canvasPanel.bind(t, accent)
        updatePlayback()
        onProgress()
    }

    /** Canvas chip and panel follow the "Canvas in Now Playing" setting. */
    private fun applyCanvasSetting() {
        val on = AppState.settings.canvas
        canvasChip.visibility = if (on) View.VISIBLE else View.GONE
        if (!on && activePanel == "canvas") {
            activePanel = "lyrics"
            applyPanelState()
        }
    }

    private fun resolveAccent(t: Track?): Int {
        if (AppState.settings.pulseMode == "custom") {
            Ui_Color.parse(AppState.settings.customColor)?.let { return Ui_Color.normalize(it) }
        }
        return if (t != null) ImageLoader.accentFor(t) else Ui.GREEN
    }

    private fun applyAccent() {
        closeBtn.setAccentColor(accent)
        shareBtn.setAccentColor(accent)
        likeBtn.setAccentColor(accent)
        downloadBtn.setAccentColor(accent)
        seek.accent = accent
        shuffleBtn.setAccentColor(accent)
        prevBtn.setAccentColor(accent)
        playBtn.setAccentColor(accent)
        nextBtn.setAccentColor(accent)
        repeatBtn.setAccentColor(accent)
        lyricsChip.setAccentColor(accent)
        queueChip.setAccentColor(accent)
        canvasChip.setAccentColor(accent)
        djChip.setAccentColor(accent)
        panelCard.applyAccent(accent)
        djPanel.applyAccent(accent)
    }

    /** Shows a small inline notice under the times; it never overlaps the lyrics. */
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
        badge.text = when {
            s.demo -> "DEMO PREVIEW · NO AUDIO"
            s.isPlaying -> "PLAYING ON THIS PHONE"
            else -> "ON THIS PHONE"
        }
        deviceLabel.text = when {
            s.demo -> "Local preview queue"
            s.isPlaying -> "Playing on this phone"
            else -> "Paused on this phone"
        }
        bg.setIdle(!s.isPlaying && AppState.settings.amoledIdle, animate = true)
        if (isOpen && activePanel == "canvas") canvasPanel.bind(s.track, accent)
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
        if (isOpen && activePanel == "lyrics") lyricsPanel.highlight(shown, s.isPlaying)
    }

    fun onLyricsChanged() {
        lyricsPanel.bind(controller.lyrics, controller.lyricsLoading, accent)
    }

    fun onQueueChanged() {
        queuePanel.bind(accent)
    }

    private fun updateLike() {
        likeBtn.setActiveState(liked)
        likeBtn.contentDescription = if (liked) "Remove from Liked Songs" else "Add to Liked Songs"
    }

    private fun updateDownload() {
        downloadBtn.iconName = if (downloaded) "downloaded" else "download"
        downloadBtn.setActiveState(downloaded)
        downloadBtn.contentDescription = if (downloaded) "Remove download" else "Download for offline listening"
        downloadBtn.invalidate()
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
                    updateDownload()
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
        if (id.isEmpty() || t.demo) {
            onToast("Demo track has no Spotify link")
            return
        }
        val link = "https://open.spotify.com/track/$id"
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Spotify track", link))
            onToast("Link copied")
        }.onFailure { onToast("Couldn't copy the link") }
    }

    private fun applyPanelState() {
        lyricsPanel.visibility = if (activePanel == "lyrics") View.VISIBLE else View.GONE
        queuePanel.visibility = if (activePanel == "queue") View.VISIBLE else View.GONE
        canvasPanel.visibility = if (activePanel == "canvas") View.VISIBLE else View.GONE
        djPanel.visibility = if (activePanel == "dj") View.VISIBLE else View.GONE
        fun chipState(btn: GlassButton, active: Boolean) {
            btn.filled = active
            btn.active = active
            btn.invalidate()
        }
        chipState(lyricsChip, activePanel == "lyrics")
        chipState(queueChip, activePanel == "queue")
        chipState(canvasChip, activePanel == "canvas")
        chipState(djChip, activePanel == "dj")
        when (activePanel) {
            "lyrics" -> {
                lyricsPanel.bind(controller.lyrics, controller.lyricsLoading, accent)
                lyricsPanel.highlight(controller.positionMs(), controller.state.isPlaying)
            }
            "queue" -> queuePanel.bind(accent)
            "canvas" -> canvasPanel.bind(controller.state.track, accent)
        }
    }

    // ---- Open / minimize ----

    fun open() {
        if (isOpen) return
        isOpen = true
        visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
        bindTrack()
        controller.loadQueue()
        translationY = if (height > 0) height * 0.22f else 240f * dm
        alpha = 0f
        animate().translationY(0f).alpha(1f).setDuration(260L).setInterpolator(DecelerateInterpolator()).start()
    }

    fun minimize() {
        if (!isOpen) return
        isOpen = false
        draggingDown = false
        tracking = false
        hideNotice()
        val distance = if (height > 0) height.toFloat() else 1200f * dm
        animate().translationY(distance).alpha(0f).setDuration(210L).setInterpolator(AccelerateInterpolator()).withEndAction {
            if (!isOpen) {
                visibility = View.GONE
                translationY = 0f
                alpha = 1f
                canvasPanel.release()
            }
        }.start()
        onMinimize()
    }

    fun release() {
        canvasPanel.release()
    }

    // ---- Swipe down to the mini player ----

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                draggingDown = false
                tracking = isOpen && !scroll.canScrollVertically(-1)
            }
            MotionEvent.ACTION_MOVE -> if (tracking && !draggingDown) {
                val dy = ev.y - downY
                val dx = ev.x - downX
                if (dy > touchSlop && dy > Math.abs(dx) * 1.25f) {
                    draggingDown = true
                    tracking = false
                    animate().cancel()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (draggingDown) {
                val dy = (ev.y - downY).coerceAtLeast(0f)
                translationY = dy
                alpha = 1f
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (draggingDown) {
                draggingDown = false
                val dy = translationY
                if (ev.actionMasked == MotionEvent.ACTION_UP && (dy > height * 0.13f || dy > 240f * dm)) {
                    minimize()
                } else {
                    animate().translationY(0f).alpha(1f).setDuration(170L).setInterpolator(DecelerateInterpolator()).start()
                }
            }
        }
        return true
    }
}
