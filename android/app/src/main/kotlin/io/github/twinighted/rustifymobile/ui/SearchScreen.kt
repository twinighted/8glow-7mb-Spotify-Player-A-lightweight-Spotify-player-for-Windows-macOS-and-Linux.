package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.Album
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Artist
import io.github.twinighted.rustifymobile.core.Playlist
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.SearchResults

class SearchScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private val handler = Handler(Looper.getMainLooper())
    private val input = Ui.glassInput(context, "Songs, artists, albums, playlists")
    private val resultsColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val chips = ArrayList<GlassButton>()
    private val filters = listOf("all" to "All", "track" to "Songs", "artist" to "Artists", "album" to "Albums", "playlist" to "Playlists")
    private var filter = "all"
    private var query = ""
    private var results: SearchResults? = null
    private var loading = false
    private var error: String? = null
    private var searchSeq = 0

    private val runSearch = Runnable {
        val q = query.trim()
        if (q.isEmpty()) return@Runnable
        doSearch(q)
    }

    init {
        content.addView(Ui.label(context, "Search", 27f, Color.WHITE))
        val lpInput = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (50f * dm).toInt())
        lpInput.topMargin = (12f * dm).toInt()
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                handler.removeCallbacks(runSearch)
                if (query.isBlank()) {
                    results = null
                    error = null
                    loading = false
                    render()
                } else {
                    handler.postDelayed(runSearch, 320L)
                }
            }
        })
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                handler.removeCallbacks(runSearch)
                if (query.isNotBlank()) {
                    activity.app.store.addRecentSearch(query)
                    doSearch(query.trim())
                }
                true
            } else false
        }
        content.addView(input, lpInput)
        val row = ArrayList<GlassButton>()
        for ((key, label) in filters) {
            val c = chipButton(label, key == filter) {
                filter = key
                for ((i, b) in chips.withIndex()) {
                    val on = filters[i].first == filter
                    b.filled = on
                    b.active = on
                    b.invalidate()
                }
                render()
            }
            chips.add(c)
            row.add(c)
        }
        val lpChips = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpChips.topMargin = (8f * dm).toInt()
        content.addView(chipRow(row), lpChips)
        content.addView(resultsColumn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    override fun onShown() {
        isVisible = true
        if (dirty) {
            dirty = false
            restyle = false
            refresh()
        } else {
            restyle = false
            render()
        }
    }

    override fun onHidden() {
        isVisible = false
        handler.removeCallbacks(runSearch)
    }

    override fun refresh() {
        handler.removeCallbacks(runSearch)
        searchSeq++
        results = null
        error = null
        loading = false
        if (query.isNotEmpty() || input.text.isNotEmpty()) {
            query = ""
            input.setText("")
        }
        render()
    }

    override fun refreshNowPlaying() {
        if (isVisible) render()
    }

    protected override fun onAccentChanged() {
        for (b in chips) b.setAccentColor(accent)
        if (isVisible) render() else restyle = true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(runSearch)
        super.onDetachedFromWindow()
    }

    private fun doSearch(q: String) {
        if (!AppState.signedIn) {
            results = null
            loading = false
            error = null
            render()
            return
        }
        val seq = ++searchSeq
        loading = true
        error = null
        render()
        Repo.search(q) { result ->
            if (seq != searchSeq) return@search
            loading = false
            result.onSuccess {
                results = it
                error = null
            }.onFailure {
                results = null
                error = it.message ?: "Search failed."
            }
            if (isVisible) render()
        }
    }

    private fun render() {
        applyInsets()
        resultsColumn.removeAllViews()
        if (!AppState.signedIn) {
            resultsColumn.addView(errorCard("Sign in with Spotify to search songs, artists, albums and playlists.", "Sign in") { activity.openLogin() })
            return
        }
        val q = query.trim()
        if (q.isEmpty()) {
            val recents = activity.app.store.recentSearches
            if (recents.isNotEmpty()) {
                resultsColumn.addView(smallTitle("RECENT SEARCHES"))
                val row = ArrayList<GlassButton>()
                for (r in recents) {
                    row.add(chipButton(r.take(18), false) {
                        input.setText(r)
                        input.setSelection(input.text.length)
                    })
                }
                resultsColumn.addView(chipRow(row))
            }
            resultsColumn.addView(messageCard("Search Spotify songs, artists, albums and playlists."))
            return
        }
        if (loading) {
            resultsColumn.addView(messageCard("Searching…"))
            return
        }
        val err = error
        if (err != null) {
            resultsColumn.addView(errorCard(err) { doSearch(q) })
            return
        }
        val r = results ?: return
        var shown = 0
        if ((filter == "all" || filter == "track") && r.tracks.isNotEmpty()) {
            resultsColumn.addView(sectionTitle("Songs"))
            val list = r.tracks
            for ((i, t) in list.withIndex()) {
                resultsColumn.addView(trackRow(t, accent, isCurrent = t.uri == currentTrackUri()) { activity.playTracks(list, i) })
                shown++
            }
        }
        if ((filter == "all" || filter == "artist") && r.artists.isNotEmpty()) {
            resultsColumn.addView(sectionTitle("Artists"))
            for (a in r.artists) {
                resultsColumn.addView(simpleRow(a.name, "Artist", a.artUrl, a.colorHex, accent) { activity.openDetail("artist", a.id) })
                shown++
            }
        }
        if ((filter == "all" || filter == "album") && r.albums.isNotEmpty()) {
            resultsColumn.addView(sectionTitle("Albums"))
            for (a in r.albums) {
                resultsColumn.addView(simpleRow(a.name, "Album · ${a.artist}", a.artUrl, a.colorHex, accent) { activity.openDetail("album", a.id) })
                shown++
            }
        }
        if ((filter == "all" || filter == "playlist") && r.playlists.isNotEmpty()) {
            resultsColumn.addView(sectionTitle("Playlists"))
            for (p in r.playlists) {
                resultsColumn.addView(simpleRow(p.name, "Playlist · ${p.owner.ifEmpty { "Spotify" }}", p.artUrl, p.colorHex, accent) { activity.openDetail("playlist", p.id) })
                shown++
            }
        }
        if (shown == 0) resultsColumn.addView(messageCard("No results for \"$q\"."))
    }
}
