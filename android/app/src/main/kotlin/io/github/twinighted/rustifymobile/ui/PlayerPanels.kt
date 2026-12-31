package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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

/** Synced lyrics with a highlighted current line. Tapping a line seeks. */
class LyricsPanel(context: Context, private val controller: PlayerController) : ScrollView(context) {
    private val dm = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val p = (18f * dm).toInt()
        setPadding(p, p, p, p)
    }
    private val lineViews = ArrayList<TextView>()
    private val lineTimes = ArrayList<Long>()
    private var syncedLyrics: Lyrics? = null
    private var activeIndex = -1
    private var accent = Ui.GREEN
    private var statusView: TextView? = null
    private var retry: GlassButton? = null
    private var boundLyrics: Lyrics? = null
    private var boundLoading: Boolean = false

    init {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun bind(lyrics: Lyrics?, loading: Boolean, accentColor: Int) {
        accent = accentColor
        if (boundLyrics === lyrics && boundLoading == loading && statusView != null) return
        boundLyrics = lyrics
        boundLoading = loading
        syncedLyrics = lyrics
        activeIndex = -1
        column.removeAllViews()
        lineViews.clear()
        lineTimes.clear()
        statusView = null
        retry = null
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
        val items = if (lyrics.synced.isNotEmpty()) lyrics.synced else lyrics.plain.map { io.github.twinighted.rustifymobile.core.LyricLine(-1L, it) }
        for (line in items) {
            val tv = TextView(context).apply {
                text = line.text
                typeface = Ui.font(context)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(Ui.withAlpha(Color.WHITE, 0.58f))
                gravity = Gravity.CENTER
                includeFontPadding = false
                val p = (7f * dm).toInt()
                setPadding(p, p, p, p)
                if (line.timeMs >= 0) {
                    isClickable = true
                    contentDescription = "Seek to ${line.text}"
                    setOnClickListener { controller.seekTo(line.timeMs) }
                }
            }
            lineViews.add(tv)
            lineTimes.add(line.timeMs)
            column.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun addStatus(message: String, retryLabel: String?) {
        val tv = Ui.label(context, message, 15f, Color.WHITE, 0.75f).apply {
            gravity = Gravity.CENTER
            maxLines = 3
            val p = (14f * dm).toInt()
            setPadding(p, p, p, p)
        }
        statusView = tv
        column.addView(tv)
        if (retryLabel != null) {
            val btn = GlassButton(context).apply {
                configure("repeat", retryLabel, 42f, false, accent, 16f)
                textSp = 14f
                action = { controller.reloadLyrics() }
            }
            retry = btn
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (8f * dm).toInt()
            column.addView(btn, lp)
        }
    }

    /** Update the highlighted line. Called from the progress tick only while visible. */
    fun highlight(positionMs: Long, autoScroll: Boolean) {
        val lyrics = syncedLyrics ?: return
        if (lyrics.synced.isEmpty() || lineViews.isEmpty()) return
        val idx = lyrics.lineIndexAt(positionMs)
        if (idx == activeIndex) return
        activeIndex = idx
        for (i in lineViews.indices) {
            val active = i == idx
            lineViews[i].setTextColor(if (active) Color.WHITE else Ui.withAlpha(Color.WHITE, if (i < idx) 0.42f else 0.62f))
            lineViews[i].setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (active) 19f else 17f)
        }
        if (autoScroll && idx in lineViews.indices) {
            val v = lineViews[idx]
            val target = (v.top - (height - v.height) / 2).coerceAtLeast(0)
            smoothScrollTo(0, target)
        }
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
        column.addView(sectionLabel(if (upcoming.isEmpty()) "NEXT UP · EMPTY" else "NEXT UP · ${upcoming.size} SONGS"))
        if (upcoming.isEmpty()) {
            val hint = Ui.label(context, if (controller.isDemo) "End of the demo queue." else "Start a DJ mix to build a new queue.", 13f, Color.WHITE, 0.62f).apply {
                setPadding(pad, pad, pad, pad)
                maxLines = 2
            }
            column.addView(hint)
        } else {
            val list = ArrayList(upcoming)
            for ((i, t) in list.withIndex()) {
                column.addView(PanelUi.trackRow(context, t, accent) { controller.playTracks(list, i) })
            }
        }
    }

    private fun sectionLabel(text: String): TextView = Ui.label(context, text, 11f, Color.WHITE, 0.6f).apply {
        letterSpacing = 0.12f
        val p = (8f * dm).toInt()
        setPadding(p, (10f * dm).toInt(), p, (4f * dm).toInt())
    }
}

/** Canvas video panel. Plays a muted looping clip only while the panel is actually visible. */
class CanvasPanel(context: Context) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val stage: FrameLayout
    private val stageBg: View
    private val placeholder: LinearLayout
    private val placeholderTitle: TextView
    private val placeholderSub: TextView
    private val caption: TextView
    private val iconPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var texture: TextureView? = null
    private var player: MediaPlayer? = null
    private var videoSurface: android.view.Surface? = null
    private var currentUrl: String? = null
    private var accent = Ui.GREEN
    private var ready = false
    private val restoreRunnable = Runnable {
        if (ready && visibility == View.VISIBLE && isShown) startIfNeeded()
    }

    init {
        setPadding((14f * dm).toInt(), (14f * dm).toInt(), (14f * dm).toInt(), (14f * dm).toInt())
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        stage = FrameLayout(context)
        stageBg = object : View(context) {
            override fun onDraw(canvas: android.graphics.Canvas) {
                val r = 18f * dm
                val rect = android.graphics.RectF(0f, 0f, width.toFloat(), height.toFloat())
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                p.shader = android.graphics.LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), intArrayOf(Ui.darken(accent, 0.35f), Ui.darken(accent, 0.75f)), null, android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRoundRect(rect, r, r, p)
                p.shader = null
                p.style = android.graphics.Paint.Style.STROKE
                p.strokeWidth = 1.4f * dm
                p.color = Ui.withAlpha(Color.WHITE, 0.4f * AppState.settings.outlineOpacity)
                canvas.drawRoundRect(rect, r, r, p)
            }
        }
        stage.addView(stageBg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        placeholder = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val icon = object : View(context) {
            override fun onDraw(canvas: android.graphics.Canvas) {
                iconPaint.color = Ui.withAlpha(Color.WHITE, 0.82f)
                Icons.draw(canvas, "canvas", width / 2f, height / 2f, 34f * dm, iconPaint)
            }
        }
        placeholder.addView(icon, LinearLayout.LayoutParams((60f * dm).toInt(), (60f * dm).toInt()))
        placeholderTitle = Ui.label(context, "No Canvas for this track", 15f, Color.WHITE, 0.9f).apply { gravity = Gravity.CENTER }
        placeholder.addView(placeholderTitle)
        placeholderSub = Ui.label(context, "Canvas video plays here when Spotify provides one.", 12f, Color.WHITE, 0.62f).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }
        placeholder.addView(placeholderSub)
        stage.addView(placeholder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        col.addView(stage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (170f * dm).toInt()))
        caption = Ui.label(context, "Canvas in Now Playing is on. Muted, looping, only while this screen is open.", 12f, Color.WHITE, 0.62f).apply {
            maxLines = 3
            val p = (10f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(caption)
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        ready = true
    }

    fun bind(track: Track?, accentColor: Int) {
        accent = accentColor
        stageBg.invalidate()
        if (!AppState.settings.canvas) {
            currentUrl = null
            releasePlayer()
            placeholder.visibility = View.VISIBLE
            placeholderTitle.text = "Canvas is turned off"
            placeholderSub.text = "Turn on Canvas in Now Playing in Settings to use it."
            caption.text = "Canvas is off in Settings."
            return
        }
        placeholderTitle.text = "No Canvas for this track"
        placeholderSub.text = "Canvas video plays here when Spotify provides one."
        caption.text = "Canvas in Now Playing is on. Muted, looping, only while this screen is open."
        val url = track?.canvasUrl
        if (url == currentUrl) {
            startIfNeeded()
            return
        }
        currentUrl = url
        releasePlayer()
        placeholder.visibility = if (url.isNullOrEmpty()) View.VISIBLE else View.GONE
        if (!url.isNullOrEmpty()) startIfNeeded()
    }

    /** Creates the video view only while this panel is shown inside a visible window. */
    private fun startIfNeeded() {
        val url = currentUrl
        if (!ready || url.isNullOrEmpty() || texture != null || player != null || !isShown) return
        val tv = TextureView(context)
        texture = tv
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (tv === texture) startVideo(Uri.parse(url), surface)
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                if (tv === texture) releasePlayer()
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
        stage.addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun startVideo(uri: Uri, surfaceTexture: SurfaceTexture) {
        runCatching {
            val mp = MediaPlayer()
            val surface = android.view.Surface(surfaceTexture)
            videoSurface = surface
            mp.setSurface(surface)
            mp.setDataSource(context, uri)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnPreparedListener { if (player === it) it.start() }
            mp.setOnErrorListener { failed, _, _ ->
                if (player === failed) {
                    post {
                        if (player === failed) {
                            releasePlayer()
                            placeholderTitle.text = "Canvas could not play"
                            placeholderSub.text = "The video did not load. It may be unavailable right now."
                            placeholder.visibility = View.VISIBLE
                        }
                    }
                }
                true
            }
            mp.prepareAsync()
            player = mp
        }.onFailure { releasePlayer() }
    }

    /** Stops decoding and releases the player, its Surface and the TextureView. */
    private fun releasePlayer() {
        val p = player
        player = null
        p?.let {
            runCatching {
                it.setOnPreparedListener(null)
                it.setOnErrorListener(null)
                it.reset()
                it.release()
            }
        }
        videoSurface?.let { runCatching { it.release() } }
        videoSurface = null
        val tv = texture
        texture = null
        tv?.let {
            it.surfaceTextureListener = null
            runCatching { stage.removeView(it) }
        }
    }

    private fun scheduleStart() {
        if (currentUrl.isNullOrEmpty()) return
        removeCallbacks(restoreRunnable)
        post(restoreRunnable)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!ready) return
        if (visibility == View.VISIBLE) scheduleStart() else releasePlayer()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (!ready) return
        if (visibility == View.VISIBLE) scheduleStart() else releasePlayer()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(restoreRunnable)
        releasePlayer()
        super.onDetachedFromWindow()
    }

    fun release() {
        removeCallbacks(restoreRunnable)
        releasePlayer()
        currentUrl = null
    }
}

/** DJ panel: builds a smart mix from recent, top and liked songs. */
class DjPanel(context: Context, private val controller: PlayerController) : LinearLayout(context) {
    private val dm = resources.displayMetrics.density
    private val status: TextView
    private val build: GlassButton
    private var accent = Ui.GREEN

    init {
        orientation = LinearLayout.VERTICAL
        setPadding((14f * dm).toInt(), (14f * dm).toInt(), (14f * dm).toInt(), (14f * dm).toInt())
        val intro = Ui.label(context, "DJ builds a smart mix from your recent, top and liked songs, then shuffles it so the same artist does not play twice in a row.", 13f, Color.WHITE, 0.72f).apply {
            maxLines = 3
        }
        addView(intro)
        build = GlassButton(context).apply {
            configure("dj", "Build DJ mix", 50f, true, accent, 20f)
            contentDescription = "Build DJ mix"
            action = { startMix() }
        }
        val lpBtn = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpBtn.topMargin = (10f * dm).toInt()
        addView(build, lpBtn)
        status = Ui.label(context, "", 13f, Color.WHITE, 0.8f).apply {
            maxLines = 3
            val p = (8f * dm).toInt()
            setPadding(p, p, p, p)
        }
        addView(status)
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
