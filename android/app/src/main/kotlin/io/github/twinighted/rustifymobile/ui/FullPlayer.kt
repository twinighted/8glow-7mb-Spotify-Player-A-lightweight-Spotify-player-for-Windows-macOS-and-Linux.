package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.view.Gravity
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.RustifyApp
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Json
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track

/**
 * BitChord-style full song player in Rustify's glass style:
 * - a clean centred cover with rounded corners and a margin on every side;
 * - one tidy title/artist row;
 * - one even row of round controls (shuffle, repeat, lyrics, queue, sleep timer, more);
 * - a thick rounded progress bar with elapsed/remaining times under it;
 * - a balanced transport row (previous, large play/pause, next) and a full volume slider.
 * Everything fits on screen without scrolling the cover away.
 *
 * Sheets (lyrics, queue, DJ, sleep timer, more) open over the player. Swipe the cover
 * left/right to change song, drag down to close. Every drag follows the finger 1:1
 * and settles with one short ease. Holding Next seeks forward while held.
 */
class FullPlayer(
    context: Context,
    private val app: RustifyApp,
    private val onMinimize: () -> Unit,
    private val onToast: (String) -> Unit
) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val controller get() = app.controller
    private val mainHandler = Handler(Looper.getMainLooper())
    private val host: MainActivity? get() = context as? MainActivity

    // Full-to-mini shared element motion: the big art shrinks/slides into the
    // mini pill thumb (and back) with one animator following the finger on drag.
    private var morphAnimator: ValueAnimator? = null
    private var dragMorph = 0f
    private val miniRect = RectF()

    private val backdrop = PlayerBackdropView(context)
    private val bcBottomBlur = PlayerBackdropView(context).apply { bottomBandOnly = true }
    private val bcArtScrim = View(context)
    private var bcIdleAnimator: ValueAnimator? = null
    private var bcArtMounted = false
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val closeBtn = GlassButton(context)
    private val topRow = LinearLayout(context)
    private val titleRow = LinearLayout(context)
    private val coverHost = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val artScrim = View(context)
    private val artRim = ArtRimView(context)
    private val noteRow = LinearLayout(context)
    private val noteView = Ui.label(context, "", 11.5f, Color.WHITE, 0.66f).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val bcTransportRow = LinearLayout(context)
    private val bcBottomRow = LinearLayout(context)
    private val bcPrev = BcIconButton(context)
    private val bcPlay = BcIconButton(context)
    private val bcNext = BcIconButton(context)
    private val bcClose = BcIconButton(context)
    private val bcMore = BcIconButton(context)
    private val bcLyrics = BcIconButton(context)
    private val bcDevice = BcIconButton(context)
    private val bcQueue = BcIconButton(context)
    private var lastStyleBitchord: Boolean? = null
    private var lastStyleGlass: Boolean? = null
    private var lastStyleVfx: String? = null
    private var lastPlayingFade: Boolean? = null
    private val coverArt = ArtView(context).apply {
        cornerDp = 26f
        insetDp = 8f
        accent = Color.WHITE
        pulseGlow = true
        contentDescription = "Album art"
    }
    private val titleView = Ui.label(context, "", 20f, Color.WHITE).apply {
        setShadowLayer(8f * dm, 0f, 2f * dm, 0x55000000)
    }
    private val artistView = Ui.label(context, "", 13f, Color.WHITE, 0.78f).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val seek = PlayerSeekBar(context)
    private val elapsedView = Ui.label(context, "0:00", 12f, Color.WHITE, 0.8f)
    private val remainingView = Ui.label(context, "-0:00", 12f, Color.WHITE, 0.8f)
    private val shuffleBtn = GlassButton(context)
    private val repeatBtn = GlassButton(context)
    private val lyricsBtn = GlassButton(context)
    private val queueBtn = GlassButton(context)
    private val sleepBtn = GlassButton(context)
    private val moreBtn = GlassButton(context)
    private val prevBtn = GlassButton(context)
    private val playBtn = GlassButton(context)
    private val nextBtn = GlassButton(context)
    private val volumeSlider = GlassSlider(context)
    private val noticeView = Ui.pill(context, "", Color.WHITE, 12f).apply {
        visibility = View.GONE
        gravity = Gravity.CENTER
    }
    private val noticeHide = Runnable { noticeView.visibility = View.GONE }
    private val actionRow = LinearLayout(context)
    private val transportRow = LinearLayout(context)
    private val volumeRow = LinearLayout(context)
    private val timesRow = LinearLayout(context)
    private val normalControls = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val controlPanel = GlassCard(context).apply {
        cornerDp = 22f
        glowStrength = 0.65f
        frosted = true
        clipChildren = false
    }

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
        onMore = { openSheet("more") },
        onTranslateToggle = { toggleTranslation() },
        onInfo = { onToast(it) }
    )
    private val queuePanel = QueuePanel(context, controller)
    private val djPanel = DjPanel(context, controller)
    private val sleepPanel = SleepTimerPanel(context, controller) { updateSleepButton() }
    private val morePanel = MorePanel(
        context,
        onDownload = { toggleDownload() },
        onShare = { copyLink() },
        onDj = { openSheet("dj") }
    )

    private var accent: Int = Color.WHITE
    private var downloaded = false
    private var artRimMorphVisible = false
    private val morphLoc = IntArray(2)
    private var trackKey = ""
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var activePanel = ""
    private var translationOn = AppState.settings.translateLyrics
    private var lastSettingTranslate = AppState.settings.translateLyrics
    private var lastElapsedSec = -1L
    private var lastRemainingSec = -1L

    // Double tap on the cover likes or unlikes the song; it never seeks.
    private var lastCoverTapMs = 0L
    private var lastCoverTapX = 0f
    private var lastCoverTapY = 0f
    private val seekHint = Ui.pill(context, "", Color.WHITE, 13f).apply {
        visibility = View.GONE
        gravity = Gravity.CENTER
    }
    private val hideSeekHint = Runnable { seekHint.visibility = View.GONE }

    // Cheap heart confirmation shown after a double tap on the cover.
    private val likeHint = TextView(context).apply {
        text = "♥"
        setTextColor(Color.WHITE)
        textSize = 34f
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val hideLikeHint = Runnable { likeHint.visibility = View.GONE }

    // Swipe state: 1:1 drag with no jump at touch down.
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var draggingDown = false
    private var horizontalDrag = false
    private var downInArt = false
    private var baseTranslationY = 0f
    private var baseCoverX = 0f
    private var dragDx = 0f
    private var dragDy = 0f

    // Hold Next to seek forward.
    private var nextLongHold = false
    private var nextHoldActive = false
    private var nextHoldTarget = 0L
    private var nextTouchDownX = 0f
    private var nextTouchDownY = 0f
    private val nextHoldStart = Runnable { startNextHold() }
    private val nextSeekTick = object : Runnable {
        override fun run() {
            if (!nextHoldActive || !isOpen || !controller.state.isPlaying) {
                endNextHold()
                return
            }
            val dur = controller.state.track?.durationMs ?: 0L
            if (dur <= 0) {
                endNextHold()
                return
            }
            nextHoldTarget = (nextHoldTarget + 1500L).coerceAtMost(dur)
            seek.setProgress(nextHoldTarget, dur)
            val shown = seek.displayPosition()
            updateTimeText(shown, dur)
            controller.seekTo(nextHoldTarget)
            if (nextHoldTarget >= dur) {
                endNextHold()
                return
            }
            mainHandler.postDelayed(this, 250L)
        }
    }

    var isOpen: Boolean = false
        private set
    var sheetOpen: Boolean = false
        private set

    /** Weather pauses while a player sheet is open (it never draws over sheets). */
    var onSheetChanged: ((Boolean) -> Unit)? = null

    init {
        visibility = View.GONE
        setWillNotDraw(false)
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bcArtScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x22000000.toInt(), 0x33000000.toInt(), 0x88000000.toInt(), 0xD0000000.toInt(), 0xF0000000.toInt())
        )
        bcArtScrim.visibility = View.GONE
        bcBottomBlur.visibility = View.GONE
        addView(bcArtScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(bcBottomBlur, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Top row: a small clean down button to minimise the player.
        topRow.orientation = LinearLayout.HORIZONTAL
        topRow.gravity = Gravity.CENTER_VERTICAL
        closeBtn.configure("chevron_down", null, 38f, false, accent, 17f)
        closeBtn.contentDescription = "Close player"
        closeBtn.action = { minimize() }
        topRow.addView(closeBtn)
        topRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        content.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (36f * dm).toInt().coerceAtLeast((38f * dm).toInt())))

        // Centred cover: the host takes the free height, the cover stays a centred square.
        content.addView(coverHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        coverHost.addView(coverArt, FrameLayout.LayoutParams((200f * dm).toInt(), (200f * dm).toInt(), Gravity.CENTER))
        artScrim.visibility = View.GONE
        coverHost.addView(artScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, (150f * dm).toInt().coerceAtLeast(1), Gravity.BOTTOM))
        artRim.visibility = View.GONE
        coverHost.addView(artRim, FrameLayout.LayoutParams((200f * dm).toInt(), (200f * dm).toInt(), Gravity.CENTER))
        bcClose.configure("chevron_down", 40f, 18f, false)
        bcClose.contentDescription = "Close player"
        bcClose.action = { minimize() }
        bcClose.visibility = View.GONE
        val lpHint = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START)
        lpHint.leftMargin = (14f * dm).toInt()
        coverHost.addView(seekHint, lpHint)
        coverHost.addView(likeHint, FrameLayout.LayoutParams((72f * dm).toInt().coerceAtLeast(1), (72f * dm).toInt().coerceAtLeast(1), Gravity.CENTER))
        coverHost.addView(bcClose, FrameLayout.LayoutParams((48f * dm).toInt(), (48f * dm).toInt(), Gravity.TOP or Gravity.START).apply {
            leftMargin = (10f * dm).toInt()
            topMargin = (8f * dm).toInt()
        })
        coverHost.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val bc = AppState.settings.bitchordPlayer
            if (!bc && coverArt.parent === coverHost) {
                val rawLp = coverArt.layoutParams
                val lp = rawLp as? FrameLayout.LayoutParams
                if (lp != null) {
                    val side = minOf(coverHost.width, coverHost.height) - (4f * dm).toInt()
                    if (side > (48f * dm).toInt() && lp.width != side) {
                        lp.width = side
                        lp.height = side
                        lp.gravity = Gravity.CENTER
                        coverArt.layoutParams = lp
                    }
                }
            }
            syncArtRim()
        }

        // Tiny note row under the art in BitChord style.
        noteRow.orientation = LinearLayout.HORIZONTAL
        noteRow.gravity = Gravity.CENTER_VERTICAL
        noteRow.setPadding((16f * dm).toInt(), (5f * dm).toInt(), (16f * dm).toInt(), (1f * dm).toInt())
        noteRow.addView(noteView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        noteRow.visibility = View.GONE
        content.addView(noteRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Tidy title/artist row.
        titleRow.orientation = LinearLayout.HORIZONTAL
        titleRow.gravity = Gravity.CENTER_VERTICAL
        titleRow.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (4f * dm).toInt()
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleCol.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val lpArtist = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpArtist.topMargin = (1f * dm).toInt()
        titleCol.addView(artistView, lpArtist)
        val lpTitleCol = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        titleRow.addView(titleCol, lpTitleCol)
        bcMore.configure("more", 38f, 18f, false)
        bcMore.contentDescription = "More options"
        bcMore.action = { openSheet("more") }
        bcMore.visibility = View.GONE
        titleRow.addView(bcMore, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = (6f * dm).toInt()
        })
        content.addView(titleRow, titleRow.layoutParams)

        // One even row of round controls: shuffle, repeat, lyrics, queue, sleep moon, more.
        actionRow.orientation = LinearLayout.HORIZONTAL
        actionRow.gravity = Gravity.CENTER
        shuffleBtn.configure("shuffle", null, 44f, false, accent, 19f)
        shuffleBtn.contentDescription = "Shuffle"
        shuffleBtn.action = { controller.toggleShuffle() }
        repeatBtn.configure("repeat", null, 44f, false, accent, 19f)
        repeatBtn.contentDescription = "Repeat"
        repeatBtn.action = { controller.cycleRepeat() }
        lyricsBtn.configure("lyrics", null, 44f, false, accent, 20f)
        lyricsBtn.contentDescription = "Lyrics"
        lyricsBtn.action = { openSheet("lyrics") }
        queueBtn.configure("queue", null, 44f, false, accent, 20f)
        queueBtn.contentDescription = "Queue"
        queueBtn.action = { openSheet("queue") }
        sleepBtn.configure("moon", null, 44f, false, accent, 20f)
        sleepBtn.contentDescription = "Sleep timer"
        sleepBtn.action = { toggleSleepTimer() }
        sleepBtn.onLongAction = { openSheet("sleep") }
        moreBtn.configure("more", null, 44f, false, accent, 19f)
        moreBtn.contentDescription = "More options"
        moreBtn.action = { openSheet("more") }
        for (b in arrayOf(shuffleBtn, repeatBtn, lyricsBtn, queueBtn, sleepBtn, moreBtn)) {
            val cell = FrameLayout(context)
            cell.addView(b, FrameLayout.LayoutParams((44f * dm).toInt(), (44f * dm).toInt(), Gravity.CENTER))
            actionRow.addView(cell, LinearLayout.LayoutParams(0, (46f * dm).toInt(), 1f))
        }
        val lpActions = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lpActions.topMargin = (4f * dm).toInt()
        content.addView(actionRow, lpActions)

        // Clear thick rounded progress bar with times under it.
        seek.accent = accent
        seek.contentDescription = "Playback position"
        seek.onScrub = { preview ->
            val dur = controller.state.track?.durationMs ?: 0L
            if (preview != null) {
                updateTimeText(preview, dur)
            } else {
                onProgress()
            }
        }
        seek.onSeek = { ms -> controller.seekTo(ms) }
        val lpSeek = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (42f * dm).toInt())
        lpSeek.topMargin = (2f * dm).toInt()
        normalControls.addView(seek, lpSeek)
        timesRow.orientation = LinearLayout.HORIZONTAL
        elapsedView.gravity = Gravity.START
        remainingView.gravity = Gravity.END
        val lpElapsed = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpElapsed.setMargins((8f * dm).toInt(), 0, 0, 0)
        timesRow.addView(elapsedView, lpElapsed)
        val lpRemaining = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpRemaining.setMargins(0, 0, (8f * dm).toInt(), 0)
        timesRow.addView(remainingView, lpRemaining)
        val lpTimes = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpTimes.topMargin = (-4f * dm).toInt().coerceAtLeast((-10f * dm).toInt())
        normalControls.addView(timesRow, lpTimes)

        val lpNotice = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNotice.gravity = Gravity.CENTER_HORIZONTAL
        lpNotice.topMargin = (2f * dm).toInt()
        normalControls.addView(noticeView, lpNotice)

        // Balanced transport row: previous, large play/pause, next.
        transportRow.orientation = LinearLayout.HORIZONTAL
        transportRow.gravity = Gravity.CENTER
        prevBtn.configure("prev", null, 54f, false, accent, 24f)
        prevBtn.contentDescription = "Previous song"
        prevBtn.action = { controller.previous() }
        playBtn.configure("play", null, 82f, true, accent, 32f)
        playBtn.contentDescription = "Play or pause"
        playBtn.action = { controller.togglePlay() }
        nextBtn.configure("next", null, 54f, false, accent, 24f)
        nextBtn.contentDescription = "Next song"
        nextBtn.action = { if (!nextLongHold) controller.next() }
        setupNextButton()
        val lpPrev = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpPrev.rightMargin = (26f * dm).toInt()
        transportRow.addView(prevBtn, lpPrev)
        transportRow.addView(playBtn)
        val lpNext = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNext.leftMargin = (26f * dm).toInt()
        transportRow.addView(nextBtn, lpNext)
        val lpTransport = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (82f * dm).toInt())
        lpTransport.gravity = Gravity.CENTER_HORIZONTAL
        lpTransport.topMargin = (6f * dm).toInt()
        normalControls.addView(transportRow, lpTransport)
        val panelPad = (10f * dm).toInt()
        controlPanel.setPadding(panelPad, (6f * dm).toInt(), panelPad, (6f * dm).toInt())
        controlPanel.addView(normalControls, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        val lpPanel = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpPanel.topMargin = (2f * dm).toInt()
        content.addView(controlPanel, lpPanel)

        // BitChord transport: plain white previous, play/pause, next, with an optional glass circle.
        bcTransportRow.orientation = LinearLayout.HORIZONTAL
        bcTransportRow.gravity = Gravity.CENTER
        bcTransportRow.visibility = View.GONE
        bcPrev.configure("prev", 58f, 29f, false)
        bcPrev.contentDescription = "Previous song"
        bcPrev.action = { controller.previous() }
        bcPlay.configure("play", 72f, 38f, false)
        bcPlay.contentDescription = "Play or pause"
        bcPlay.action = { controller.togglePlay() }
        bcNext.configure("next", 58f, 29f, false)
        bcNext.contentDescription = "Next song"
        bcNext.action = { if (!nextLongHold) controller.next() }
        setupBcNextButton()
        val lpBcPrev = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBcPrev.rightMargin = (22f * dm).toInt()
        bcTransportRow.addView(bcPrev, lpBcPrev)
        bcTransportRow.addView(bcPlay)
        val lpBcNext = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBcNext.leftMargin = (22f * dm).toInt()
        bcTransportRow.addView(bcNext, lpBcNext)
        val lpBcTransport = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (72f * dm).toInt())
        lpBcTransport.topMargin = (2f * dm).toInt()
        content.addView(bcTransportRow, lpBcTransport)

        // Volume slider with speaker icons at both ends, fully visible.
        volumeRow.orientation = LinearLayout.HORIZONTAL
        volumeRow.gravity = Gravity.CENTER_VERTICAL
        volumeRow.addView(SpeakerIcon(context, "speaker"))
        volumeSlider.accent = accent
        volumeSlider.contentDescription = "Volume"
        volumeSlider.onCommit = { v -> controller.setVolume(v) }
        val lpVol = LinearLayout.LayoutParams(0, (42f * dm).toInt(), 1f)
        lpVol.setMargins((2f * dm).toInt(), 0, (2f * dm).toInt(), 0)
        volumeRow.addView(volumeSlider, lpVol)
        volumeRow.addView(SpeakerIcon(context, "speaker_high"))
        val lpVolume = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (42f * dm).toInt())
        lpVolume.topMargin = (2f * dm).toInt()
        content.addView(volumeRow, lpVolume)

        // BitChord bottom row: lyrics, device/sleep and queue only (no cast icon).
        bcBottomRow.orientation = LinearLayout.HORIZONTAL
        bcBottomRow.gravity = Gravity.CENTER
        bcBottomRow.visibility = View.GONE
        bcLyrics.configure("lyrics", 46f, 22f, true)
        bcLyrics.contentDescription = "Lyrics"
        bcLyrics.action = { openSheet("lyrics") }
        bcDevice.configure("speaker", 46f, 22f, true)
        bcDevice.contentDescription = "Device and sleep timer"
        bcDevice.action = { toggleSleepTimer() }
        bcDevice.onLongAction = { openSheet("sleep") }
        bcQueue.configure("queue", 46f, 22f, true)
        bcQueue.contentDescription = "Queue"
        bcQueue.action = { openSheet("queue") }
        for (b in arrayOf(bcLyrics, bcDevice, bcQueue)) {
            val cell = FrameLayout(context)
            cell.addView(b, FrameLayout.LayoutParams((46f * dm).toInt(), (46f * dm).toInt(), Gravity.CENTER))
            bcBottomRow.addView(cell, LinearLayout.LayoutParams(0, (46f * dm).toInt(), 1f))
        }
        val lpBcBottom = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lpBcBottom.topMargin = (0f * dm).toInt()
        content.addView(bcBottomRow, lpBcBottom)

        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Rounded panel sheet with drag handle and scrim.
        sheetScrim.setBackgroundColor(0x99000000.toInt())
        sheetScrim.isClickable = true
        sheetScrim.setOnClickListener { closeSheet() }
        addView(sheetScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheetScrim.visibility = View.GONE

        val sheetRoot = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var handleGrabOffset = 0f
        var handleDragging = false
        val handleArea = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Close panel"
            setOnClickListener { closeSheet() }
            setOnTouchListener { _, ev ->
                val maxY = sheetCard.height.coerceAtLeast(1).toFloat()
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        handleGrabOffset = sheetCard.translationY - ev.rawY
                        handleDragging = false
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val target = (ev.rawY + handleGrabOffset).coerceIn(0f, maxY)
                        if (!handleDragging && Math.abs(target - 0f) > touchSlop && target > sheetCard.translationY + touchSlop) {
                            handleDragging = true
                            sheetCard.animate().cancel()
                            sheetScrim.animate().cancel()
                        }
                        if (handleDragging) {
                            // 1:1 with the finger; no snap to zero at the start.
                            sheetCard.translationY = target
                            val h = sheetCard.height.coerceAtLeast(1)
                            sheetScrim.alpha = (1f - target / (h * 0.65f)).coerceIn(0.3f, 1f)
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
                                sheetCard.animate().translationY(0f).setDuration(if (GlassMotion.transitions()) GlassMotion.duration(170L) else 0L)
                                    .setInterpolator(DecelerateInterpolator()).start()
                                sheetScrim.animate().alpha(1f).setDuration(if (GlassMotion.transitions()) GlassMotion.duration(170L) else 0L).start()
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
        sheetHost.addView(sleepPanel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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

    /** Hold Next: after a short hold, seek forward while the finger stays down; a short tap skips. */
    private fun setupNextButton() {
        nextBtn.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    nextTouchDownX = ev.x
                    nextTouchDownY = ev.y
                    mainHandler.removeCallbacks(nextHoldStart)
                    if (controller.state.isPlaying) mainHandler.postDelayed(nextHoldStart, 360L)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!nextHoldActive && Math.abs(ev.x - nextTouchDownX) + Math.abs(ev.y - nextTouchDownY) > touchSlop) {
                        mainHandler.removeCallbacks(nextHoldStart)
                    }
                    false
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(nextHoldStart)
                    if (nextHoldActive) {
                        endNextHold()
                        // Keep the flag until the button's own click handler has run, then clear it.
                        v.post { nextLongHold = false }
                    } else {
                        nextLongHold = false
                    }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(nextHoldStart)
                    endNextHold()
                    v.post { nextLongHold = false }
                    false
                }
                else -> false
            }
        }
    }

    /** Same hold-to-seek gesture as Next, for the BitChord next button. */
    private fun setupBcNextButton() {
        bcNext.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    nextTouchDownX = ev.x
                    nextTouchDownY = ev.y
                    mainHandler.removeCallbacks(nextHoldStart)
                    if (controller.state.isPlaying) mainHandler.postDelayed(nextHoldStart, 360L)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!nextHoldActive && Math.abs(ev.x - nextTouchDownX) + Math.abs(ev.y - nextTouchDownY) > touchSlop) {
                        mainHandler.removeCallbacks(nextHoldStart)
                    }
                    false
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(nextHoldStart)
                    if (nextHoldActive) {
                        endNextHold()
                        v.post { nextLongHold = false }
                    } else {
                        nextLongHold = false
                    }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(nextHoldStart)
                    endNextHold()
                    v.post { nextLongHold = false }
                    false
                }
                else -> false
            }
        }
    }

    private fun startNextHold() {
        if (!isOpen || !controller.state.isPlaying || controller.state.track == null) return
        nextHoldActive = true
        nextLongHold = true
        nextHoldTarget = controller.positionMs()
        mainHandler.removeCallbacks(nextSeekTick)
        nextSeekTick.run()
    }

    private fun endNextHold() {
        nextHoldActive = false
        mainHandler.removeCallbacks(nextSeekTick)
    }

    private fun applyInsets() {
        updateLayoutMetrics()
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInsetPx && bottom == bottomInsetPx) return
        topInsetPx = top
        bottomInsetPx = bottom
        applyInsets()
    }

    private fun updateLayoutMetrics() {
        if (AppState.settings.bitchordPlayer) {
            // Art reaches the top and side edges edge to edge in BitChord style.
            content.setPadding(0, 0, 0, bottomInsetPx + (8f * dm).toInt())
        } else {
            content.setPadding((18f * dm).toInt(), topInsetPx + (2f * dm).toInt(), (18f * dm).toInt(), bottomInsetPx + (6f * dm).toInt())
        }
        (sheetCard.layoutParams as? LayoutParams)?.let {
            it.setMargins((8f * dm).toInt(), topInsetPx + (18f * dm).toInt(), (8f * dm).toInt(), bottomInsetPx + (8f * dm).toInt())
            sheetCard.layoutParams = it
        }
        (bcClose.layoutParams as? FrameLayout.LayoutParams)?.let {
            val top = topInsetPx + (6f * dm).toInt()
            if (it.topMargin != top) {
                it.topMargin = top
                bcClose.layoutParams = it
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateLayoutMetrics()
    }

    companion object {
        private const val DEFAULT_SLEEP_MINUTES = 30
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
        // Art and backdrop are bound only while the player is actually open.
        if (isOpen) {
            backdrop.setTrack(t, accent)
            coverArt.setTrack(t, accent)
            bcBottomBlur.setTrack(t, accent)
        }
        lastElapsedSec = -1L
        lastRemainingSec = -1L
        titleView.text = t?.title ?: "Nothing playing"
        artistView.text = t?.artist ?: "Choose a song to begin."
        val note = t?.album?.trim().orEmpty().ifEmpty { t?.artist?.trim().orEmpty().ifEmpty { "Now playing" } }
        noteView.text = "\u266a  " + note
        applyStyle()
        applyAccent()
        trackKey = t?.id ?: ""
        downloaded = t != null && t.id in app.store.downloadIds
        updateVolume()
        if (sheetOpen) {
            when (activePanel) {
                "lyrics" -> bindLyrics()
                "queue" -> queuePanel.bind(accent)
                "sleep" -> sleepPanel.bind(accent)
                "more" -> morePanel.bind(accent, downloaded)
            }
        }
        updatePlayback()
        onProgress()
    }

    /** Song palette accent; neutral white when nothing is playing. */
    private fun resolveAccent(t: Track?): Int {
        if (t == null) return Color.WHITE
        val s = AppState.settings
        if (s.pulseMode == "custom") {
            runCatching { Color.parseColor(s.customColor) }.getOrNull()?.let { return it }
        }
        return ImageLoader.accentFor(t)
    }

    private fun applyAccent() {
        closeBtn.setAccentColor(accent)
        seek.accent = accent
        shuffleBtn.setAccentColor(accent)
        repeatBtn.setAccentColor(accent)
        lyricsBtn.setAccentColor(accent)
        queueBtn.setAccentColor(accent)
        sleepBtn.setAccentColor(accent)
        moreBtn.setAccentColor(accent)
        prevBtn.setAccentColor(accent)
        playBtn.setAccentColor(accent)
        nextBtn.setAccentColor(accent)
        volumeSlider.accent = accent
        volumeSlider.invalidate()
        coverArt.accent = accent
        coverArt.invalidate()
        sheetCard.applyAccent(accent)
        djPanel.applyAccent(accent)
        noticeView.setTextColor(Ui.withAlpha(accent, 0.95f))
        artRim.accent = accent
        artRim.invalidate()
        for (b in arrayOf(bcPrev, bcPlay, bcNext, bcClose, bcMore, bcLyrics, bcDevice, bcQueue)) {
            b.accent = accent
            b.invalidate()
        }
        seek.thin = AppState.settings.bitchordPlayer
        applyStyle()
    }

    /** Applies the normal or BitChord player layout and the four Glass VFX switches. */
    private fun applyStyle(force: Boolean = false) {
        val s = AppState.settings
        val bc = s.bitchordPlayer
        val circle = s.bitchordGlassCircle
        val vfx = s.glassVfxMode
        val vfxKey = vfx + "|" + s.vfxBassRim + "|" + s.vfxPlayFade
        if (!force && lastStyleBitchord == bc && lastStyleGlass == circle && lastStyleVfx == vfxKey) return
        lastStyleBitchord = bc
        lastStyleGlass = circle
        lastStyleVfx = vfxKey

        topRow.visibility = if (bc) View.GONE else View.VISIBLE
        noteRow.visibility = if (bc) View.VISIBLE else View.GONE
        actionRow.visibility = if (bc) View.GONE else View.VISIBLE
        transportRow.visibility = if (bc) View.GONE else View.VISIBLE
        applyControlPanelStyle(bc, sheetOpen && activePanel == "lyrics")
        bcTransportRow.visibility = if (bc) View.VISIBLE else View.GONE
        bcBottomRow.visibility = if (bc) View.VISIBLE else View.GONE
        bcClose.visibility = if (bc) View.VISIBLE else View.GONE
        bcMore.visibility = if (bc) View.VISIBLE else View.GONE
        artScrim.visibility = View.GONE
        artRim.visibility = if (!bc && s.vfxBassRim && vfx != "off") View.VISIBLE else View.GONE
        bcArtScrim.visibility = if (bc) View.VISIBLE else View.GONE
        val insaneActive = s.glassVfxMode == "insane" && s.insaneBackground && GlassMotion.enabled()
        bcBottomBlur.insaneOverlay = insaneActive
        bcBottomBlur.drawBottomBand = s.bitchordBottomBlur
        bcBottomBlur.visibility = if (bc && (s.bitchordBottomBlur || insaneActive)) View.VISIBLE else View.GONE
        backdrop.setInsaneActive(insaneActive && isOpen && !bc)
        bcBottomBlur.setInsaneActive(insaneActive && isOpen && bc)

        // Title row lives over the art bottom-left in BitChord style, and in the
        // original place above the controls otherwise.
        if (bc) {
            if (titleRow.parent !== coverHost) {
                (titleRow.parent as? android.view.ViewGroup)?.removeView(titleRow)
                coverHost.addView(titleRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                    leftMargin = (16f * dm).toInt()
                    rightMargin = (12f * dm).toInt()
                    bottomMargin = (12f * dm).toInt()
                })
            }
            coverHost.bringChildToFront(bcClose)
            artScrim.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, 0x66000000.toInt(), 0xCC000000.toInt())
            )
        } else {
            if (titleRow.parent !== content) {
                (titleRow.parent as? android.view.ViewGroup)?.removeView(titleRow)
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = (4f * dm).toInt()
                content.addView(titleRow, content.indexOfChild(actionRow).coerceAtLeast(0), lp)
            }
        }
        // BitChord: the art stretches edge to edge across the whole screen, behind the
        // controls and the blurred bottom band. Normal: a centred rounded square.
        if (bc) {
            if (coverArt.parent !== this) {
                (coverArt.parent as? android.view.ViewGroup)?.removeView(coverArt)
                addView(coverArt, indexOfChild(backdrop) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }
            // Keep the z order: backdrop -> full art -> soft scrim -> bottom blur -> content.
            removeView(bcArtScrim); addView(bcArtScrim, indexOfChild(coverArt) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            removeView(bcBottomBlur); addView(bcBottomBlur, indexOfChild(bcArtScrim) + 1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            bcArtMounted = true
        } else if (bcArtMounted || coverArt.parent !== coverHost) {
            if (coverArt.parent !== coverHost) {
                (coverArt.parent as? android.view.ViewGroup)?.removeView(coverArt)
                val side = if (coverHost.width > 0 && coverHost.height > 0) {
                    minOf(coverHost.width, coverHost.height) - (4f * dm).toInt()
                } else (200f * dm).toInt()
                coverHost.addView(coverArt, 0, FrameLayout.LayoutParams(side, side, Gravity.CENTER))
            }
            bcArtMounted = false
        }
        coverArt.insetDp = if (bc) 0f else 8f
        coverArt.cornerDp = if (bc) 0f else 26f
        // In BitChord style the crisp full art sits over the blurred, dimmed copy;
        // a slight transparency lets the song-colour backdrop glow through.
        if (bc) coverArt.alpha = 0.94f else if (morphAnimator == null) coverArt.alpha = 1f
        artRim.cornerDp = if (bc) 0f else 26f
        artRim.insetDp = if (bc) 0f else 8f
        artRim.insane = vfx == "insane"
        artRim.visible = !bc && s.vfxBassRim && vfx != "off"
        bcBottomBlur.invalidate()
        seek.thin = bc
        seek.accent = accent
        titleView.gravity = if (bc) Gravity.START else Gravity.START
        artistView.gravity = if (bc) Gravity.START else Gravity.START
        for (b in arrayOf(bcPrev, bcPlay, bcNext)) b.glassCircle = circle
        // Plain white transport icons; the play button keeps a soft accent glow only when
        // the optional glass circle is on.
        bcPrev.iconColor = Color.WHITE
        bcPlay.iconColor = Color.WHITE
        bcNext.iconColor = Color.WHITE
        bcClose.iconColor = Color.WHITE
        bcMore.iconColor = Color.WHITE
        bcLyrics.iconColor = Color.WHITE
        bcDevice.iconColor = Color.WHITE
        bcQueue.iconColor = Color.WHITE
        for (b in arrayOf(bcPrev, bcPlay, bcNext, bcClose, bcMore, bcLyrics, bcDevice, bcQueue)) b.invalidate()
        if (!s.vfxPlayFade || vfx == "off") {
            playBtn.animate().cancel()
            bcPlay.animate().cancel()
            playBtn.alpha = 1f
            bcPlay.alpha = 1f
        }
        applyTextScale()
        updateLayoutMetrics()
        syncArtRim()
        if (!sheetOpen) restoreControlsAfterSheet()
        syncBcIdleMotion()
        requestLayout()
        invalidate()
    }

    private fun stopBcIdleMotion() {
        bcIdleAnimator?.cancel()
        bcIdleAnimator = null
    }

    /** Gentle BitChord idle motion: the full-bleed art slowly breathes while the player is open. */
    private fun syncBcIdleMotion() {
        val should = AppState.settings.bitchordPlayer && isOpen && isAttachedToWindow && GlassMotion.enabled()
        if (!should) {
            stopBcIdleMotion()
            return
        }
        if (bcIdleAnimator != null) return
        coverArt.pivotX = width / 2f
        coverArt.pivotY = height / 2f
        bcIdleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(9000L)
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { va ->
                if (!AppState.settings.bitchordPlayer || !isOpen) return@addUpdateListener
                val v = va.animatedValue as Float
                coverArt.alpha = 0.94f
                coverArt.scaleX = 1.025f + 0.030f * v
                coverArt.scaleY = coverArt.scaleX
                coverArt.translationY = (-5f + 10f * v) * dm
            }
            start()
        }
    }

    /** Keeps normal progress and transport in the glass panel, while BitChord keeps them plain. */
    private fun applyControlPanelStyle(bc: Boolean, lyricsHidden: Boolean = false) {
        controlPanel.drawGlassBackground = !bc
        (controlPanel.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            val m = if (bc) 0 else (2f * dm).toInt()
            if (lp.topMargin != m) {
                lp.topMargin = m
                controlPanel.layoutParams = lp
            }
        }
        val ph = (10f * dm).toInt()
        controlPanel.setPadding(if (bc) 0 else ph, if (bc) 0 else (6f * dm).toInt(), if (bc) 0 else ph, if (bc) 0 else (6f * dm).toInt())
        controlPanel.visibility = if (lyricsHidden) View.INVISIBLE else View.VISIBLE
        controlPanel.invalidate()
    }

    /** Draws the player backdrop into a glass-card snapshot canvas, including open/close fade. */
    fun drawBackdropForGlass(canvas: Canvas) {
        val a = backdrop.alpha
        if (a <= 0.01f) return
        runCatching {
            val save = canvas.save()
            canvas.translate(backdrop.translationX, backdrop.translationY)
            if (a < 0.999f) {
                val layer = canvas.saveLayerAlpha(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(), (a * 255f).toInt().coerceIn(0, 255))
                backdrop.draw(canvas)
                canvas.restoreToCount(layer)
            } else {
                backdrop.draw(canvas)
            }
            canvas.restoreToCount(save)
        }
    }

    /** Restores transport and volume rows after a sheet closes. */
    private fun restoreControlsAfterSheet() {
        volumeRow.visibility = View.VISIBLE
        val bc = AppState.settings.bitchordPlayer
        transportRow.visibility = if (bc) View.GONE else View.VISIBLE
        applyControlPanelStyle(bc)
        bcTransportRow.visibility = if (bc) View.VISIBLE else View.GONE
        actionRow.visibility = if (bc) View.GONE else View.VISIBLE
        bcBottomRow.visibility = if (bc) View.VISIBLE else View.GONE
        sheetCard.drawGlassBackground = true
        sheetCard.sheetDim = 0f
        sheetCard.invalidate()
    }

    /** Keeps the bass rim aligned to the cover art bounds. */
    private fun syncArtRim() {
        val lp = artRim.layoutParams as? FrameLayout.LayoutParams ?: return
        val al = coverArt.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width != al.width || lp.height != al.height || lp.gravity != al.gravity) {
            artRim.layoutParams = FrameLayout.LayoutParams(al.width, al.height, al.gravity)
        }
    }

    /** Shows a small inline notice; it pushes the layout and never overlaps the controls. */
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
        applyStyle()
        playBtn.iconName = if (s.isPlaying) "pause" else "play"
        playBtn.invalidate()
        bcPlay.iconName = if (s.isPlaying) "pause" else "play"
        bcPlay.contentDescription = if (s.isPlaying) "Pause" else "Play"
        bcPlay.invalidate()
        val setting = AppState.settings
        val changed = lastPlayingFade != null && lastPlayingFade != s.isPlaying
        lastPlayingFade = s.isPlaying
        if (changed && setting.vfxPlayFade && setting.glassVfxMode != "off" && GlassMotion.enabled()) {
            // Soft play/pause fade: the transport icon eases back in instead of snapping.
            val soft = if (setting.glassVfxMode == "insane") 0.62f else 0.76f
            val dur = GlassMotion.duration(if (setting.glassVfxMode == "insane") 320L else 220L)
            for (v in arrayOf(playBtn as View, bcPlay as View)) {
                v.animate().cancel()
                v.alpha = soft
                v.animate().alpha(1f).setDuration(dur).start()
            }
        }
        shuffleBtn.setActiveState(s.shuffle)
        repeatBtn.iconName = if (s.repeatMode == "track") "repeat1" else "repeat"
        repeatBtn.setActiveState(s.repeatMode != "off")
        repeatBtn.invalidate()
        updateVolume()
        backdrop.setPlaying(s.isPlaying)
        bcBottomBlur.setPlaying(s.isPlaying)
        if (isOpen) backdrop.setIdle(!s.isPlaying && AppState.settings.amoledIdle, animate = true)
        if (!s.isPlaying) endNextHold()
        updateSleepButton()
        if (sheetOpen && activePanel == "sleep") sleepPanel.bind(accent)
    }

    private fun updateSleepButton() {
        val remain = controller.sleepTimerRemainingMinutes()
        val on = remain > 0
        sleepBtn.active = on
        sleepBtn.contentDescription = if (on) {
            "Sleep timer: $remain minutes left. Hold to change the length."
        } else {
            "Sleep timer off. Tap to start 30 minutes, hold to choose the length."
        }
        sleepBtn.invalidate()
    }

    private fun toggleSleepTimer() {
        val remain = controller.sleepTimerRemainingMinutes()
        if (remain > 0) {
            controller.setSleepTimer(0)
            onToast("Sleep timer off")
        } else {
            controller.setSleepTimer(DEFAULT_SLEEP_MINUTES)
            onToast("Sleep timer set for $DEFAULT_SLEEP_MINUTES minutes")
        }
        updateSleepButton()
    }

    private fun updateVolume() {
        val v = controller.state.volume
        if (Math.abs(volumeSlider.value - v) > 0.005f) volumeSlider.setValueSilently(v)
    }

    /** Updates the two time labels only when their shown second changes. */
    private fun updateTimeText(shownMs: Long, durMs: Long) {
        val sec = (shownMs / 1000L).coerceAtLeast(0L)
        if (sec != lastElapsedSec) {
            lastElapsedSec = sec
            elapsedView.text = Json.formatTime(shownMs)
        }
        val remSec = if (durMs > 0) ((durMs - shownMs).coerceAtLeast(0L)) / 1000L else -2L
        if (remSec != lastRemainingSec) {
            lastRemainingSec = remSec
            remainingView.text = if (durMs > 0) "-" + Json.formatTime((durMs - shownMs).coerceAtLeast(0L)) else "--:--"
        }
    }

    fun onProgress() {
        val s = controller.state
        val t = s.track ?: run {
            if (lastElapsedSec != 0L) {
                lastElapsedSec = 0L
                elapsedView.text = "0:00"
            }
            if (lastRemainingSec != 0L) {
                lastRemainingSec = 0L
                remainingView.text = "-0:00"
            }
            seek.setProgress(0L, 0L)
            return
        }
        val dur = t.durationMs
        val pos = controller.positionMs()
        seek.setProgress(pos, dur)
        val shown = seek.displayPosition()
        updateTimeText(shown, dur)
        if (sheetOpen && activePanel == "lyrics") lyricsPanel.highlight(shown, true)
    }

    fun onLyricsChanged() {
        if (isOpen && sheetOpen && activePanel == "lyrics") bindLyrics()
    }

    fun onQueueChanged() {
        if (isOpen && sheetOpen && activePanel == "queue") queuePanel.bind(accent)
    }

    private fun bindLyrics() {
        val showLyrics = isOpen && sheetOpen && activePanel == "lyrics"
        lyricsPanel.bind(controller.lyrics, controller.lyricsLoading, accent, translationOn, downloaded, controller.state.track)
        lyricsPanel.highlight(controller.positionMs(), showLyrics)
    }

    private fun toggleTranslation() {
        translationOn = !translationOn
        val lyr = controller.lyrics
        if (translationOn && (lyr == null || !lyr.hasTranslation)) {
            controller.reloadLyrics(true, force = true)
        } else {
            bindLyrics()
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
        sleepPanel.visibility = if (activePanel == "sleep") View.VISIBLE else View.GONE
        morePanel.visibility = if (activePanel == "more") View.VISIBLE else View.GONE
    }

    private fun bindPanel(panel: String) {
        when (panel) {
            "lyrics" -> bindLyrics()
            "queue" -> queuePanel.bind(accent)
            "sleep" -> sleepPanel.bind(accent)
            "more" -> morePanel.bind(accent, downloaded)
        }
    }

    fun openSheet(panel: String) {
        if (!isOpen) return
        if (panel != "lyrics" && panel != "queue" && panel != "dj" && panel != "sleep" && panel != "more") return
        val already = sheetOpen
        sheetOpen = true
        activePanel = panel
        // Lyrics open over a transparent background and hide every transport and
        // volume control, in both the normal player and the BitChord player.
        val lyrics = panel == "lyrics"
        val bc = AppState.settings.bitchordPlayer
        volumeRow.visibility = if (lyrics) View.INVISIBLE else View.VISIBLE
        transportRow.visibility = when { lyrics -> View.INVISIBLE; bc -> View.GONE; else -> View.VISIBLE }
        applyControlPanelStyle(bc, lyrics)
        bcTransportRow.visibility = when { lyrics -> View.INVISIBLE; bc -> View.VISIBLE; else -> View.GONE }
        actionRow.visibility = when { lyrics -> View.INVISIBLE; bc -> View.GONE; else -> View.VISIBLE }
        bcBottomRow.visibility = when { lyrics -> View.INVISIBLE; bc -> View.VISIBLE; else -> View.GONE }
        sheetCard.drawGlassBackground = !lyrics
        // The lyrics sheet keeps a dark translucent wash from the first frame,
        // so text is readable and controls underneath stay hidden without a swipe.
        sheetCard.sheetDim = if (lyrics) 0.78f else 0f
        sheetCard.invalidate()
        val scrimAlpha = if (lyrics) 0.24f else 1f
        applyPanelVisibility()
        onSheetChanged?.invoke(true)
        bindPanel(panel)
        sheetScrim.animate().cancel()
        sheetCard.animate().cancel()
        if (lyrics) {
            // Show the lyrics sheet at its final height at once: no off-screen start
            // and no transparent first frame.
            sheetScrim.visibility = View.VISIBLE
            sheetScrim.alpha = scrimAlpha
            sheetCard.visibility = View.VISIBLE
            sheetCard.translationY = 0f
            sheetCard.post {
                if (sheetOpen && activePanel == "lyrics") {
                    sheetCard.translationY = 0f
                    sheetScrim.alpha = scrimAlpha
                    bindLyrics()
                }
            }
        } else if (!already) {
            val h = sheetCard.height.coerceAtLeast((560f * dm).toInt()).toFloat()
            sheetScrim.alpha = 0f
            sheetScrim.visibility = View.VISIBLE
            sheetCard.translationY = h
            sheetCard.visibility = View.VISIBLE
            val on = GlassMotion.transitions()
            sheetScrim.animate().alpha(scrimAlpha).setDuration(if (on) GlassMotion.duration(200L) else 0L).start()
            sheetCard.animate().translationY(0f).setDuration(if (on) GlassMotion.duration(270L) else 0L).setInterpolator(DecelerateInterpolator()).start()
        } else {
            sheetScrim.visibility = View.VISIBLE
            sheetScrim.alpha = scrimAlpha
            sheetCard.visibility = View.VISIBLE
            sheetCard.translationY = 0f
        }
    }

    fun closeSheet() {
        if (!sheetOpen) return
        sheetOpen = false
        activePanel = ""
        applyPanelVisibility()
        onSheetChanged?.invoke(false)
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
        val on = GlassMotion.transitions()
        val h = sheetCard.height.coerceAtLeast((560f * dm).toInt()).toFloat()
        sheetScrim.animate().alpha(0f).setDuration(if (on) GlassMotion.duration(180L) else 0L).withEndAction {
            if (!sheetOpen) {
                sheetScrim.visibility = View.GONE
                sheetScrim.alpha = 1f
            }
        }.start()
        sheetCard.animate().translationY(h).setDuration(if (on) GlassMotion.duration(210L) else 0L).setInterpolator(AccelerateInterpolator()).withEndAction {
            if (!sheetOpen) {
                sheetCard.visibility = View.GONE
                sheetCard.translationY = 0f
                sheetCard.sheetDim = 0f
                restoreControlsAfterSheet()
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
        val wasOpen = sheetOpen
        sheetOpen = false
        activePanel = ""
        applyPanelVisibility()
        if (wasOpen) onSheetChanged?.invoke(false)
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
        sheetScrim.visibility = View.GONE
        sheetScrim.alpha = 1f
        sheetCard.visibility = View.GONE
        sheetCard.translationY = 0f
        sheetCard.sheetDim = 0f
        restoreControlsAfterSheet()
        lyricsPanel.clearRows()
    }

    // ---- Open / minimize (BitChord art grow/shrink and backdrop fade) ----

    private fun cancelAllMotion() {
        stopBcIdleMotion()
        backdrop.setInsaneActive(false)
        bcBottomBlur.setInsaneActive(false)
        morphAnimator?.cancel()
        morphAnimator = null
        animate().cancel()
        backdrop.animate().cancel()
        coverArt.animate().cancel()
        content.animate().cancel()
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
    }

    /**
     * Target transform for the cover art to land exactly on the mini pill thumb.
     * Returns null when no mini bar is ready (first open, no track).
     */
    private fun miniMorphTarget(assumeRootY: Float, out: FloatArray): Boolean {
        val h = host ?: return false
        if (!h.miniThumbRectInWindow(miniRect)) return false
        if (coverArt.width <= 0 || coverArt.height <= 0 || coverHost.width <= 0) return false
        val loc = IntArray(2)
        coverHost.getLocationInWindow(loc)
        // getLocationInWindow includes this view's current translationY. Subtract it
        // to get the untranslated layout centre, then aim for the root position the
        // motion will settle at (assumeRootY = 0 when closing, current drag offset
        // while the finger holds the player down).
        val baseCx = loc[0] + coverArt.left + coverArt.width / 2f
        val baseCy = loc[1] + coverArt.top + coverArt.height / 2f - translationY
        val targetCx = miniRect.centerX()
        val targetCy = miniRect.centerY()
        // At the end the inset is 0 and the whole view lands on the mini thumb.
        val targetScale = (miniRect.width() / coverArt.width).coerceIn(0.08f, 1f)
        out[0] = targetScale
        out[1] = targetCx - baseCx
        out[2] = targetCy - baseCy - assumeRootY
        // View-space corner that becomes the mini thumb's 12 dp corner after scaling.
        out[3] = 12f / targetScale
        return true
    }

    /**
     * Fade or slide every full-player control except the cover art. Keeping the
     * cover out of the fading group is what lets the art itself shrink and slide
     * into the mini pill without ever turning transparent.
     */
    private fun setControlsState(alphaValue: Float, translationYPx: Float) {
        val a = alphaValue.coerceIn(0f, 1f)
        content.alpha = 1f
        content.translationY = 0f
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child === coverHost) continue
            child.alpha = a
            child.translationY = translationYPx
        }
    }

    private fun controlsAlpha(): Float {
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child !== coverHost) return child.alpha
        }
        return 1f
    }

    private fun controlsTranslationY(): Float {
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child !== coverHost) return child.translationY
        }
        return 0f
    }

    private fun defaultInsetDp(): Float = if (AppState.settings.bitchordPlayer) 0f else 8f
    private fun defaultCornerDp(): Float = if (AppState.settings.bitchordPlayer) 0f else 26f

    /** Hides both static covers, the full-cover rim and text while the shared overlay morph runs. */
    private fun setMorphStaticHidden(hidden: Boolean) {
        coverArt.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (hidden) {
            if (artRim.visibility == View.VISIBLE) {
                artRimMorphVisible = true
                artRim.visibility = View.INVISIBLE
            }
        } else if (artRim.visibility == View.INVISIBLE) {
            artRim.visibility = if (artRimMorphVisible) View.VISIBLE else View.GONE
        }
        titleView.alpha = if (hidden) 0f else 1f
        artistView.alpha = if (hidden) 0f else 1f
    }

    /** Copies the current full-player cover geometry and title/artist layout for the morph overlay. */
    internal fun fillMorphState(state: MorphState) {
        if (width <= 0 || height <= 0 || coverArt.width <= 0 || coverArt.height <= 0) return
        state.bitmap = coverArt.sharedBitmap()
        state.accent = accent
        coverHost.getLocationInWindow(morphLoc)
        state.baseX = morphLoc[0].toFloat() + coverArt.left
        state.baseY = morphLoc[1].toFloat() + coverArt.top
        state.coverW = coverArt.width
        state.coverH = coverArt.height
        state.scale = coverArt.scaleX
        state.tx = coverArt.translationX
        state.ty = coverArt.translationY
        state.insetDp = coverArt.insetDp
        state.cornerDp = coverArt.cornerDp
        if (titleView.width > 0 && artistView.width > 0) {
            titleView.getLocationInWindow(morphLoc)
            state.fullTitleX = morphLoc[0].toFloat()
            state.fullTitleY = morphLoc[1] + titleView.baseline.toFloat()
            state.fullTitleSize = titleView.textSize
            state.fullMaxW = titleView.width.toFloat()
            artistView.getLocationInWindow(morphLoc)
            state.fullArtistY = morphLoc[1] + artistView.baseline.toFloat()
            state.fullArtistSize = artistView.textSize
            state.title = titleView.text.toString()
            state.artist = artistView.text.toString()
            state.hasFull = true
        }
    }

    private fun resetMorphVisuals() {
        coverArt.scaleX = 1f
        coverArt.scaleY = 1f
        coverArt.translationX = 0f
        coverArt.translationY = 0f
        coverArt.alpha = 1f
        coverArt.rotation = 0f
        coverArt.insetDp = defaultInsetDp()
        coverArt.cornerDp = defaultCornerDp()
        backdrop.alpha = 1f
        setControlsState(1f, 0f)
        setMorphStaticHidden(false)
    }

    private fun resetTransforms() {
        stopBcIdleMotion()
        translationY = 0f
        alpha = 1f
        coverArt.scaleX = 1f
        coverArt.scaleY = 1f
        coverArt.alpha = 1f
        coverArt.translationX = 0f
        coverArt.translationY = 0f
        coverArt.rotation = 0f
        coverArt.insetDp = defaultInsetDp()
        coverArt.cornerDp = defaultCornerDp()
        backdrop.alpha = 1f
        backdrop.translationX = 0f
        setControlsState(1f, 0f)
        setMorphStaticHidden(false)
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        visibility = View.VISIBLE
        closeSheetImmediate()
        cancelAllMotion()
        resetTransforms()
        // Hold the first frame invisible until startOpenMotion applies the pill target,
        // so a full-size player never flashes for one frame before the morph.
        backdrop.alpha = 0f
        coverArt.alpha = 0f
        setControlsState(0f, 18f * dm)
        endNextHold()
        applyStyle(force = true)
        applyTextScale()
        nextLongHold = false
        bindTrack()
        controller.loadQueue()
        post {
            if (!isOpen) return@post
            val w = (if (width > 0) width else resources.displayMetrics.widthPixels).coerceAtLeast(1)
            val h = (if (height > 0) height else resources.displayMetrics.heightPixels).coerceAtLeast(1)
            coverArt.pivotX = coverArt.width / 2f
            coverArt.pivotY = coverArt.height / 2f
            if (coverArt.width <= 0) {
                coverArt.pivotX = w / 2f
                coverArt.pivotY = h * 0.36f
            }
            startOpenMotion()
        }
    }

    private fun startOpenMotion() {
        if (!isOpen) return
        val on = GlassMotion.transitions()
        cancelAllMotion()
        translationY = 0f
        alpha = 1f
        if (AppState.settings.bitchordPlayer) {
            // BitChord art is full-bleed edge to edge, so it does not grow out of the mini thumb.
            resetTransforms()
            resetMorphVisuals()
            applyStyle(force = true)
            syncBcIdleMotion()
            host?.onPlayerOpened()
            host?.onArtMorphEnd()
            return
        }
        if (!on) {
            resetTransforms()
            resetMorphVisuals()
            host?.onPlayerOpened()
            host?.onArtMorphEnd()
            return
        }
        // If there is a song and a laid-out mini bar, the full art grows out of
        // the mini pill thumb (shared element motion) instead of popping in.
        val target = FloatArray(4)
        if (controller.state.track != null && miniMorphTarget(0f, target)) {
            resetTransforms()
            // Opening starts with the full pill visible at the thumb (progress 1)
            // and the cover already at the mini thumb size/corners, so the very
            // first drawn frame matches the pill and no full player can flash.
            setMorphStaticHidden(true)
            coverArt.pivotX = coverArt.width / 2f
            coverArt.pivotY = coverArt.height / 2f
            coverArt.scaleX = target[0]
            coverArt.scaleY = target[0]
            coverArt.translationX = target[1]
            coverArt.translationY = target[2]
            coverArt.alpha = 1f
            coverArt.rotation = 0f
            coverArt.insetDp = 0f
            coverArt.cornerDp = target[3]
            backdrop.alpha = 0f
            setControlsState(0f, 18f * dm)
            host?.onArtMorphStart(1f)
            val dur = morphDuration()
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = dur
                interpolator = DecelerateInterpolator(1.4f)
                addUpdateListener { va ->
                    if (!isOpen) return@addUpdateListener
                    val p = va.animatedValue as Float
                    val cp = p.coerceIn(0f, 1f)
                    val eased = 1f - (1f - cp) * (1f - cp)
                    coverArt.pivotX = coverArt.width / 2f
                    coverArt.pivotY = coverArt.height / 2f
                    coverArt.scaleX = target[0] + (1f - target[0]) * eased
                    coverArt.scaleY = coverArt.scaleX
                    coverArt.translationX = target[1] * (1f - eased)
                    coverArt.translationY = target[2] * (1f - eased)
                    coverArt.alpha = 1f
                    coverArt.insetDp = 8f * eased
                    coverArt.cornerDp = 26f + (target[3] - 26f) * (1f - eased)
                    backdrop.alpha = (cp * 1.15f).coerceIn(0f, 1f)
                    val c = ((cp - 0.30f) / 0.70f).coerceIn(0f, 1f)
                    setControlsState(c, (1f - c) * 18f * dm)
                    host?.onArtMorphProgress(1f - eased)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (morphAnimator === animation) morphAnimator = null
                        if (!isOpen) return
                        resetMorphVisuals()
                        translationY = 0f
                        alpha = 1f
                        host?.onPlayerOpened()
                        host?.onArtMorphEnd()
                    }
                })
                start()
            }
            morphAnimator = anim
            return
        }
        coverArt.animate().cancel()
        backdrop.animate().cancel()
        content.animate().cancel()
        coverArt.scaleX = 0.92f
        coverArt.scaleY = 0.92f
        coverArt.alpha = 1f
        coverArt.translationY = 0f
        coverArt.rotation = 0f
        backdrop.alpha = 0f
        setControlsState(0f, 18f * dm)
        val grow = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = morphDuration()
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val p = (va.animatedValue as Float).coerceIn(0f, 1f)
                val over = 1f + 0.04f * Math.sin(p * Math.PI).toFloat()
                coverArt.scaleX = 0.92f + 0.08f * p * over
                coverArt.scaleY = coverArt.scaleX
                coverArt.alpha = 1f
                coverArt.translationY = 0f
                backdrop.alpha = (p * 1.2f).coerceIn(0f, 1f)
                val c = ((p - 0.25f) / 0.75f).coerceIn(0f, 1f)
                setControlsState(c, (1f - c) * 18f * dm)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (morphAnimator === animation) morphAnimator = null
                    if (!isOpen) return
                    resetTransforms()
                    host?.onPlayerOpened()
                    host?.onArtMorphEnd()
                }
            })
            start()
        }
        morphAnimator = grow
    }

    private fun morphDuration(): Long {
        // 300 ms base, kept in the 250..350 ms window the close/open motion asks for.
        return GlassMotion.duration(300L).coerceIn(250L, 350L)
    }

    private fun finishMinimize() {
        if (isOpen) return
        cancelAllMotion()
        resetTransforms()
        visibility = View.GONE
        backdrop.release()
        coverArt.setTrack(null, Color.WHITE)
        host?.onArtMorphEnd()
    }

    fun minimize() {
        if (!isOpen) return
        isOpen = false
        draggingDown = false
        horizontalDrag = false
        tracking = false
        endNextHold()
        nextLongHold = false
        hideNotice()
        closeSheetImmediate()
        // Start the shared art-to-mini morph before chrome appears so the pill can
        // form around the arriving cover without a crossfade pop.
        val target = FloatArray(4)
        // Final target assumes the root translation settles back to 0, so the art
        // lands exactly on the mini thumb even after a finger drag moved the sheet.
        val canMorph = !AppState.settings.bitchordPlayer && GlassMotion.transitions() && controller.state.track != null && miniMorphTarget(0f, target)
        if (canMorph) {
            setMorphStaticHidden(true)
            host?.onArtMorphStart(dragMorph)
        }
        onMinimize()
        cancelAllMotion()
        if (AppState.settings.bitchordPlayer) {
            // Full-bleed art does not shrink into the pill thumb.
            finishMinimize()
            return
        }
        if (!GlassMotion.transitions()) {
            finishMinimize()
            return
        }
        if (!canMorph) {
            // No mini target ready: fade the backdrop and every control except the cover
            // art, and shrink the art slightly. The cover stays fully opaque.
            val dur = morphDuration()
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = dur
                interpolator = DecelerateInterpolator()
                addUpdateListener { va ->
                    val q = (va.animatedValue as Float).coerceIn(0f, 1f)
                    coverArt.scaleX = 1f - 0.12f * q
                    coverArt.scaleY = coverArt.scaleX
                    coverArt.alpha = 1f
                    coverArt.translationX = 0f
                    coverArt.translationY = 0f
                    backdrop.alpha = 1f - q
                    setControlsState(1f - q, 14f * dm * q)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (morphAnimator === animation) morphAnimator = null
                        if (!isOpen) finishMinimize()
                    }
                })
                start()
            }
            morphAnimator = anim
            return
        }
        // Continue from wherever the finger drag left the art (no jump on release).
        val startScale = coverArt.scaleX.coerceAtLeast(0.08f)
        val startTx = coverArt.translationX
        val startTy = coverArt.translationY
        val startRootY = translationY
        val startWash = backdrop.alpha
        val startContent = controlsAlpha()
        val startContentY = controlsTranslationY()
        val startInset = coverArt.insetDp
        val startCorner = coverArt.cornerDp
        val startP = dragMorph.coerceIn(0f, 1f)
        val dur = morphDuration()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { va ->
                val q = (va.animatedValue as Float).coerceIn(0f, 1f)
                val p = startP + (1f - startP) * q
                coverArt.pivotX = coverArt.width / 2f
                coverArt.pivotY = coverArt.height / 2f
                coverArt.scaleX = startScale + (target[0] - startScale) * q
                coverArt.scaleY = coverArt.scaleX
                coverArt.translationX = startTx + (target[1] - startTx) * q
                coverArt.translationY = startTy + (target[2] - startTy) * q
                coverArt.alpha = 1f
                coverArt.rotation = 0f
                // Close lands exactly on the mini thumb: no inset, mini 12 dp corner.
                coverArt.insetDp = startInset * (1f - q)
                coverArt.cornerDp = startCorner + (target[3] - startCorner) * q
                translationY = startRootY * (1f - q)
                backdrop.alpha = startWash * (1f - q)
                setControlsState(
                    startContent * (1f - q).coerceAtMost(1f - q * 1.3f),
                    startContentY + q * 12f * dm
                )
                host?.onArtMorphProgress(p)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (morphAnimator === animation) morphAnimator = null
                    dragMorph = 0f
                    if (!isOpen) finishMinimize()
                }
            })
            start()
        }
        morphAnimator = anim
    }

    fun release() {
        endNextHold()
        nextLongHold = false
        cancelAllMotion()
        hideNotice()
        closeSheetImmediate()
        isOpen = false
        finishMinimize()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) stopMotionForPause()
    }

    /** Stops all player motion when the app pauses or the screen goes off. */
    fun stopMotionForPause() {
        endNextHold()
        nextLongHold = false
        mainHandler.removeCallbacks(nextHoldStart)
        mainHandler.removeCallbacks(hideLikeHint)
        likeHint.visibility = View.GONE
        removeCallbacks(noticeHide)
        cancelAllMotion()
        hideNotice()
        if (isOpen) {
            resetTransforms()
            resetMorphVisuals()
            host?.onPlayerOpened()
        } else if (visibility == View.VISIBLE) {
            // The app went to the background in the middle of the close motion:
            // finish it at once so nothing stays half-morphed when it returns.
            dragMorph = 0f
            finishMinimize()
        }
        host?.onArtMorphEndOnPause()
        sheetCard.animate().cancel()
        sheetScrim.animate().cancel()
        if (sheetOpen) {
            sheetCard.visibility = View.VISIBLE
            sheetCard.translationY = 0f
            if (activePanel == "lyrics") {
                sheetScrim.visibility = View.VISIBLE
                sheetScrim.alpha = 0.24f
                volumeRow.visibility = View.INVISIBLE
                transportRow.visibility = View.INVISIBLE
                applyControlPanelStyle(AppState.settings.bitchordPlayer, lyricsHidden = true)
                bcTransportRow.visibility = View.INVISIBLE
                actionRow.visibility = View.INVISIBLE
                bcBottomRow.visibility = View.INVISIBLE
            } else {
                restoreControlsAfterSheet()
                sheetScrim.visibility = View.VISIBLE
                sheetScrim.alpha = 1f
            }
        } else {
            sheetCard.visibility = View.GONE
            sheetCard.translationY = 0f
            sheetScrim.visibility = View.GONE
            sheetScrim.alpha = 1f
            restoreControlsAfterSheet()
        }
        backdrop.stopAnimations()
        bcBottomBlur.stopAnimations()
    }

    // ---- Swipe gestures: 1:1 drag, clamp, single smooth settle ----

    private fun touchInCoverArt(ev: MotionEvent): Boolean {
        val coverLoc = IntArray(2)
        val rootLoc = IntArray(2)
        coverArt.getLocationInWindow(coverLoc)
        getLocationInWindow(rootLoc)
        val x = ev.rawX
        val y = ev.rawY
        return x >= coverLoc[0] && x <= coverLoc[0] + coverArt.width &&
            y >= coverLoc[1] && y <= coverLoc[1] + coverArt.height
    }

    private fun beginVerticalDrag() {
        draggingDown = true
        tracking = false
        baseTranslationY = translationY
        dragMorph = 0f
        cancelAllMotion()
        // Keep the visual state stable (no jump): only cancel animations, do not move anything.
        alpha = 1f
        coverArt.scaleX = 1f
        coverArt.scaleY = 1f
        coverArt.translationX = 0f
        coverArt.translationY = 0f
        coverArt.alpha = 1f
        setControlsState(1f, 0f)
        backdrop.alpha = 1f
        // Reveal the page and glass pill behind the player while the finger drags, so
        // the backdrop fades to the page and the pill forms around the art in real time.
        if (!AppState.settings.bitchordPlayer && GlassMotion.transitions() && controller.state.track != null &&
            miniMorphTarget(translationY, FloatArray(4))) {
            setMorphStaticHidden(true)
            host?.onArtMorphStart(0f)
            host?.onPlayerDragStart()
        }
    }

    private fun beginHorizontalDrag() {
        horizontalDrag = true
        tracking = false
        baseCoverX = coverArt.translationX
        cancelAllMotion()
        alpha = 1f
        coverArt.scaleX = 1f
        coverArt.scaleY = 1f
        setControlsState(1f, 0f)
        backdrop.alpha = 1f
    }

    /** Double tap on the cover likes or unlikes the song; it never seeks. */
    private fun toggleLikeFromCover() {
        val track = controller.state.track ?: return
        controller.toggleLike(track) { liked ->
            likeHint.text = if (liked) "♥" else "♡"
            likeHint.visibility = View.VISIBLE
            likeHint.alpha = 1f
            likeHint.scaleX = 0.85f
            likeHint.scaleY = 0.85f
            likeHint.animate().cancel()
            likeHint.animate().scaleX(1.08f).scaleY(1.08f).alpha(1f).setDuration(90L).start()
            mainHandler.removeCallbacks(hideLikeHint)
            mainHandler.postDelayed(hideLikeHint, 480L)
        }
    }

    /** Re-applies the Settings text size to the player's labels. */
    fun applyTextScale() {
        val bc = AppState.settings.bitchordPlayer
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (bc) 22f else 20f) * Ui.textScale)
        titleView.maxLines = if (bc) 2 else 1
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (bc) 13.5f else 13f) * Ui.textScale)
        elapsedView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (bc) 11.5f else 12f) * Ui.textScale)
        remainingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (bc) 11.5f else 12f) * Ui.textScale)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen || sheetOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                tracking = true
                draggingDown = false
                horizontalDrag = false
                downInArt = touchInCoverArt(ev)
                if (downInArt) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastCoverTapMs <= 320L &&
                        Math.abs(ev.x - lastCoverTapX) < 90f * dm &&
                        Math.abs(ev.y - lastCoverTapY) < 90f * dm) {
                        lastCoverTapMs = 0L
                        tracking = false
                        toggleLikeFromCover()
                        return true
                    }
                    lastCoverTapMs = now
                    lastCoverTapX = ev.x
                    lastCoverTapY = ev.y
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingDown || horizontalDrag) return true
                if (!tracking) return false
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.20f) {
                    beginVerticalDrag()
                    return true
                }
                if (downInArt && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                    beginHorizontalDrag()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (sheetOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> when {
                draggingDown -> {
                    dragDy = ev.y - downY
                    val h = if (height > 0) height.toFloat() else 800f * dm
                    if (dragDy >= 0f) {
                        translationY = (baseTranslationY + dragDy).coerceIn(0f, h)
                        // Cover art follows the finger: it shrinks and slides toward the
                        // mini pill thumb while the player surface moves down 1:1.
                        val target = FloatArray(4)
                        val closeDist = maxOf(180f * dm, h * 0.34f)
                        val p = (dragDy / closeDist).coerceIn(0f, 1f)
                        dragMorph = p
                        if (miniMorphTarget(translationY, target)) {
                            coverArt.pivotX = coverArt.width / 2f
                            coverArt.pivotY = coverArt.height / 2f
                            coverArt.scaleX = 1f + (target[0] - 1f) * p
                            coverArt.scaleY = coverArt.scaleX
                            coverArt.translationX = target[1] * p
                            coverArt.translationY = target[2] * p
                            coverArt.alpha = 1f
                            coverArt.insetDp = 8f * (1f - p)
                            coverArt.cornerDp = 26f + (target[3] - 26f) * p
                            setControlsState(1f - p * 1.20f, 0f)
                            backdrop.alpha = (1f - p * 0.92f).coerceIn(0.06f, 1f)
                            host?.onPlayerDragProgress(p)
                        } else {
                            backdrop.alpha = (1f - p * 0.92f).coerceIn(0.06f, 1f)
                            setControlsState(1f - p * 1.20f, 0f)
                            host?.onPlayerDragProgress(p)
                            val shownDy = translationY
                            coverArt.alpha = (1f - shownDy / (h * 0.9f)).coerceIn(0.35f, 1f)
                        }
                    } else {
                        // Slight resistance upward; never jump or overshoot.
                        translationY = (baseTranslationY + dragDy * 0.12f).coerceAtLeast(-18f * dm)
                        if (dragMorph > 0f) {
                            dragMorph = 0f
                            coverArt.scaleX = 1f
                            coverArt.scaleY = 1f
                            coverArt.translationX = 0f
                            coverArt.translationY = 0f
                            coverArt.alpha = 1f
                            coverArt.insetDp = 8f
                            coverArt.cornerDp = 26f
                            setControlsState(1f, 0f)
                            backdrop.alpha = 1f
                            // Finger moved back above the start point: hide the pill and
                            // page again so the next downward move starts cleanly.
                            host?.onPlayerDragCancel()
                            setMorphStaticHidden(false)
                        }
                    }
                }
                horizontalDrag -> {
                    dragDx = ev.x - downX
                    val w = if (width > 0) width.toFloat() else 400f * dm
                    val x = dragDx.coerceIn(-w * 0.42f, w * 0.42f)
                    coverArt.translationX = x
                    coverArt.rotation = (x / w) * 6f
                    coverArt.alpha = (1f - Math.abs(x) / w * 0.55f).coerceIn(0.55f, 1f)
                    backdrop.translationX = x * 0.10f
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingDown) {
                    draggingDown = false
                    val up = ev.actionMasked == MotionEvent.ACTION_UP
                    val dy = translationY
                    val h = if (height > 0) height.toFloat() else 800f * dm
                    val closeThreshold = maxOf(96f * dm, h * 0.14f)
                    if (up && dragDy > 0f && dy > closeThreshold) {
                        minimize()
                    } else {
                        settleBackVertical()
                    }
                } else if (horizontalDrag) {
                    horizontalDrag = false
                    val w = if (width > 0) width.toFloat() else 400f * dm
                    val threshold = maxOf(64f * dm, w * 0.16f)
                    val switch = ev.actionMasked == MotionEvent.ACTION_UP && Math.abs(dragDx) >= threshold
                    settleBackHorizontal()
                    if (switch) {
                        if (dragDx < 0f) controller.next() else controller.previous()
                    }
                }
            }
        }
        return true
    }

    private fun settleBackVertical() {
        val on = GlassMotion.transitions()
        cancelAllMotion()
        val fromY = translationY
        val fromScale = coverArt.scaleX
        val fromTx = coverArt.translationX
        val fromTy = coverArt.translationY
        val fromContent = controlsAlpha()
        val fromWash = backdrop.alpha
        val fromInset = coverArt.insetDp
        val fromCorner = coverArt.cornerDp
        val fromP = dragMorph
        dragMorph = 0f
        if (!on || (fromP <= 0.001f && Math.abs(fromY) < 0.5f)) {
            translationY = 0f
            alpha = 1f
            resetMorphVisuals()
            host?.onPlayerDragCancel()
            return
        }
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 190L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { va ->
                val q = (va.animatedValue as Float).coerceIn(0f, 1f)
                val r = 1f - q
                translationY = fromY * r
                coverArt.scaleX = fromScale + (1f - fromScale) * q
                coverArt.scaleY = coverArt.scaleX
                coverArt.translationX = fromTx * r
                coverArt.translationY = fromTy * r
                coverArt.alpha = 1f
                coverArt.insetDp = fromInset + (8f - fromInset) * q
                coverArt.cornerDp = fromCorner + (26f - fromCorner) * q
                setControlsState(fromContent + (1f - fromContent) * q, 0f)
                backdrop.alpha = fromWash + (1f - fromWash) * q
                host?.onArtMorphProgress((fromP * (1f - q)).coerceIn(0f, 1f))
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (morphAnimator === animation) morphAnimator = null
                    resetTransforms()
                    host?.onPlayerDragCancel()
                }
            })
            start()
        }
        morphAnimator = anim
    }

    private fun settleBackHorizontal() {
        val on = GlassMotion.transitions()
        coverArt.animate().cancel()
        backdrop.animate().cancel()
        if (!on) {
            coverArt.translationX = 0f
            coverArt.rotation = 0f
            coverArt.alpha = 1f
            backdrop.translationX = 0f
            return
        }
        coverArt.animate().translationX(0f).rotation(0f).alpha(1f)
            .setDuration(190L).setInterpolator(DecelerateInterpolator()).start()
        backdrop.animate().translationX(0f).setDuration(190L).setInterpolator(DecelerateInterpolator()).start()
    }
}

