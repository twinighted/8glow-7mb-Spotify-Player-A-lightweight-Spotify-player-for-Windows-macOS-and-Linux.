package io.github.twinighted.rustifymobile.ui
import io.github.twinighted.rustifymobile.core.Ui_Color

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.Album
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Artist
import io.github.twinighted.rustifymobile.core.DetailData
import io.github.twinighted.rustifymobile.core.HomeData
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.LibraryData
import io.github.twinighted.rustifymobile.core.Playlist
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.SearchResults
import io.github.twinighted.rustifymobile.core.Track

/** Base class for the four tabs: a padded scroll column with status-bar aware insets. */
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
        // the mini player/tab bar. clipToPadding keeps every scrolled row inside this
        // box, so no row ever draws under the clock, mini player or tab bar.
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
                    album = "", albumId = "", artUrl = artUrl, durationMs = 0L, colorHex = colorHex, demo = true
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

class HomeScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private var data: HomeData? = null
    private var loading = false
    private var error: String? = null
    private var lastLoadedAt = 0L
    private var loadSeq = 0

    override fun onShown() {
        isVisible = true
        if (data == null && !loading) refresh()
        else if (System.currentTimeMillis() - lastLoadedAt > 60_000L && !loading) refresh()
        else if (dirty || restyle) {
            dirty = false
            restyle = false
            render()
        }
    }

    protected override fun onAccentChanged() {
        if (isVisible && data != null) render() else restyle = true
    }

    override fun refresh() {
        if (loading) return
        val signedIn = AppState.signedIn
        val demo = Repo.isDemo
        if (!signedIn && !demo) {
            // Signed out: the screen shows the sign-in card, so no network calls are needed.
            loading = false
            error = null
            data = null
            render()
            return
        }
        loading = true
        error = null
        if (data == null) render()
        val seq = ++loadSeq
        Repo.loadHome { result ->
            if (seq != loadSeq) return@loadHome
            loading = false
            result.onSuccess {
                data = it
                error = it.warning
                lastLoadedAt = System.currentTimeMillis()
            }.onFailure {
                error = it.message ?: "Couldn't reach Spotify. Check your connection."
            }
            if (isVisible) render()
        }
    }

    fun reload() {
        // Drop any in-flight load from the previous session and clear its data.
        loadSeq++
        loading = false
        data = null
        error = null
        lastLoadedAt = 0L
        dirty = true
        if (isVisible) refresh()
    }

    private fun render() {
        applyInsets()
        content.removeAllViews()
        val signedIn = AppState.signedIn
        val demo = Repo.isDemo
        content.addView(
            header(
                "Rustify", when {
                    demo -> "Demo preview · no audio"
                    signedIn -> "Signed in${if (AppState.profileName.isNotEmpty()) " as ${AppState.profileName}" else ""}"
                    else -> "Your phone music app"
                }, "account", "Account and sign in"
            ) { activity.openAccount() }
        )

        if (!signedIn && !demo) {
            val card = GlassCard(context).apply { cornerDp = 26f; accent = accent }
            val inner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = (18f * dm).toInt()
                setPadding(p, p, p, p)
            }
            inner.addView(Ui.label(context, "Connect Spotify", 21f, Color.WHITE))
            inner.addView(Ui.label(context, "Sign in with your Spotify account to play music on this phone, browse your library, search and lyrics. Your session stays on this phone.", 13.5f, Color.WHITE, 0.74f).apply {
                maxLines = 4
                setPadding(0, (6f * dm).toInt(), 0, (10f * dm).toInt())
            })
            val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val signIn = GlassButton(context).apply {
                configure("spotify", "Sign in", 48f, true, accent, 20f)
                textSp = 15f
                contentDescription = "Sign in with Spotify"
                action = { activity.openLogin() }
            }
            btnRow.addView(signIn)
            val demoBtn = GlassButton(context).apply {
                configure(null, "Try demo preview", 44f, false, accent)
                textSp = 13.5f
                contentDescription = "Open the demo preview"
                action = { activity.enterDemo() }
            }
            val lpDemo = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpDemo.leftMargin = (8f * dm).toInt()
            btnRow.addView(demoBtn, lpDemo)
            inner.addView(btnRow)
            card.addView(inner)
            val lpCard = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpCard.topMargin = (14f * dm).toInt()
            content.addView(card, lpCard)
        }
        if (!signedIn && !demo) {
            content.addView(spacer(8))
            return
        }

        val current = data
        val err = error
        if (current == null) {
            if (err != null) content.addView(errorCard(err) { refresh() })
            else content.addView(messageCard("Loading your music…"))
            content.addView(spacer(8))
            return
        }
        if (err != null) content.addView(errorCard(err) { refresh() })

        if (current.playlists.isNotEmpty()) {
            content.addView(sectionTitle("Jump back in"))
            for (p in current.playlists.take(4)) {
                content.addView(simpleRow(p.name, "Playlist · ${p.owner.ifEmpty { "Spotify" }}", p.artUrl, p.colorHex, accent) {
                    activity.openDetail("playlist", p.id)
                })
            }
        }
        if (current.recent.isNotEmpty()) {
            content.addView(sectionTitle("Recently played"))
            val list = current.recent
            for ((i, t) in list.withIndex()) {
                content.addView(trackRow(t, accent) { activity.playTracks(list, i) })
            }
        }
        if (current.topTracks.isNotEmpty()) {
            content.addView(sectionTitle("Your top tracks"))
            val list = current.topTracks
            for ((i, t) in list.withIndex()) {
                content.addView(trackRow(t, accent) { activity.playTracks(list, i) })
            }
        }
        if (current.playlists.size > 4) {
            content.addView(sectionTitle("Your playlists"))
            for (p in current.playlists.drop(4)) {
                val subtitle = if (p.trackCount > 0) "Playlist · ${p.trackCount} songs" else "Playlist · ${p.owner.ifEmpty { "Spotify" }}"
                content.addView(simpleRow(p.name, subtitle, p.artUrl, p.colorHex, accent) {
                    activity.openDetail("playlist", p.id)
                })
            }
        }
        if (current.playlists.isEmpty() && current.recent.isEmpty() && current.topTracks.isEmpty()) {
            content.addView(messageCard("Nothing here yet. Search for a song or follow a playlist in Spotify."))
        }
        content.addView(spacer(8))
    }
}

