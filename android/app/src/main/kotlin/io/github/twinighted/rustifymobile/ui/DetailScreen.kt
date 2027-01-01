package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.BulkDownloadState
import io.github.twinighted.rustifymobile.core.DetailData
import io.github.twinighted.rustifymobile.core.Playlist
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track

class DetailScreen(context: Context, private val activity: MainActivity) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val topFade = TopFadeOverlay(context)
    private var topInset = 0
    private var bottomInset = 0
    private fun currentTrackUri(): String? = nowPlayingUri(activity)
    private var accent: Int = Ui.GREEN
    private var seq = 0
    private var lastKind = ""
    private var lastData: DetailData? = null
    private var addPanelOpen = false
    private var addSearchSeq = 0
    private var addPanel: LinearLayout? = null
    private var addPanelMessage: TextView? = null
    private var bulkInfo: TextView? = null

    init {
        setBackgroundColor(Color.TRANSPARENT)
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topFade, LayoutParams(LayoutParams.MATCH_PARENT, 0).apply { gravity = Gravity.TOP })
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ -> topFade.setScroll(scrollY) }
    }

    private fun backButton(): GlassButton = GlassButton(context).apply {
        configure("back", null, 46f, false, accent, 21f)
        contentDescription = "Back"
        action = { activity.closeDetail() }
    }

    fun setInsets(top: Int, bottom: Int) {
        topInset = top
        bottomInset = bottom
        applyInsets()
    }

    private fun applyInsets() {
        scroll.clipToPadding = true
        scroll.setPadding(0, topInset, 0, bottomInset)
        content.setPadding((20f * dm).toInt(), (10f * dm).toInt(), (20f * dm).toInt(), (18f * dm).toInt())
        topFade.topInsetPx = topInset
        topFade.refreshLayout()
    }

    private fun headerRow(kind: String): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(backButton())
        row.addView(Ui.label(context, kind.replaceFirstChar { it.uppercase() }, 16f, Color.WHITE, 0.82f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    fun show(kind: String, id: String) {
        applyInsets()
        val mySeq = ++seq
        addSearchSeq++
        if (lastKind != kind) addPanelOpen = false
        addPanel = null
        addPanelMessage = null
        lastKind = kind
        lastData = null
        content.removeAllViews()
        content.addView(headerRow(kind))
        content.addView(messageCardView(context, accent, "Loading…"))
        Repo.loadDetail(kind, id) { result ->
            if (mySeq != seq || visibility != View.VISIBLE) return@loadDetail
            content.removeAllViews()
            content.addView(headerRow(kind))
            result.onSuccess { d -> render(d) }
            result.onFailure {
                content.addView(
                    messageCardView(context, accent, it.message ?: "Couldn't load this item. Check your connection and try again.", "Retry") { show(kind, id) }
                )
            }
        }
    }

    /** Short status line under the Download all button. */
    private fun bulkInfoText(d: DetailData, pageKey: String, missingCount: Int, estBytes: Long, state: BulkDownloadState, otherRunning: Boolean): String {
        val mine = state.key == pageKey
        return when {
            state.running && mine -> "Skipping songs already on this phone. ${state.done} of ${state.total} done · total about ${formatSize(state.bytes)}."
            otherRunning -> "Another page is downloading its songs. This button unlocks when it finishes."
            mine && state.total > 0 && state.saved + state.failed > 0 -> "Downloaded ${state.saved} of ${state.total} songs" + (if (state.failed > 0) ", ${state.failed} failed" else "") + " · about ${formatSize(state.bytes)}."
            missingCount > 0 -> "$missingCount of ${d.tracks.size} songs not downloaded yet · about ${formatSize(estBytes)} at 160 kbps. Songs already on this phone are skipped."
            else -> "Every song here is already saved on this phone."
        }
    }

    /** Updates only the status line during a Download all job (no full page rebuild). */
    private fun updateBulkInfo(d: DetailData, pageKey: String, estBytes: Long, state: BulkDownloadState) {
        val view = bulkInfo ?: return
        val missingCount = d.tracks.count { it.id !in Repo.app.store.downloadIds }
        view.text = bulkInfoText(d, pageKey, missingCount, estBytes, state, otherRunning = false)
    }

    /** Re-renders an open detail page so its now-playing row follows the current song. */
    fun refreshNowPlaying() {
        if (visibility == View.VISIBLE) lastData?.let { render(it) }
    }

    /** Re-renders an open detail page when the Settings text size changes. */
    fun refreshTextSize() {
        if (visibility == View.VISIBLE) lastData?.let { render(it) }
    }

    /** Compact size label for the estimated download total (160 kbps Ogg). */
    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1_000_000.0)
        bytes >= 1_000L -> "${(bytes + 500L) / 1_000L} KB"
        else -> "$bytes B"
    }

    /** Re-renders an open detail page when the playing song's colour changes. */
    fun applyLookAccent(color: Int) {
        if (accent == color) return
        accent = color
        if (visibility == View.VISIBLE) lastData?.let { render(it) }
    }

    private fun render(d: DetailData) {
        lastData = d
        content.removeAllViews()
        content.addView(headerRow(lastKind))
        // Accent comes from MainActivity.applyLookAccent: the playing song palette, or green when idle.
        val art = ArtView(context).apply {
            cornerDp = 26f
            insetDp = 8f
            this.accent = accent
            setTrack(Track(d.id, d.uri, d.title, d.subtitle, "", d.title, d.id, d.artUrl, 0L), accent)
        }
        val artBox = FrameLayout(context)
        artBox.addView(art, FrameLayout.LayoutParams((170f * dm).toInt(), (170f * dm).toInt()).apply { gravity = Gravity.CENTER })
        val lpArt = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpArt.topMargin = (6f * dm).toInt()
        content.addView(artBox, lpArt)

        val title = Ui.pulseableText(context, guard = true).apply {
            text = d.title
            typeface = Ui.font(context)
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        content.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        content.addView(Ui.label(context, d.subtitle, 13.5f, Color.WHITE, 0.72f).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (d.description.isNotEmpty()) {
            content.addView(Ui.label(context, d.description, 12.5f, Color.WHITE, 0.62f).apply {
                gravity = Gravity.CENTER
                maxLines = 3
                val p = (10f * dm).toInt()
                setPadding(p, p, p, p)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        if (d.warning != null) {
            content.addView(messageCardView(context, accent, d.warning, "Retry") { show(lastKind, d.id) })
        }

        if (d.tracks.isNotEmpty()) {
            val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            val play = GlassButton(context).apply {
                configure("play", "Play", 52f, true, accent, 22f)
                textSp = 16f
                contentDescription = "Play ${d.title}"
                action = { activity.playTracks(d.tracks, 0, d.uri) }
            }
            btnRow.addView(play)
            val shuffle = GlassButton(context).apply {
                configure("shuffle", "Shuffle", 48f, false, accent, 19f)
                textSp = 14f
                contentDescription = "Shuffle play ${d.title}"
                action = { activity.playTracks(Repo.shuffleOrder(d.tracks), 0, d.uri) }
            }
            val lpShuffle = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpShuffle.leftMargin = (8f * dm).toInt()
            btnRow.addView(shuffle, lpShuffle)
            if (d.kind == "playlist") {
                val addSongs = GlassButton(context).apply {
                    configure("note", "Add songs", 48f, false, accent, 18f)
                    textSp = 13.5f
                    contentDescription = "Add songs to ${d.title}"
                    action = {
                        addPanelOpen = !addPanelOpen
                        render(d)
                    }
                }
                val lpAdd = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lpAdd.leftMargin = (8f * dm).toInt()
                btnRow.addView(addSongs, lpAdd)
            }
            val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpRow.topMargin = (8f * dm).toInt()
            content.addView(btnRow, lpRow)

            if (d.kind == "playlist" || d.kind == "album") {
                val pageKey = "${d.kind}:${d.id}"
                val downloadedIds = Repo.app.store.downloadIds
                val missing = d.tracks.filter { it.id !in downloadedIds }
                // 160 kbps Ogg is about 20 bytes per millisecond of audio.
                val estBytes = missing.sumOf { it.durationMs.coerceAtLeast(0L) * 20L }
                val repoState = Repo.bulkDownloadState()
                val state = if (repoState.key == pageKey) repoState else BulkDownloadState(key = pageKey)
                val runningMine = state.running && state.key == pageKey
                val otherRunning = repoState.running && repoState.key != pageKey
                val dlAll = GlassButton(context).apply {
                    val label = when {
                        runningMine -> "Downloading ${state.done} of ${state.total}…"
                        otherRunning -> "Download in progress on another page"
                        missing.isEmpty() && d.tracks.isNotEmpty() -> "All songs downloaded"
                        else -> "Download all · ${formatSize(estBytes)} est."
                    }
                    configure("download", label, 46f, runningMine, accent, 18f)
                    textSp = 13.5f
                    isEnabled = !repoState.running && missing.isNotEmpty()
                    alpha = if (repoState.running || missing.isNotEmpty()) 1f else 0.6f
                    contentDescription = if (missing.isEmpty()) "All songs on ${d.title} are downloaded" else "Download ${missing.size} missing songs on ${d.title}, about ${formatSize(estBytes)}"
                    action = {
                        if (!repoState.running && missing.isNotEmpty()) {
                            val started = Repo.startBulkDownload(pageKey, d.tracks, estBytes, onUpdate = { st ->
                                if (lastKind == d.kind && lastData?.id == d.id) updateBulkInfo(d, pageKey, estBytes, st)
                            }, onDone = { st ->
                                if (isAttachedToWindow) {
                                    if (lastKind == d.kind && lastData?.id == d.id) {
                                        val msg = when {
                                            st.failed > 0 -> "Downloaded ${st.saved} songs, ${st.failed} failed"
                                            st.saved > 0 -> "Downloaded ${st.saved} songs"
                                            else -> "All songs were already downloaded"
                                        }
                                        activity.toast(msg)
                                    }
                                    // Always rebuild the open page so a job that ran while the user
                                    // moved to another playlist/album unlocks that page's button too.
                                    lastData?.let { render(it) }
                                }
                            })
                            if (started) render(d)
                        }
                    }
                }
                val lpAll = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lpAll.topMargin = (8f * dm).toInt()
                content.addView(dlAll, lpAll)
                val infoView = Ui.label(context, bulkInfoText(d, pageKey, missing.size, estBytes, state, otherRunning), 12.5f, Color.WHITE, 0.66f).apply {
                    maxLines = 3
                    ellipsize = null
                    val p = (6f * dm).toInt()
                    setPadding(p, (5f * dm).toInt(), p, 0)
                }
                bulkInfo = infoView
                content.addView(infoView)
            }

            if (d.kind == "playlist" && addPanelOpen) {
                content.addView(buildAddPanel(d))
            }

            content.addView(Ui.label(context, if (d.kind == "artist") "TOP TRACKS" else "SONGS", 11.5f, Color.WHITE, 0.62f).apply {
                letterSpacing = 0.12f
                val p = (8f * dm).toInt()
                setPadding(p, (14f * dm).toInt(), p, (4f * dm).toInt())
            })
            val list = d.tracks
            for ((i, t) in list.withIndex()) {
                if (d.kind == "playlist") {
                    content.addView(playlistEditRow(d, list, i, t))
                } else {
                    val row = PanelUi.trackRow(context, t, accent, isCurrent = t.uri == currentTrackUri()) { activity.playTracks(list, i, d.uri) }
                    content.addView(row)
                }
            }
        } else if (d.kind != "artist") {
            content.addView(messageCardView(context, accent, "No playable songs here yet."))
        }

        if (d.albums.isNotEmpty()) {
            content.addView(Ui.label(context, "ALBUMS", 11.5f, Color.WHITE, 0.62f).apply {
                letterSpacing = 0.12f
                val p = (8f * dm).toInt()
                setPadding(p, (14f * dm).toInt(), p, (4f * dm).toInt())
            })
            for (a in d.albums) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    contentDescription = "${a.name} album"
                    setOnClickListener { activity.openDetail("album", a.id) }
                    val v = (8f * dm).toInt()
                    setPadding(v, v, v, v)
                }
                val thumb = ArtView(context).apply {
                    cornerDp = 14f
                    insetDp = 4f
                    accent = accent
                    setTrack(Track(a.id, a.uri, a.name, a.artist, "", a.name, a.id, a.artUrl, 0L, colorHex = a.colorHex), accent)
                }
                row.addView(thumb, LinearLayout.LayoutParams((58f * dm).toInt(), (58f * dm).toInt()))
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
                col.addView(Ui.label(context, a.name, 15f, Color.WHITE))
                val meta = listOf(a.releaseDate.take(4), if (a.totalTracks > 0) "${a.totalTracks} songs" else "").filter { it.isNotEmpty() }.joinToString(" · ")
                if (meta.isNotEmpty()) col.addView(Ui.label(context, meta, 12.5f, Color.WHITE, 0.66f))
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                lp.leftMargin = (10f * dm).toInt()
                row.addView(col, lp)
                content.addView(row)
            }
        }
        // Extra room so the last row never draws under the tab bar on every detail page.
        content.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (20f * dm).toInt()) })
    }

    /** One playlist row with its own play row plus Up, Down and Remove controls. */
    private fun playlistEditRow(d: DetailData, list: List<Track>, index: Int, t: Track): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val playRow = PanelUi.trackRow(context, t, accent, isCurrent = t.uri == currentTrackUri()) { activity.playTracks(list, index, d.uri) }
        row.addView(playRow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun smallButton(icon: String, desc: String, enabled: Boolean = true, rotateUp: Boolean = false, onTap: () -> Unit): GlassButton =
            GlassButton(context).apply {
                configure(icon, null, 36f, false, accent, 14f)
                rotation = if (rotateUp) 180f else 0f
                contentDescription = desc
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.35f
                action = onTap
            }
        if (t.uid.isNotEmpty()) {
            row.addView(smallButton("chevron_down", "Move ${t.title} up", enabled = index > 0, rotateUp = true) {
                Repo.reorderPlaylistTrack(d.id, t.uid, index - 1) { result ->
                    result.onSuccess {
                        activity.toast("Playlist updated")
                        show(lastKind, d.id)
                    }.onFailure { activity.toast(it.message ?: "Couldn't move this song.") }
                }
            })
            row.addView(smallButton("chevron_down", "Move ${t.title} down", enabled = index < list.lastIndex) {
                Repo.reorderPlaylistTrack(d.id, t.uid, index + 1) { result ->
                    result.onSuccess {
                        activity.toast("Playlist updated")
                        show(lastKind, d.id)
                    }.onFailure { activity.toast(it.message ?: "Couldn't move this song.") }
                }
            })
        }
        row.addView(smallButton("trash", "Remove ${t.title} from playlist") {
            Repo.removeFromPlaylist(d.id, t) { result ->
                result.onSuccess {
                    activity.toast("Removed from playlist")
                    show(lastKind, d.id)
                }.onFailure { activity.toast(it.message ?: "Couldn't remove this song.") }
            }
        })
        return row
    }

    /** Inline panel for searching and adding songs to this playlist. */
    private fun buildAddPanel(d: DetailData): View {
        val card = GlassCard(context).apply { cornerDp = 22f; accent = this@DetailScreen.accent }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (12f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(Ui.label(context, "Add songs", 16f, Color.WHITE))
        val input = Ui.glassInput(context, "Search songs to add")
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val lpInput = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46f * dm).toInt())
        lpInput.topMargin = (8f * dm).toInt()
        col.addView(input, lpInput)
        val resultsCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val msg = Ui.label(context, "", 12.5f, Color.WHITE, 0.7f).apply {
            val p = (4f * dm).toInt()
            setPadding(p, (6f * dm).toInt(), p, (2f * dm).toInt())
        }
        addPanelMessage = msg
        val searchBtn = GlassButton(context).apply {
            configure(null, "Search", 40f, true, accent)
            textSp = 13f
            contentDescription = "Search songs to add"
            action = {
                val q = input.text?.toString().orEmpty().trim()
                if (q.isEmpty()) {
                    msg.text = "Type a song or artist name."
                } else {
                msg.text = "Searching…"
                resultsCol.removeAllViews()
                val mySeq = ++addSearchSeq
                Repo.search(q) { result ->
                    if (mySeq != addSearchSeq || !isAttachedToWindow) return@search
                    msg.text = ""
                    result.onSuccess { r ->
                        val shown = r.tracks.take(8)
                        if (shown.isEmpty()) {
                            msg.text = "No songs found."
                            return@onSuccess
                        }
                        for (track in shown) {
                            val row = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                val v = (4f * dm).toInt()
                                setPadding(v, v, v, v)
                            }
                            val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                            textCol.addView(Ui.label(context, track.title, 14f, Color.WHITE))
                            textCol.addView(Ui.label(context, track.artist, 11.5f, Color.WHITE, 0.62f))
                            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                            val addBtn = GlassButton(context).apply {
                                configure(null, "Add", 36f, false, accent)
                                textSp = 12f
                                contentDescription = "Add ${track.title} to playlist"
                                action = {
                                    isEnabled = false
                                    alpha = 0.5f
                                    Repo.addToPlaylist(d.id, track) { res ->
                                        res.onSuccess {
                                            activity.toast("Added to playlist")
                                            show(lastKind, d.id)
                                        }.onFailure {
                                            isEnabled = true
                                            alpha = 1f
                                            activity.toast(it.message ?: "Couldn't add this song.")
                                        }
                                    }
                                }
                            }
                            row.addView(addBtn)
                            resultsCol.addView(row)
                        }
                    }.onFailure { msg.text = it.message ?: "Search failed. Check your connection." }
                }
                }
            }
        }
        val lpSearch = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpSearch.topMargin = (6f * dm).toInt()
        col.addView(searchBtn, lpSearch)
        col.addView(msg)
        col.addView(resultsCol)
        card.addView(col)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = (6f * dm).toInt()
        card.layoutParams = lp
        addPanel = col
        return card
    }
}