/** Thick rounded progress bar with a white thumb, accent fill and BPM glow. */
private class PlayerSeekBar(context: Context) : View(context) {
    var accent: Int = Color.WHITE
    /** Thin rail for the BitChord style player. */
    var thin: Boolean = false
    var onSeek: ((Long) -> Unit)? = null
    var onScrub: ((Long?) -> Unit)? = null
    private val dm = resources.displayMetrics.density
    private val rail = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var positionMs = 0L
    private var durationMs = 0L
    private var dragging = false
    private var dragFraction = 0f
    private var fillShader: LinearGradient? = null
    private var cachedAccent = 0
    private var cachedW = 0

    fun setProgress(position: Long, duration: Long) {
        positionMs = position.coerceAtLeast(0L)
        durationMs = duration.coerceAtLeast(0L)
        if (!dragging) invalidate()
    }

    fun displayPosition(): Long =
        if (dragging && durationMs > 0) (durationMs * dragFraction).toLong() else positionMs

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (thin) 26f else 42f
        setMeasuredDimension(resolveSize((240f * dm).toInt(), widthMeasureSpec), resolveSize((h * dm).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 12f * dm
        val cy = height / 2f
        val left = pad
        val right = width - pad
        val h = (if (thin) 4f else 11f) * dm
        val fraction = if (dragging) dragFraction else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        rect.set(left, cy - h / 2f, right, cy + h / 2f)
        rail.color = Ui.withAlpha(Color.WHITE, 0.22f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, rail)
        val x = left + (right - left) * fraction
        if (fraction > 0.002f) {
            if (fillShader == null || cachedAccent != accent || cachedW != width) {
                cachedAccent = accent
                cachedW = width
                fillShader = LinearGradient(left, 0f, right, 0f, intArrayOf(accent, Ui.lighten(accent, 0.45f)), null, Shader.TileMode.CLAMP)
            }
            rect.set(left, cy - h / 2f, x.coerceAtLeast(left + h), cy + h / 2f)
            fill.shader = fillShader
            canvas.drawRoundRect(rect, h / 2f, h / 2f, fill)
            fill.shader = null
        }
        val pulse = if (BpmPulse.isRunning && AppState.settings.bpmPulse) BpmPulse.value else 0f
        val pulseCol = BpmPulse.pulseColor(accent)
        val thumbR = (if (thin) (if (dragging) 7f else 5.5f) else (if (dragging) 10.5f else 8f)) * dm
        val maxR = minOf(cy, x, width - x) - 1f * dm
        val glowR = (thumbR + (3.5f + 1.5f * pulse) * dm).coerceAtMost(maxR).coerceAtLeast(thumbR)
        if (RenderGate.effectsAllowed(this)) {
            thumb.color = Ui.withAlpha(pulseCol, (0.34f + 0.26f * pulse).coerceIn(0.2f, 0.68f))
            canvas.drawCircle(x, cy, glowR, thumb)
        }
        thumb.color = Color.WHITE
        canvas.drawCircle(x, cy, thumbR, thumb)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        val frac = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, frac)
        if (durationMs > 0) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            if (frac < 1f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            if (frac > 0f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, args: android.os.Bundle?): Boolean {
        if (durationMs <= 0) return super.performAccessibilityAction(action, args)
        when (action) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val v = args?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: return false
                onSeek?.invoke((durationMs * v.coerceIn(0f, 1f)).toLong())
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                onSeek?.invoke((positionMs + durationMs / 20).coerceAtMost(durationMs))
                return true
            }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                onSeek?.invoke((positionMs - durationMs / 20).coerceAtLeast(0L))
                return true
            }
        }
        return super.performAccessibilityAction(action, args)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs <= 0) return false
        val pad = 12f * dm
        val left = pad
        val right = width - pad
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                if (AppState.settings.hapticEverywhere) io.github.twinighted.rustifymobile.core.BeatHaptic.tick()
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromX(event.x.coerceIn(left, right), left, right, false)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) updateFromX(event.x.coerceIn(left, right), left, right, false)
            MotionEvent.ACTION_UP -> if (dragging) {
                updateFromX(event.x.coerceIn(left, right), left, right, true)
                dragging = false
                onScrub?.invoke(null)
                invalidate()
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                onScrub?.invoke(null)
                invalidate()
            }
        }
        return true
    }

    private fun updateFromX(x: Float, left: Float, right: Float, commit: Boolean) {
        dragFraction = ((x - left) / (right - left)).coerceIn(0f, 1f)
        val pos = (durationMs * dragFraction).toLong()
        onScrub?.invoke(pos)
        if (commit) onSeek?.invoke(pos)
        invalidate()
    }

    override fun performClick(): Boolean = super.performClick()
}

