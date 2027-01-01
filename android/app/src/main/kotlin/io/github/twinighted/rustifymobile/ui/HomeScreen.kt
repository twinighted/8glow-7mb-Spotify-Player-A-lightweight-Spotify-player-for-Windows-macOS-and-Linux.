package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.HomeData
import io.github.twinighted.rustifymobile.core.Playlist
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.SpyLogger

class HomeScreen(context: Context, activity: MainActivity) : Screen(context, activity) {
    private var data: HomeData? = null
    private var loading = false
    private var error: String? = null
    private var lastLoadedAt = 0L
    private var loadSeq = 0
    private var prefetchListening = false

    override fun onShown() {
        isVisible = true
        if (!AppState.signedIn) {
            if (data != null || loading || error != null) {
                data = null
                loading = false
                error = null
            }
            dirty = false
            restyle = false
            render()
            return
        }
        if (data == null && !loading) {
            // Show the splash prefetch result or the last Home saved on disk right away.
            val recent = Repo.recentHome()
            val cached = recent ?: Repo.cachedHome()
            if (cached != null) {
                data = cached
                // Disk-only data has not been confirmed by a network request in this session.
                lastLoadedAt = if (recent != null) SystemClock.elapsedRealtime() else 0L
                dirty = false
                restyle = false
                render()
            }
        }
        if (activity.isSplashActive()) {
            // Fresh start: join the splash prefetch and consume its result directly.
            if (dirty || restyle) {
                dirty = false
                restyle = false
                render()
            }
            listenForPrefetch()
            return
        }
        if (!loading && SystemClock.elapsedRealtime() - lastLoadedAt > 60_000L) {
            refresh()
        } else if (data == null && !loading) {
            refresh()
        } else if (dirty || restyle) {
            dirty = false
            restyle = false
            render()
        }
    }

    private fun listenForPrefetch() {
        if (prefetchListening) return
        prefetchListening = true
        val seq = loadSeq
        Repo.prefetchHome { result ->
            if (seq != loadSeq) return@prefetchHome
            onPrefetchResult(result)
        }
    }

    private fun onPrefetchResult(result: Result<HomeData>) {
        prefetchListening = false
        result.onSuccess { fresh ->
            data = fresh
            error = fresh.warning
            loading = false
            lastLoadedAt = SystemClock.elapsedRealtime()
            dirty = !isVisible
            restyle = false
        }.onFailure { e ->
            loading = false
            val msg = e.message ?: "Couldn't reach Spotify. Check your connection."
            // Keep a saved Home on screen with a quiet warning; show an error card only when empty.
            error = if (data != null) "Some music didn't refresh. $msg" else msg
            dirty = !isVisible
        }
        if (isVisible) render()
    }

    /** Splash ended: show the Home prefetched during the splash, or load it if that failed. */
    fun onSplashFinished() {
        if (!AppState.signedIn) return
        if (data == null && !loading && !prefetchListening) {
            // Home was not the open tab during the splash: take the fresh prefetch result
            // from Repo instead of sending a second request.
            val recent = Repo.recentHome()
            if (recent != null) {
                data = recent
                error = recent.warning
                lastLoadedAt = SystemClock.elapsedRealtime()
                dirty = false
                restyle = false
                if (isVisible) render()
                return
            }
            if (error == null) refresh() else if (isVisible) render()
        } else if (isVisible) {
            render()
        }
    }

    protected override fun onAccentChanged() {
        if (isVisible && data != null) render() else restyle = true
    }