// ---------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------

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

    protected override fun onAccentChanged() {
        for (b in chips) b.setAccentColor(accent)
        if (isVisible) render() else restyle = true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(runSearch)
        super.onDetachedFromWindow()
    }

    private fun doSearch(q: String) {
        if (!AppState.signedIn && !Repo.isDemo) {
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
        if (!AppState.signedIn && !Repo.isDemo) {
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
                resultsColumn.addView(trackRow(t, accent) { activity.playTracks(list, i) })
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

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

class LibraryScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private val kinds = listOf("playlists" to "Playlists", "albums" to "Albums", "artists" to "Artists", "liked" to "Liked", "downloads" to "Downloads")
    private val chips = ArrayList<GlassButton>()
    private var kind = "playlists"
    private val listColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var data: LibraryData? = null
    private var loading = false
    private var error: String? = null
    private var requestSeq = 0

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
        content.addView(chipRow(row), lpChips)
        content.addView(listColumn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    override fun onShown() {
        isVisible = true
        if (dirty) {
            dirty = false
            restyle = false
            data = null
            error = null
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
        load()
    }

    protected override fun onAccentChanged() {
        for (b in chips) b.setAccentColor(accent)
        if (isVisible) {
            if (data != null) render()
        } else restyle = true
    }

    private fun selectKind(key: String) {
        kind = key
        for ((i, b) in chips.withIndex()) {
            val on = kinds[i].first == kind
            b.filled = on
            b.active = on
            b.invalidate()
        }
        load()
    }

    private fun load() {
        if (!AppState.signedIn && !Repo.isDemo) {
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
        if (!AppState.signedIn && !Repo.isDemo) {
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
                listColumn.addView(smallTitle("${list.size} SAVED FOR OFFLINE LISTENING"))
            }
            for ((i, t) in list.withIndex()) {
                listColumn.addView(trackRow(t, accent) { activity.playTracks(list, i) })
                shown++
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
}

// ---------------------------------------------------------------------------
// Detail (playlist / album / artist), pushed over a tab
// ---------------------------------------------------------------------------

class DetailScreen(context: Context, private val activity: MainActivity) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
    }
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var topInset = 0
    private var bottomInset = 0
    private var accent: Int = Ui.GREEN
    private var seq = 0
    private var lastKind = ""
    private var lastData: DetailData? = null

    init {
        setBackgroundColor(Color.TRANSPARENT)
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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

    /** Re-renders an open detail page when the custom accent colour changes. */
    fun applyLookAccent(color: Int) {
        if (AppState.settings.pulseMode != "custom") return
        if (accent == color) return
        accent = color
        if (visibility == View.VISIBLE) lastData?.let { render(it) }
    }

    private fun render(d: DetailData) {
        lastData = d
        content.removeAllViews()
        content.addView(headerRow(lastKind))
        accent = if (AppState.settings.pulseMode == "custom") {
            Ui_Color.parse(AppState.settings.customColor)?.let { Ui_Color.normalize(it) } ?: Ui.GREEN
        } else {
            Ui_Color.parse(d.colorHex)?.let { Ui_Color.normalize(it) } ?: ImageLoader.accentFor(
                Track(d.id, d.uri, d.title, d.subtitle, "", "", "", d.artUrl, 0L, colorHex = d.colorHex)
            )
        }
        val art = ArtView(context).apply {
            cornerDp = 26f
            insetDp = 8f
            this.accent = accent
            setTrack(Track(d.id, d.uri, d.title, d.subtitle, "", d.title, d.id, d.artUrl, 0L, colorHex = d.colorHex, demo = d.demo), accent)
        }
        val artBox = FrameLayout(context)
        artBox.addView(art, FrameLayout.LayoutParams((170f * dm).toInt(), (170f * dm).toInt()).apply { gravity = Gravity.CENTER })
        val lpArt = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpArt.topMargin = (6f * dm).toInt()
        content.addView(artBox, lpArt)

        val title = TextView(context).apply {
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
                action = { activity.playTracks(Repo.smartShuffleOrder(d.tracks), 0, d.uri) }
            }
            val lpShuffle = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpShuffle.leftMargin = (8f * dm).toInt()
            btnRow.addView(shuffle, lpShuffle)
            val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpRow.topMargin = (8f * dm).toInt()
            content.addView(btnRow, lpRow)

            content.addView(Ui.label(context, if (d.kind == "artist") "TOP TRACKS" else "SONGS", 11.5f, Color.WHITE, 0.62f).apply {
                letterSpacing = 0.12f
                val p = (8f * dm).toInt()
                setPadding(p, (14f * dm).toInt(), p, (4f * dm).toInt())
            })
            val list = d.tracks
            for ((i, t) in list.withIndex()) {
                val row = PanelUi.trackRow(context, t, accent) { activity.playTracks(list, i, d.uri) }
                content.addView(row)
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
                    setTrack(Track(a.id, a.uri, a.name, a.artist, "", a.name, a.id, a.artUrl, 0L, colorHex = a.colorHex, demo = a.demo), accent)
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
        content.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (12f * dm).toInt()) })
    }
}

/** Shared glass card with a short status message (loading, empty or error) and an optional Retry. */
private fun messageCardView(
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
