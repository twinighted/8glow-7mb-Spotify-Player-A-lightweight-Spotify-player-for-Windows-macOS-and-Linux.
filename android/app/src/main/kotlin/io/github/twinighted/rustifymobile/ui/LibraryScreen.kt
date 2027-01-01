package io.github.twinighted.rustifymobile.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.Album
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Artist
import io.github.twinighted.rustifymobile.core.Json
import io.github.twinighted.rustifymobile.core.LibraryData
import io.github.twinighted.rustifymobile.core.Playlist
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track

class LibraryScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private val kinds = listOf("playlists" to "Playlists", "albums" to "Albums", "artists" to "Artists", "liked" to "Liked", "downloads" to "Downloads", "local" to "Local")
    private val chips = ArrayList<GlassButton>()
    private var kind = "playlists"
    private val listColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var data: LibraryData? = null
    private var localTracks: List<Track> = emptyList()
    private var localLoaded = false
    private var localLoading = false
    private var localError: String? = null
    private var downloadSort = "date"
    private var loading = false
    private var error: String? = null
    private var requestSeq = 0
    private val newPlaylistBtn = GlassButton(context)

    init {
        content.addView(Ui.label(context, "Your Library", 27f, Color.WHITE))
        val row = ArrayList<GlassButton>()
        for ((key, label) in kinds) {
            val c = chipButton(label, key == kind) { selectKind(key) }
            chips.add(c)
            row.add(c)
        }
        val lpChips = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpChips.topMargin = (10f * dm).toInt()
        // Wrap the chips so the Local section is reachable without hunting inside a scrolling row.
        content.addView(wrapChipRow(row), lpChips)
        newPlaylistBtn.configure("note", "New playlist", 44f, true, accent, 18f)
        newPlaylistBtn.textSp = 13.5f
        newPlaylistBtn.contentDescription = "Create a new playlist"
        newPlaylistBtn.action = { showCreatePlaylistDialog() }
        val lpNew = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpNew.topMargin = (8f * dm).toInt()
        content.addView(newPlaylistBtn, lpNew)
        content.addView(listColumn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun showCreatePlaylistDialog() {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18f * dm).toInt()
            setPadding(p, (8f * dm).toInt(), p, 0)
        }
        val nameInput = Ui.glassInput(context, "Playlist name")
        val descInput = Ui.glassInput(context, "Description (optional)")
        col.addView(nameInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48f * dm).toInt()))
        val lpDesc = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48f * dm).toInt())
        lpDesc.topMargin = (8f * dm).toInt()
        col.addView(descInput, lpDesc)
        val dialog = AlertDialog.Builder(context)
            .setTitle("New playlist")
            .setView(col)
            .setPositiveButton("Create", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val name = nameInput.text?.toString().orEmpty().trim()
                if (name.isEmpty()) {
                    activity.toast("Enter a playlist name.")
                    return@setOnClickListener
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
                Repo.createPlaylist(name, descInput.text?.toString().orEmpty()) { result ->
                    result.onSuccess {
                        dialog.dismiss()
                        activity.toast("Playlist created")
                        selectKind("playlists")
                    }.onFailure {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                        activity.toast(it.message ?: "Couldn't create the playlist.")
                    }
                }
            }
        }
        dialog.show()
    }

    override fun onShown() {
        isVisible = true
        if (dirty) {
            dirty = false
            restyle = false
            data = null
            error = null
            localLoaded = false
            localError = null
        }
        if (restyle) {
            restyle = false
            render()
        }
        load()
    }

    override fun refresh() {
        data = null
        error = null
        localLoaded = false
        localError = null
        load()
    }

    override fun refreshNowPlaying() {
        if (!isVisible) return
        if (kind == "local") {
            if (!localLoading) render()
        } else if (data != null && !loading) render()
    }

    protected override fun onAccentChanged() {
        for (b in chips) b.setAccentColor(accent)
        newPlaylistBtn.setAccentColor(accent)
        if (isVisible) {
            if (kind == "local" || data != null) render()
        } else restyle = true
    }

    private fun selectKind(key: String) {
        kind = key
        newPlaylistBtn.visibility = if (kind == "playlists") View.VISIBLE else View.GONE
        for ((i, b) in chips.withIndex()) {
            val on = kinds[i].first == kind
            b.filled = on
            b.active = on
            b.invalidate()
        }
        load()
    }

    private fun formatSavedBytes(bytes: Long): String = when {
        bytes <= 0L -> "Size unknown"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format("%.0f KB", bytes / 1024.0)
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    private fun load() {
        newPlaylistBtn.visibility = if (kind == "playlists") View.VISIBLE else View.GONE
        if (kind == "local") {
            requestSeq++
            loading = false
            error = null
            data = null
            localLoading = true
            localError = null
            render()
            val seq = requestSeq
            Repo.loadLocalTracks { result ->
                if (seq != requestSeq) return@loadLocalTracks
                localLoading = false
                localLoaded = true
                result.onSuccess {
                    localTracks = it
                    localError = null
                }.onFailure {
                    localTracks = emptyList()
                    localError = it.message ?: "Couldn't read local music."
                }
                if (isVisible) render()
            }
            return
        }
        if (!AppState.signedIn) {
            requestSeq++
            loading = false
            error = null
            data = null
            render()
            return
        }
        val seq = ++requestSeq
        loading = true
        error = null
        if (data?.kind != kind) data = null
        render()
        Repo.loadLibrary(kind) { result ->
            if (seq != requestSeq) return@loadLibrary
            loading = false
            result.onSuccess {
                data = it
                error = null
            }.onFailure {
                data = null
                error = it.message ?: "Couldn't load your library. Check your connection."
            }
            if (isVisible) render()
        }
    }

    private fun render() {
        applyInsets()
        listColumn.removeAllViews()
        if (kind == "local") {
            renderLocal()
            return
        }
        if (!AppState.signedIn) {
            listColumn.addView(errorCard("Sign in with Spotify to see your library.", "Sign in") { activity.openLogin() })
            return
        }
        if (loading && data == null) {
            listColumn.addView(messageCard("Loading…"))
            return
        }
        val err = error
        if (err != null && data == null) {
            listColumn.addView(errorCard(err) { load() })
            return
        }
        val d = data ?: return
        var shown = 0
        if (d.tracks.isNotEmpty()) {
            val list = d.tracks
            if (kind == "downloads") {
                val total = list.sumOf { it.downloadBytes.coerceAtLeast(0L) }
                listColumn.addView(smallTitle("${list.size} SAVED FOR OFFLINE LISTENING · ${formatSavedBytes(total)} TOTAL"))
                listColumn.addView(Ui.label(
                    context,
                    "Each song shows its saved audio size. Sort by newest first or largest first.",
                    12f, Color.WHITE, 0.62f
                ).apply {
                    val p = (8f * dm).toInt()
                    setPadding(p, (2f * dm).toInt(), p, (2f * dm).toInt())
                    maxLines = 3
                    ellipsize = null
                })
                val sorted = if (downloadSort == "size") {
                    list.sortedWith(compareByDescending<Track> { it.downloadBytes }.thenByDescending { it.savedAtMs })
                } else {
                    list.sortedByDescending { it.savedAtMs }
                }
                val sortRow = ArrayList<GlassButton>()
                sortRow.add(chipButton("Newest", downloadSort == "date") {
                    downloadSort = "date"
                    render()
                })
                sortRow.add(chipButton("Largest", downloadSort == "size") {
                    downloadSort = "size"
                    render()
                })
                listColumn.addView(chipRow(sortRow))
                for ((i, t) in sorted.withIndex()) {
                    listColumn.addView(trackRow(t, accent, isCurrent = t.uri == currentTrackUri(), subtitleExtra = formatSavedBytes(t.downloadBytes)) {
                        activity.playTracks(sorted, i)
                    })
                    shown++
                }
            } else {
                for ((i, t) in list.withIndex()) {
                    listColumn.addView(trackRow(t, accent, isCurrent = t.uri == currentTrackUri()) { activity.playTracks(list, i) })
                    shown++
                }
            }
        }
        if (d.albums.isNotEmpty()) {
            for (a in d.albums) {
                listColumn.addView(simpleRow(a.name, "Album · ${a.artist}", a.artUrl, a.colorHex, accent) { activity.openDetail("album", a.id) })
                shown++
            }
        }
        if (d.artists.isNotEmpty()) {
            for (a in d.artists) {
                listColumn.addView(simpleRow(a.name, "Artist", a.artUrl, a.colorHex, accent) { activity.openDetail("artist", a.id) })
                shown++
            }
        }
        if (d.playlists.isNotEmpty()) {
            for (p in d.playlists) {
                listColumn.addView(simpleRow(p.name, "Playlist · ${p.owner.ifEmpty { "Spotify" }}", p.artUrl, p.colorHex, accent) { activity.openDetail("playlist", p.id) })
                shown++
            }
        }
        if (shown == 0) {
            val msg = when (kind) {
                "liked" -> "Songs you like appear here."
                "downloads" -> "Nothing saved yet. Tap the download button in the player to keep a song's info, art and lyrics offline."
                "artists" -> "Artists you follow appear here."
                "albums" -> "Albums you save appear here."
                else -> "Playlists you own or follow appear here."
            }
            listColumn.addView(messageCard(msg))
        }
    }

    /** Local audio files saved in this app's folder. Works without a Spotify account. */
    private fun renderLocal() {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val importBtn = GlassButton(context).apply {
            configure("music", "Import music", 44f, true, accent, 18f)
            textSp = 13.5f
            contentDescription = "Import audio files from this phone"
            action = { activity.importLocalMusic() }
        }
        header.addView(importBtn)
        val refreshBtn = GlassButton(context).apply {
            configure("repeat", "Refresh", 44f, false, accent, 18f)
            textSp = 13.5f
            contentDescription = "Rescan local music folder"
            action = { activity.rescanLocalMusic() }
        }
        val lpRefresh = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRefresh.leftMargin = (8f * dm).toInt()
        header.addView(refreshBtn, lpRefresh)
        val lpH = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpH.topMargin = (10f * dm).toInt()
        lpH.bottomMargin = (6f * dm).toInt()
        listColumn.addView(header, lpH)
        listColumn.addView(Ui.label(
            context,
            "Audio files saved on this phone. Import MP3, FLAC, OGG, WAV, M4A or AAC files; they play without a Spotify account and stay in this app's private music folder.",
            12f, Color.WHITE, 0.62f
        ).apply {
            val p = (8f * dm).toInt()
            setPadding(p, (2f * dm).toInt(), p, (6f * dm).toInt())
            maxLines = 4
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
        })
        if (localError != null && localTracks.isEmpty()) {
            listColumn.addView(errorCard(localError!!) { load() })
            return
        }
        if (localLoading && !localLoaded) {
            listColumn.addView(messageCard("Loading local music…"))
            return
        }
        if (localTracks.isEmpty()) {
            listColumn.addView(messageCard("No local music yet. Import audio files from this phone."))
            return
        }
        listColumn.addView(smallTitle("${localTracks.size} LOCAL TRACK${if (localTracks.size == 1) "" else "S"} · SAVED ON THIS PHONE"))
        val list = localTracks
        for ((i, t) in list.withIndex()) {
            val subtitle = buildString {
                if (t.album.isNotBlank()) append(t.album) else append("Local file")
                if (t.durationMs > 0L) append(" · ").append(Json.formatTime(t.durationMs))
            }
            listColumn.addView(trackRow(t, accent, isCurrent = t.uri == currentTrackUri(), subtitleExtra = subtitle) {
                activity.playTracks(list, i)
            })
        }
    }
}