    override fun refresh() {
        if (loading) return
        if (!AppState.signedIn) {
            // Signed out: the screen shows the sign-in card, so no network calls are needed.
            loading = false
            error = null
            data = null
            render()
            return
        }
        loading = true
        val hadData = data != null
        if (!hadData) error = null
        // With cached data on screen there is no loading card: the refresh stays quiet.
        if (data == null) render()
        val seq = ++loadSeq
        val startedAt = SystemClock.elapsedRealtime()
        SpyLogger.event("UI", "home_refresh_start cached=${data != null}")
        Repo.loadHome { result ->
            if (seq != loadSeq) return@loadHome
            loading = false
            SpyLogger.event("UI", "home_refresh_end ok=${result.isSuccess} ms=${SystemClock.elapsedRealtime() - startedAt}")
            result.onSuccess {
                data = it
                error = it.warning
                lastLoadedAt = SystemClock.elapsedRealtime()
            }.onFailure {
                SpyLogger.error("HOME", "loadHome failed cached=${data != null}", it)
                val msg = it.message ?: "Couldn't reach Spotify. Check your connection."
                if (data == null) {
                    error = msg
                } else {
                    // Keep the last Home on screen; show a quiet warning line instead of an error card.
                    error = "Some music didn't refresh. $msg"
                }
            }
            if (isVisible) render()
        }
    }

    fun reload() {
        // Drop any in-flight load from the previous session and clear its data.
        loadSeq++
        prefetchListening = false
        loading = false
        data = null
        error = null
        lastLoadedAt = 0L
        dirty = true
        if (isVisible) refresh()
    }

    override fun refreshNowPlaying() {
        if (isVisible && data != null) render()
    }

    /** Rebuilds the header when the profile name/picture arrives (no network call). */
    fun refreshHeader() {
        if (isVisible) render()
    }

    private fun render() {
        applyInsets()
        content.removeAllViews()
        val signedIn = AppState.signedIn
        content.addView(
            spotifyHeader(
                if (signedIn) "Signed in${if (AppState.profileName.isNotEmpty()) " as ${AppState.profileName}" else ""}" else "Your phone music app"
            ) { activity.openAccount() }
        )

        if (!signedIn) {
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
            inner.addView(btnRow)
            card.addView(inner)
            val lpCard = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpCard.topMargin = (14f * dm).toInt()
            content.addView(card, lpCard)
        }
        if (!signedIn) {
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
        if (err != null) {
            // Refresh problem with cached Home still visible: a small warning line, not a full card.
            content.addView(Ui.label(context, err, 12f, Color.WHITE, 0.66f).apply {
                val p = (8f * dm).toInt()
                setPadding(p, (8f * dm).toInt(), p, (2f * dm).toInt())
                isClickable = true
                setOnClickListener {
                    if (AppState.settings.hapticEverywhere) runCatching { io.github.twinighted.rustifymobile.core.BeatHaptic.tick() }
                    SpyLogger.event("UI", "tap button=home_refresh_warning screen=${SpyLogger.currentScreen ?: "?"}")
                    refresh()
                }
                contentDescription = "Home refresh warning. Tap to retry."
            })
        }

        if (current.playlists.isNotEmpty()) {
            content.addView(sectionTitle("Jump back in"))
            for (p in current.playlists.take(4)) {
                content.addView(simpleRow(p.name, "Playlist · ${p.owner.ifEmpty { "Spotify" }}", p.artUrl, p.colorHex, accent) {
                    activity.openDetail("playlist", p.id)
                })
            }
        }
        val recentList = if (Repo.app.store.historyCleared) emptyList() else current.recent
        if (recentList.isNotEmpty()) {
            content.addView(sectionTitle("Recently played"))
            val list = recentList
            for ((i, t) in list.withIndex()) {
                content.addView(trackRow(t, accent, isCurrent = t.uri == currentTrackUri()) { activity.playTracks(list, i) })
            }
        }
        if (current.topTracks.isNotEmpty()) {
            content.addView(sectionTitle("Your top tracks"))
            val list = current.topTracks
            for ((i, t) in list.withIndex()) {
                content.addView(trackRow(t, accent, isCurrent = t.uri == currentTrackUri()) { activity.playTracks(list, i) })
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
        if (current.playlists.isEmpty() && recentList.isEmpty() && current.topTracks.isEmpty()) {
            content.addView(messageCard("Nothing here yet. Search for a song or follow a playlist in Spotify."))
        }
        content.addView(spacer(8))
    }
}