/** Bass-driven rim and glow around the album cover. Draws one rounded outline; no blur pass. */
private class ArtRimView(context: Context) : View(context) {
    var accent: Int = Color.WHITE
    var cornerDp: Float = 26f
    var insetDp: Float = 8f
    var insane: Boolean = false
    var visible: Boolean = true
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    private val dm = resources.displayMetrics.density
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val s = AppState.settings
        if (!visible || !s.vfxBassRim || s.glassVfxMode == "off") return
        val inset = insetDp * dm
        rect.set(inset, inset, width - inset, height - inset)
        if (rect.width() <= 4f || rect.height() <= 4f) return
        val r = cornerDp * dm
        // Bass-driven thumbnail pulse: the low end pumps the glow and rim smoothly.
        val playing = BpmPulse.isRunning
        val bass = if (playing && s.animations && s.vfxBassRim) BpmPulse.bass else 0f
        val beat = if (playing && s.animations && s.bpmPulse && s.pulseThumbnail) BpmPulse.value else 0f
        val energy = maxOf(bass * 0.9f, beat * 0.45f)
        val strong = s.strongerOutlines
        val pulseCol = BpmPulse.pulseColor(accent)
        val gain = (if (insane) 1.25f else 1f) * (if (strong) 1.2f else 1f)
        // Fine outer glow: one thin stroke just outside the edge, never a fat halo.
        if (RenderGate.effectsAllowed(this)) {
            glow.strokeWidth = ((1.3f + 0.7f * energy) * dm * gain).coerceAtMost(2.6f * dm)
            glow.color = Ui.withAlpha(pulseCol, ((0.16f + 0.24f * energy) * gain).coerceIn(0f, 0.42f))
            val out = (0.7f + 0.4f * energy) * dm
            canvas.drawRoundRect(rect.left - out, rect.top - out, rect.right + out, rect.bottom + out, r + out, r + out, glow)
        }
        // Thin sharp rim that breathes gently with the beat/bass.
        rim.strokeWidth = ((0.78f + 0.22f * energy) * dm * gain).coerceIn(0.7f * dm, 1.5f * dm)
        rim.color = Ui.withAlpha(Ui.lighten(pulseCol, 0.20f), (0.46f + 0.34f * energy).coerceIn(0f, 0.82f))
        canvas.drawRoundRect(rect, r, r, rim)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.vfxBassRim && AppState.settings.glassVfxMode != "off" }
        BpmPulse.registerLevel(this) { AppState.settings.vfxBassRim && AppState.settings.glassVfxMode != "off" }
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }
}

/** Plain transport or glyph icon with an optional glass circle behind it. */
private class BcIconButton(context: Context) : View(context) {
    var iconName: String = "play"
    var iconColor: Int = Color.WHITE
    var accent: Int = Color.WHITE
    var glassCircle: Boolean = false
    var action: (() -> Unit)? = null
    var onLongAction: (() -> Unit)? = null
    private val dm = resources.displayMetrics.density
    private var sizeDp = 58f
    private var glyphDp = 28f
    private var pressed = false
    private var longFired = false
    private val downRaw = FloatArray(2)
    private val longRunnable = Runnable {
        if (longFired) return@Runnable
        longFired = true
        onLongAction?.invoke()
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    fun configure(icon: String, size: Float, glyph: Float, circle: Boolean) {
        iconName = icon
        sizeDp = size
        glyphDp = glyph
        glassCircle = circle
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (sizeDp * dm).toInt()
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        if (glassCircle) {
            val r = minOf(width, height) * 0.43f
            rect.set(cx - r, cy - r, cx + r, cy + r)
            val s = AppState.settings
            val pulse = if (s.animations && s.bpmPulse) BpmPulse.value else 0f
            val insane = s.glassVfxMode == "insane"
            val strong = s.strongerOutlines
            // Fine clean glow, then a thin glass rim; no fat ring.
            val pulseCol = BpmPulse.pulseColor(accent)
            if (RenderGate.effectsAllowed(this)) {
                glow.strokeWidth = ((1.6f + 1.2f * pulse) * dm * (if (strong) 1.25f else 1f)).coerceAtMost(3.2f * dm)
                glow.color = Ui.withAlpha(pulseCol, ((0.14f + 0.22f * pulse) * if (insane) 1.35f else 1f).coerceIn(0f, 0.40f))
                glow.style = Paint.Style.STROKE
                val gr = r + 1.2f * dm
                canvas.drawRoundRect(cx - gr, cy - gr, cx + gr, cy + gr, gr, gr, glow)
            }
            glow.style = Paint.Style.FILL
            fill.color = Ui.withAlpha(Color.WHITE, if (s.transparentGlass) 0.07f else 0.12f)
            canvas.drawRoundRect(rect, r, r, fill)
            rim.strokeWidth = (if (pressed) 1.25f else 0.85f) * dm * (if (strong) 1.2f else 1f)
            rim.color = Ui.withAlpha(Color.WHITE, if (pressed) 0.55f else (0.30f + 0.16f * pulse))
            canvas.drawRoundRect(rect, r, r, rim)
        }
        iconPaint.color = Ui.withAlpha(iconColor, if (pressed) 0.72f else 1f)
        Icons.draw(canvas, iconName, cx, cy, glyphDp * dm * (if (pressed) 0.94f else 1f), iconPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                longFired = false
                downRaw[0] = event.rawX
                downRaw[1] = event.rawY
                if (onLongAction != null) {
                    removeCallbacks(longRunnable)
                    postDelayed(longRunnable, 420L)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (Math.abs(event.rawX - downRaw[0]) + Math.abs(event.rawY - downRaw[1]) > 24f * dm) {
                    removeCallbacks(longRunnable)
                    if (pressed) { pressed = false; invalidate() }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longRunnable)
                val wasPressed = pressed
                pressed = false
                invalidate()
                if (wasPressed && !longFired) {
                    if (AppState.settings.hapticEverywhere) {
                        io.github.twinighted.rustifymobile.core.BeatHaptic.tick()
                    }
                    performClick()
                    action?.invoke()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longRunnable)
                pressed = false
                invalidate()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.bitchordPlayer && AppState.settings.bitchordGlassCircle && AppState.settings.bpmPulse }
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        removeCallbacks(longRunnable)
        super.onDetachedFromWindow()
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
        val s = (28f * dm).toInt()
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }
    override fun onDraw(canvas: Canvas) {
        paint.color = Ui.withAlpha(Color.WHITE, 0.8f)
        Icons.draw(canvas, name, width / 2f, height / 2f, (20f * dm), paint)
    }
}
