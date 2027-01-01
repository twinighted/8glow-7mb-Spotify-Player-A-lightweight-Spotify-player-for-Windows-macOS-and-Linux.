package io.github.twinighted.rustifymobile.core
import io.github.twinighted.rustifymobile.RustifyApp

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Executors

data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val playlists: List<Playlist> = emptyList()
)

data class DetailData(
    val kind: String,
    val id: String,
    val uri: String,
    val title: String,
    val subtitle: String,
    val artUrl: String,
    val description: String,
    val colorHex: String?,
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val warning: String? = null
)

data class LibraryData(
    val kind: String,
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList()
)

data class PlayerSnapshot(
    val state: PlaybackState,
    val queue: List<Track>,
    val error: String? = null,
    val errorSerial: Long = 0L,
    val endSerial: Long = 0L,
    /** Increments on every natural track completion (including repeat-one). */
    val finishedSerial: Long = 0L,
    /** Natural track completion reached the real end of the queue. */
    val queueEndSerial: Long = 0L,
    /** Whether auto-advance is on in the engine. */
    val autoAdvance: Boolean = true,
    /** Real wait seconds from Spotify for a rate limit, or 0 when not a rate limit. */
    val retryAfterSecs: Long = 0L
)

/** Progress of a "Download all" job, owned by Repo so it survives page changes. */
data class BulkDownloadState(
    val key: String = "",
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val saved: Int = 0,
    val failed: Int = 0,
    val bytes: Long = 0L
)

/** Data layer: every call goes to the Rust core (Spotify desktop catalog/engine). */
object Repo {
    private const val TAG = "RustifyRepo"
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rustify-io").apply { isDaemon = true } }
    private val lyricsIo = Executors.newSingleThreadExecutor { r -> Thread(r, "rustify-lyrics").apply { isDaemon = true } }
    private val playerIo = Executors.newSingleThreadExecutor { r -> Thread(r, "rustify-player-io").apply { isDaemon = true } }
    private val downloadIo = Executors.newSingleThreadExecutor { r -> Thread(r, "rustify-download").apply { isDaemon = true } }
    private val downloadingIds = HashSet<String>()
    @Volatile
    private var downloadEpoch = 0L
    private val lyricCache = android.util.LruCache<String, Lyrics>(24)
    private val translationMiss = android.util.LruCache<String, Boolean>(24)
    private val lyricsSeq = java.util.concurrent.atomic.AtomicLong()
    private data class HomeRequest(val onResult: ((Result<HomeData>) -> Unit)?)
    private val homeFetchLock = Any()
    /** Bumped on sign out / cache clear so an old in-flight Home request is dropped. */
    private var homeEpoch = 0
    /** Epoch of the active Home request, or -1 when no request is running. */
    private var homeFetchingEpoch = -1
    private val homeWaiters = ArrayList<HomeRequest>()
    private var lastHomeResult: Result<HomeData>? = null
    private var lastHomeAt = 0L
    private val bulkLock = Any()
    private var bulkState = BulkDownloadState()

    lateinit var app: RustifyApp
    fun appReady(): Boolean = ::app.isInitialized
    private val store: Store get() = app.store

    /** Short, user-facing text for a failed Web API call. */
    fun apiError(res: ApiResult, fallback: String = "Couldn't reach Spotify. Check your connection."): String {
        val raw = res.error?.trim().orEmpty()
        return when (res.status) {
            429 -> raw.ifEmpty {
                val wait = if (res.retryAfter > 0) res.retryAfter else 30
                if (wait >= 60 && wait % 60 == 0) "Spotify is busy. Wait ${wait / 60} min and try again."
                else if (wait > 60) "Spotify is busy. Wait ${wait / 60} min ${wait % 60} s and try again."
                else "Spotify is busy. Wait $wait seconds and try again."
            }
            0 -> raw.ifEmpty { "Couldn't reach Spotify. Check your connection." }
            401 -> raw.ifEmpty { "Spotify session expired. Sign in again." }
            403 -> raw.ifEmpty { "Spotify refused this request for your account." }
            404 -> raw.ifEmpty { "Spotify could not find this item." }
            else -> raw.ifEmpty { fallback }
        }
    }

    fun api(method: String, path: String, body: String = ""): ApiResult {
        val t0 = SystemClock.elapsedRealtime()
        val res = Core.api(method, path, body)
        val ms = SystemClock.elapsedRealtime() - t0
        val shortPath = path.take(120)
        SpyLogger.event("NET", "api method=$method path=$shortPath status=${res.status} ok=${res.ok} ms=$ms reqBytes=${body.length}")
        if (!res.ok) {
            val detail = res.error?.take(600).orEmpty()
            if (res.status >= 500 || res.status == 0 || res.status == 429) SpyLogger.error("NET", "api_failed method=$method path=$shortPath status=${res.status} retryAfter=${res.retryAfter} ms=$ms error=$detail")
            else SpyLogger.warn("NET", "api_error method=$method path=$shortPath status=${res.status} ms=$ms error=$detail")
        }
        if (ms >= 800L) SpyLogger.slow("net", "api", ms, "method=$method path=$shortPath status=${res.status}")
        // The Rust core may have refreshed the access token; mirror it into encrypted storage.
        syncSessionToStore()
        if (!res.ok && res.status == 401 && AppState.signedIn && !hasCoreTokens()) expireLocalSession()
        return res
    }

    private fun hasCoreTokens(): Boolean {
        val st = Core.tokenStatus()
        return st.optBoolean("active", false) || st.optBoolean("hasAccess", false) || st.optBoolean("hasRefresh", false)
    }

    /** Spotify rejected the refresh token: drop the dead session and tell the UI to sign out. */
    private fun expireLocalSession() {
        if (sessionExpiryNotified) return
        sessionExpiryNotified = true
        SpyLogger.warn("SESSION", "expired_local_session_cleared")
        Core.clearTokens()
        synchronized(tokenLock) {
            signedOut = true
            savedTokenStamp = ""
            savedTokenSeq = -1L
            app.tokenStore.clear()
        }
        main.post {
            AppState.signedIn = false
            AppState.profileName = ""
            // Also stop the player and foreground service when no activity is alive.
            runCatching { app.controller.resetForSession() }
            AppState.notifyChanged()
            app.onSessionExpired?.invoke()
        }
    }

    fun bg(block: () -> Unit) {
        io.execute { runCatching(block).onFailure { Log.w(TAG, "background task failed", it); SpyLogger.error("REPO", "bg task failed", it) } }
    }

    fun <T> bgResult(block: () -> T, then: (Result<T>) -> Unit) {
        io.execute {
            val t0 = SystemClock.elapsedRealtime()
            val result = runCatching(block)
            val ms = SystemClock.elapsedRealtime() - t0
            result.exceptionOrNull()?.let { SpyLogger.error("REPO", "bgResult failed ms=$ms", it) }
            if (ms >= 3000L) SpyLogger.slow("repo", "bgResult", ms)
            main.post { then(result) }
        }
    }

    /** Lyrics fetch and translation run apart from catalog calls, so a slow translation never stalls screens. */
    private fun <T> lyricsResult(block: () -> T, then: (Result<T>) -> Unit) {
        lyricsIo.execute {
            val result = runCatching(block)
            result.exceptionOrNull()?.let { SpyLogger.error("LYRICS", "lyrics task failed", it) }
            main.post { then(result) }
        }
    }

    /** Player snapshots and controls use their own thread, so a slow catalog load never delays them. */
    private fun <T> playerResult(block: () -> T, then: (Result<T>) -> Unit) {
        playerIo.execute {
            val result = runCatching(block)
            result.exceptionOrNull()?.let { SpyLogger.error("PLAYER", "player task failed", it) }
            main.post { then(result) }
        }
    }

    private fun get(path: String): ApiResult = api("GET", path)

    /** Offline mode keeps only songs saved on this phone. */
    private fun offlineTracks(list: List<Track>): List<Track> {
        if (!AppState.settings.offlineMode) return list
        val saved = store.downloadIds
        return list.filter { it.id in saved }
    }

    private fun offlineOn(): Boolean = AppState.settings.offlineMode
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    // ---- Home with a small on-disk cache for instant startup ----

    private fun fetchHome(): HomeData {
        val recentRes = get("/me/player/recently-played?limit=12")
        val topRes = get("/me/top/tracks?limit=12&time_range=short_term")
        val plRes = get("/me/playlists?limit=20")
        val recent = Json.parseTrackList(recentRes.asObject()?.optJSONArray("items"))
        val top = Json.parseTrackList(topRes.asObject()?.optJSONArray("items"))
        val playlists = ArrayList<Playlist>()
        plRes.asObject()?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) Json.parsePlaylist(arr.optJSONObject(i))?.let { playlists.add(it) }
        }
        val failed = listOf(recentRes, topRes, plRes).filter { !it.ok }
        if (failed.size == 3 && recent.isEmpty() && top.isEmpty() && playlists.isEmpty()) {
            throw IllegalStateException(apiError(failed[0], "Couldn't reach Spotify."))
        }
        val warning = failed.firstOrNull()?.let { "Some music didn't load. " + apiError(it, "Couldn't reach Spotify.") }
        if (offlineOn()) {
            return HomeData(recent = offlineTracks(recent), topTracks = offlineTracks(top), playlists = emptyList(), warning = warning)
        }
        return HomeData(recent = recent, topTracks = top, playlists = playlists, warning = warning)
    }

    private fun trackCacheJson(t: Track): JSONObject = JSONObject()
        .put("id", t.id).put("uri", t.uri).put("title", t.title).put("artist", t.artist)
        .put("artistId", t.artistId).put("album", t.album).put("albumId", t.albumId)
        .put("artUrl", t.artUrl).put("durationMs", t.durationMs).put("explicit", t.explicit)

    private fun trackFromCache(o: JSONObject): Track? {
        val title = o.optString("title")
        if (title.isEmpty()) return null
        return Track(
            id = o.optString("id"), uri = o.optString("uri"), title = title,
            artist = o.optString("artist").ifEmpty { "Unknown artist" },
            artistId = o.optString("artistId"), album = o.optString("album"),
            albumId = o.optString("albumId"), artUrl = o.optString("artUrl"),
            durationMs = o.optLong("durationMs"), explicit = o.optBoolean("explicit")
        )
    }

    private fun playlistCacheJson(p: Playlist): JSONObject = JSONObject()
        .put("id", p.id).put("uri", p.uri).put("name", p.name).put("owner", p.owner)
        .put("artUrl", p.artUrl).put("trackCount", p.trackCount).put("description", p.description)

    private fun playlistFromCache(o: JSONObject): Playlist? {
        val name = o.optString("name")
        if (name.isEmpty()) return null
        return Playlist(
            id = o.optString("id"), uri = o.optString("uri"), name = name,
            owner = o.optString("owner"), artUrl = o.optString("artUrl"),
            trackCount = o.optInt("trackCount"), description = o.optString("description")
        )
    }

    private fun saveHomeCache(data: HomeData) {
        if (!::app.isInitialized) return
        runCatching {
            val root = JSONObject()
            root.put("recent", JSONArray().apply { data.recent.forEach { put(trackCacheJson(it)) } })
            root.put("top", JSONArray().apply { data.topTracks.forEach { put(trackCacheJson(it)) } })
            root.put("playlists", JSONArray().apply { data.playlists.forEach { put(playlistCacheJson(it)) } })
            val text = root.toString()
            if (text.length > 400_000) return
            val file = store.homeCacheFile()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            }
        }
    }

    /**
     * Clears recently played and recent searches on this phone. Spotify's own
     * account history is not deleted; the Recently played section stays hidden
     * locally until a new song plays. Downloads and Wrapped are untouched.
     */
    fun clearListeningHistory() {
        clearHomeCache()
        if (::app.isInitialized) {
            store.recentSearches = emptyList()
            store.historyCleared = true
        }
    }

    /** Last loaded Home (art, recently played, playlists) saved on disk, or null. */
    fun cachedHome(): HomeData? {
        if (!::app.isInitialized) return null
        return runCatching {
            val file = store.homeCacheFile()
            if (!file.exists() || file.length() <= 0 || file.length() > 500_000) return null
            val root = JSONObject(file.readText())
            fun tracks(key: String): List<Track> {
                val arr = root.optJSONArray(key) ?: return emptyList()
                val out = ArrayList<Track>()
                for (i in 0 until arr.length()) trackFromCache(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
                return out
            }
            fun playlists(): List<Playlist> {
                val arr = root.optJSONArray("playlists") ?: return emptyList()
                val out = ArrayList<Playlist>()
                for (i in 0 until arr.length()) playlistFromCache(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
                return out
            }
            // An empty account still has a valid cached Home (written only after a successful load).
            HomeData(recent = tracks("recent"), topTracks = tracks("top"), playlists = playlists())
        }.getOrNull()
    }

    private fun clearHomeCache() {
        synchronized(homeFetchLock) {
            homeEpoch++
            lastHomeResult = null
            lastHomeAt = 0L
            homeWaiters.clear()
            // Delete under the same lock as cache writes so a new-epoch fetch cannot be
            // saved between the epoch bump and the delete.
            if (::app.isInitialized) runCatching { store.homeCacheFile().delete() }
        }
    }

    /**
     * The single Home request owner. Splash prefetch and on-demand refresh share one
     * in-flight request and its waiters, so Home never fetches twice at the same time.
     * `reuseRecent` lets the splash prefetch hand its fresh result to Home without a
     * second request when the prefetch finished just before Home joined. Callbacks run
     * on the main thread.
     */
    private fun requestHome(onResult: ((Result<HomeData>) -> Unit)?, reuseRecent: Boolean) {
        if (!AppState.signedIn) {
            onResult?.let { cb -> main.post { cb(Result.failure(IllegalStateException("Sign in with Spotify to load Home."))) } }
            return
        }
        var reused: Result<HomeData>? = null
        val epoch: Int
        synchronized(homeFetchLock) {
            epoch = homeEpoch
            if (reuseRecent) {
                val last = lastHomeResult
                if (homeFetchingEpoch != epoch && last != null && SystemClock.elapsedRealtime() - lastHomeAt < 15_000L) reused = last
            }
            if (reused == null) {
                homeWaiters.add(HomeRequest(onResult))
                if (homeFetchingEpoch == epoch) return
                homeFetchingEpoch = epoch
            }
        }
        val done = reused
        if (done != null) {
            onResult?.let { cb -> main.post { cb(done) } }
            return
        }
        bg {
            val t0 = SystemClock.elapsedRealtime()
            val res = runCatching { fetchHome() }
            val ms = SystemClock.elapsedRealtime() - t0
            res.exceptionOrNull()?.let { SpyLogger.error("HOME", "load_failed ms=$ms", it) }
            SpyLogger.event("HOME", "load ok=${res.isSuccess} ms=$ms")
            if (ms >= 2500L) SpyLogger.slow("home", "load", ms)
            val waiters = synchronized(homeFetchLock) {
                if (homeEpoch != epoch) {
                    // Signed out or cache cleared while fetching: drop this result and its waiters.
                    emptyList()
                } else {
                    if (res.isSuccess) saveHomeCache(res.getOrThrow())
                    lastHomeResult = res
                    lastHomeAt = SystemClock.elapsedRealtime()
                    if (homeFetchingEpoch == epoch) homeFetchingEpoch = -1
                    val copy = homeWaiters.toList()
                    homeWaiters.clear()
                    copy
                }
            }
            main.post { for (w in waiters) w.onResult?.let { cb -> runCatching { cb(res) } } }
        }
    }

    /** Starts or joins the splash Home request; a recent finished prefetch is handed over directly. */
    fun prefetchHome(onDone: ((Result<HomeData>) -> Unit)? = null) = requestHome(onDone, true)

    fun loadHome(cb: (Result<HomeData>) -> Unit) = requestHome(cb, false)

    /** Fresh Home fetched during this start (for example by the splash), or null. */
    fun recentHome(): HomeData? = synchronized(homeFetchLock) {
        val epoch = homeEpoch
        val last = lastHomeResult
        if (homeFetchingEpoch != epoch && last != null && SystemClock.elapsedRealtime() - lastHomeAt < 15_000L) last.getOrNull() else null
    }

    fun search(query: String, cb: (Result<SearchResults>) -> Unit) = bgResult({
        val res = get("/search?q=${enc(query)}&type=track,artist,album,playlist&limit=12")
        if (!res.ok) throw IllegalStateException(apiError(res, "Search failed."))
        val root = res.asObject() ?: throw IllegalStateException("Search failed.")
        val tracks = Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items"))
        val artists = ArrayList<Artist>()
        root.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) Json.parseArtist(arr.optJSONObject(i))?.let { artists.add(it) }
        }
        val albums = ArrayList<Album>()
        root.optJSONObject("albums")?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) Json.parseAlbum(arr.optJSONObject(i))?.let { albums.add(it) }
        }
        val playlists = ArrayList<Playlist>()
        root.optJSONObject("playlists")?.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) Json.parsePlaylist(arr.optJSONObject(i))?.let { playlists.add(it) }
        }
        if (offlineOn()) SearchResults(tracks = offlineTracks(tracks)) else SearchResults(tracks, artists, albums, playlists)
    }, cb)

    fun loadLibrary(kind: String, cb: (Result<LibraryData>) -> Unit) = bgResult({
        if (offlineOn() && kind != "downloads") return@bgResult LibraryData(kind, tracks = store.downloadedTracks())
        when (kind) {
            "downloads" -> LibraryData(kind, tracks = store.downloadedTracks().map { t ->
                if (t.downloadBytes > 0L) t else t.copy(downloadBytes = Core.downloadSize(t.uri).optLong("bytes", 0L))
            })
            "liked" -> {
                val res = get("/me/tracks?limit=50")
                if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't load your library."))
                LibraryData(kind, tracks = offlineTracks(Json.parseTrackList(res.asObject()?.optJSONArray("items"))))
            }
            "albums" -> {
                val res = get("/me/albums?limit=50")
                if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't load your library."))
                val out = ArrayList<Album>()
                res.asObject()?.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parseAlbum(arr.optJSONObject(i)?.optJSONObject("album"))?.let { out.add(it) }
                }
                LibraryData(kind, albums = out)
            }
            "artists" -> {
                val res = get("/me/following?type=artist&limit=50")
                if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't load your library."))
                val out = ArrayList<Artist>()
                res.asObject()?.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parseArtist(arr.optJSONObject(i))?.let { out.add(it) }
                }
                LibraryData(kind, artists = out)
            }
            else -> {
                val res = get("/me/playlists?limit=50")
                if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't load your library."))
                val out = ArrayList<Playlist>()
                res.asObject()?.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parsePlaylist(arr.optJSONObject(i))?.let { out.add(it) }
                }
                LibraryData("playlists", playlists = out)
            }
        }
    }, cb)

    private fun parseLocalTracks(res: JSONObject): List<Track> {
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Couldn't read local music."))
        val out = ArrayList<Track>()
        res.optJSONArray("tracks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uri = o.optString("uri")
                val title = o.optString("title")
                if (uri.isEmpty() || title.isEmpty()) continue
                out.add(
                    Track(
                        id = o.optString("id").ifEmpty { uri },
                        uri = uri,
                        title = title,
                        artist = o.optString("artist").ifEmpty { "Unknown artist" },
                        artistId = "",
                        album = o.optString("album"),
                        albumId = "",
                        artUrl = "",
                        durationMs = o.optLong("durationMs", 0L),
                        explicit = false
                    )
                )
            }
        }
        return out
    }

    /** Local audio files imported into this phone's app folder. No network call. */
    fun loadLocalTracks(cb: (Result<List<Track>>) -> Unit) = bgResult({
        parseLocalTracks(Core.localTracks())
    }, cb)

    /** Rescans the app's local music folder and returns the registered tracks. */
    fun scanLocalMusic(folder: String, cb: (Result<List<Track>>) -> Unit) = bgResult({
        parseLocalTracks(Core.localScan(folder))
    }, cb)

    fun loadDetail(kind: String, id: String, cb: (Result<DetailData>) -> Unit) = bgResult({
        when (kind) {
            "playlist" -> {
                val res = get("/playlists/$id?limit=100")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(apiError(res, "Couldn't load this playlist."))
                val pl = Json.parsePlaylist(root) ?: throw IllegalStateException("Couldn't load this playlist.")
                val tracks = offlineTracks(Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items")))
                DetailData(kind, id, pl.uri, pl.name, "Playlist · ${pl.owner.ifEmpty { "Spotify" }} · ${tracks.size} songs", pl.artUrl, pl.description, pl.colorHex, tracks = tracks)
            }
            "album" -> {
                val res = get("/albums/$id?market=from_token")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(apiError(res, "Couldn't load this album."))
                val al = Json.parseAlbum(root) ?: throw IllegalStateException("Couldn't load this album.")
                val tracks = offlineTracks(Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items")))
                    .map { it.copy(album = al.name, albumId = al.id, artUrl = it.artUrl.ifEmpty { al.artUrl }, colorHex = it.colorHex ?: al.colorHex) }
                val year = al.releaseDate.take(4)
                DetailData(kind, id, al.uri, al.name, "Album · ${al.artist}${if (year.isNotEmpty()) " · $year" else ""}", al.artUrl, "", al.colorHex, tracks = tracks)
            }
            "artist" -> {
                val res = get("/artists/$id")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(apiError(res, "Couldn't load this artist."))
                val ar = Json.parseArtist(root) ?: throw IllegalStateException("Couldn't load this artist.")
                val topRes = get("/artists/$id/top-tracks?market=from_token")
                val tracks = ArrayList<Track>()
                topRes.asObject()?.optJSONArray("tracks")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parseTrack(arr.optJSONObject(i))?.let { tracks.add(it) }
                }
                val albumsRes = get("/artists/$id/albums?include_groups=album,single&limit=20&market=from_token")
                val albums = ArrayList<Album>()
                albumsRes.asObject()?.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parseAlbum(arr.optJSONObject(i))?.let { albums.add(it) }
                }
                val failed = listOf(topRes, albumsRes).firstOrNull { !it.ok }
                val warning = failed?.let { "Some music didn't load. " + apiError(it, "Couldn't reach Spotify.") }
                val followers = if (ar.followers > 0) " · ${"%,d".format(ar.followers)} listeners" else ""
                if (offlineOn()) DetailData(kind, id, ar.uri, ar.name, "Artist$followers", ar.artUrl, ar.genres.joinToString(" · "), ar.colorHex, tracks = offlineTracks(tracks), albums = emptyList(), warning = warning)
                else DetailData(kind, id, ar.uri, ar.name, "Artist$followers", ar.artUrl, ar.genres.joinToString(" · "), ar.colorHex, tracks = tracks, albums = albums, warning = warning)
            }
            else -> throw IllegalStateException("Unknown item")
        }
    }, cb)

    // ---- Playlist editing (create, add, remove, reorder) ----

    fun createPlaylist(name: String, description: String, cb: (Result<Playlist>) -> Unit) = bgResult({
        val body = JSONObject().put("name", name.trim()).put("description", description.trim()).toString()
        val res = api("POST", "/me/playlists", body)
        val root = res.asObject()
        if (!res.ok || root == null) throw IllegalStateException(apiError(res, "Couldn't create the playlist."))
        val uri = root.optString("uri")
        val id = root.optString("id").ifEmpty { uri.removePrefix("spotify:playlist:") }
        if (id.isEmpty()) throw IllegalStateException("Couldn't create the playlist.")
        Playlist(
            id = id, uri = uri.ifEmpty { "spotify:playlist:$id" },
            name = root.optString("name").ifEmpty { name.trim() },
            owner = AppState.profileName, description = root.optString("description"),
            artUrl = "", trackCount = 0
        )
    }, cb)

    fun addToPlaylist(playlistId: String, track: Track, cb: (Result<Unit>) -> Unit) = bgResult({
        if (!track.uri.startsWith("spotify:track:")) throw IllegalStateException("This song cannot be added to a playlist.")
        val body = JSONObject().put("uri", track.uri).toString()
        val res = api("POST", "/playlists/$playlistId/tracks", body)
        if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't add this song to the playlist."))
    }, cb)

    fun removeFromPlaylist(playlistId: String, track: Track, cb: (Result<Unit>) -> Unit) = bgResult({
        val path = if (track.uid.isNotEmpty()) {
            "/playlists/$playlistId/tracks?uid=${enc(track.uid)}"
        } else {
            "/playlists/$playlistId/tracks?uri=${enc(track.uri)}"
        }
        val res = api("DELETE", path)
        if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't remove this song from the playlist."))
    }, cb)

    /** Moves a playlist row to its new final position (0-based). Needs the row `uid`. */
    fun reorderPlaylistTrack(playlistId: String, uid: String, to: Int, cb: (Result<Unit>) -> Unit) = bgResult({
        if (uid.isEmpty()) throw IllegalStateException("This playlist row cannot be moved. Refresh and try again.")
        val body = JSONObject().put("uid", uid).put("to", to.coerceAtLeast(0)).toString()
        val res = api("PUT", "/playlists/$playlistId/tracks/reorder", body)
        if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't move this song in the playlist."))
    }, cb)

    // ---- On-device playback (native Rust engine) ----

    private fun trackJson(t: Track): JSONObject = JSONObject()
        .put("id", t.id).put("uri", t.uri).put("title", t.title)
        .put("artist", t.artist).put("artistId", t.artistId)
        .put("album", t.album).put("albumId", t.albumId)
        .put("artUrl", t.artUrl).put("durationMs", t.durationMs)
        .put("explicit", t.explicit)
        .also { o -> if (t.colorHex != null) o.put("colorHex", t.colorHex) }

    fun playerSnapshot(cb: (Result<PlayerSnapshot>) -> Unit) = playerResult({
        val res = Core.playerState()
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Couldn't read the player."))
        if (!res.optBoolean("active", false)) {
            return@playerResult PlayerSnapshot(PlaybackState(), emptyList())
        }
        val repeat = res.optString("repeat", "off").let { if (it == "context" || it == "track") it else "off" }
        val state = PlaybackState(
            isPlaying = res.optBoolean("isPlaying", false),
            track = Json.parseEngineTrack(res.optJSONObject("track")),
            deviceId = "this_phone",
            deviceName = "This phone",
            progressMs = res.optLong("positionMs", 0L),
            volume = res.optDouble("volume", 0.8).toFloat().coerceIn(0f, 1f),
            bpm = res.optDouble("bpm", 0.0).toFloat(),
            bass = res.optDouble("bass", 0.0).toFloat().coerceIn(0f, 1f),
            mid = res.optDouble("mid", 0.0).toFloat().coerceIn(0f, 1f),
            treble = res.optDouble("treble", 0.0).toFloat().coerceIn(0f, 1f),
            beatPhaseMs = res.optDouble("beatPhaseMs", 0.0).toFloat().let { if (it.isFinite()) it else 0f },
            shuffle = res.optBoolean("shuffle", false),
            repeatMode = repeat,
            contextUri = res.optString("contextUri").takeIf { it.startsWith("spotify:") },
            audioLoading = res.optBoolean("audioLoading", false),
            audioBackend = res.optString("audioBackend", ""),
            formatLabel = res.optString("formatLabel", ""),
            playbackGeneration = res.optLong("playbackGeneration", 0L)
        )
        val upcoming = ArrayList<Track>()
        res.optJSONArray("upcoming")?.let { arr ->
            for (i in 0 until arr.length()) {
                Json.parseEngineTrack(arr.optJSONObject(i))?.let { upcoming.add(it) }
            }
        }
        val error = if (res.isNull("error")) null else res.optString("error").takeIf { it.isNotEmpty() }
        val retryAfter = res.optLong("retryAfterSecs", 0L).coerceAtLeast(0L).let { if (it > 0) it else 0L }
        PlayerSnapshot(
            state = state,
            queue = upcoming,
            error = error,
            errorSerial = res.optLong("errorSerial", 0L),
            endSerial = res.optLong("emptyNextSerial", 0L),
            finishedSerial = res.optLong("finishedSerial", 0L),
            queueEndSerial = res.optLong("queueEndSerial", 0L),
            autoAdvance = res.optBoolean("autoAdvance", true),
            retryAfterSecs = retryAfter
        )
    }, cb)

    fun playContext(tracks: List<Track>, start: Int, label: String, contextUri: String?, cb: (Result<Unit>) -> Unit) = playerResult({
        val arr = JSONArray()
        tracks.forEach { arr.put(trackJson(it)) }
        val uri = contextUri?.takeIf { it.startsWith("spotify:") } ?: ""
        val res = Core.playerPlayContext(arr.toString(), start, label, uri)
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Couldn't play this song."))
    }, cb)

    private fun playerCommand(call: () -> JSONObject, cb: ((Result<Unit>) -> Unit)? = null) = playerResult({
        val res = call()
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Playback command failed."))
    }, { result -> cb?.invoke(result) })

    fun playerSetPaused(paused: Boolean, cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerSetPaused(paused) }, cb)
    fun playerNext(cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerNext() }, cb)
    fun playerPrevious(cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerPrevious() }, cb)
    fun playerSeek(positionMs: Long, cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerSeek(positionMs.coerceAtLeast(0)) }, cb)
    fun playerSetVolume(volume: Float, cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerSetVolume(volume.coerceIn(0f, 1f)) }, cb)
    fun playerSetShuffle(on: Boolean, cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerSetShuffle(on) }, cb)
    fun playerSetRepeat(mode: String, cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerSetRepeat(mode) }, cb)
    fun playerSetNormalize(on: Boolean, cb: ((Result<Unit>) -> Unit)? = null) = playerCommand({ Core.playerSetNormalize(on) }, cb)
    fun playerMoveUpcoming(from: Int, to: Int, cb: ((Result<Unit>) -> Unit)? = null) =
        playerCommand({ Core.playerMoveUpcoming(from, to) }, cb)

    fun playerClearUpcoming(cb: ((Result<Unit>) -> Unit)? = null) =
        playerCommand({ Core.playerClearUpcoming() }, cb)

    fun playerRemoveUpcoming(index: Int, cb: ((Result<Unit>) -> Unit)? = null) =
        playerCommand({ Core.playerRemoveUpcoming(index) }, cb)

    fun playerUndoUpcoming(cb: ((Result<Unit>) -> Unit)? = null) =
        playerCommand({ Core.playerUndoUpcoming() }, cb)

    /**
     * Restores the last playing song, its queue and position paused on app open.
     * Runs once when the setting is on; no timer and no network request of its own.
     */
    fun restoreResume(tracks: List<Track>, index: Int, label: String, contextUri: String?, positionMs: Long, cb: (Boolean) -> Unit) = playerResult({
        val arr = JSONArray()
        tracks.forEach { arr.put(trackJson(it)) }
        val uri = contextUri?.takeIf { it.startsWith("spotify:") } ?: ""
        val res = Core.playerPlayContext(arr.toString(), index, label, uri)
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Couldn't restore playback."))
        Core.playerSetPaused(true)
        if (positionMs > 0L) Core.playerSeek(positionMs.coerceAtLeast(0L))
    }, { result -> cb(result.isSuccess) })

    // ---- Likes ----

    private val likedMemory = HashMap<String, Boolean>()

    private fun rememberLiked(id: String, value: Boolean) {
        if (likedMemory.size > 512) likedMemory.clear()
        likedMemory[id] = value
    }

    fun liked(track: Track): Boolean = likedMemory[track.id] ?: (track.id in store.likedIds)

    fun refreshLiked(track: Track, cb: ((Boolean) -> Unit)? = null) {
        bg {
            val res = get("/me/tracks/contains?ids=${enc(track.id)}")
            val arr = res.data as? JSONArray
            if (res.ok && arr != null && arr.length() > 0) {
                val v = arr.optBoolean(0, false)
                rememberLiked(track.id, v)
                val ids = store.likedIds
                if (v) ids.add(track.id) else ids.remove(track.id)
                store.likedIds = ids
                main.post { cb?.invoke(v) }
            }
        }
    }

    fun toggleLike(track: Track, cb: (Result<Boolean>) -> Unit) = bgResult({
        val next = !liked(track)
        val res = api(if (next) "PUT" else "DELETE", "/me/tracks?ids=${enc(track.id)}")
        if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't update Liked Songs."))
        rememberLiked(track.id, next)
        val ids = store.likedIds
        if (next) ids.add(track.id) else ids.remove(track.id)
        store.likedIds = ids
        next
    }, cb)

    private fun saveArt(bytes: ByteArray, file: File, maxDim: Int) {
        val scaled = runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                bytes
            } else {
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxDim && bounds.outHeight / (sample * 2) >= maxDim) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@runCatching bytes
                val longest = maxOf(bmp.width, bmp.height)
                val out = if (longest > maxDim) {
                    val scale = maxDim.toFloat() / longest
                    android.graphics.Bitmap.createScaledBitmap(
                        bmp,
                        (bmp.width * scale).toInt().coerceAtLeast(1),
                        (bmp.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else bmp
                val bo = java.io.ByteArrayOutputStream()
                out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, bo)
                if (out !== bmp) out.recycle()
                bmp.recycle()
                bo.toByteArray()
            }
        }.getOrDefault(bytes)
        runCatching { file.writeBytes(scaled) }
    }

    // ---- Lyrics ----

    /** Network lookup; a failed lookup carries a clean, readable reason instead of a URL. */
    private fun networkLyrics(track: Track): Lyrics {
        val artist = track.artist.substringBefore(",").trim()
        val t0 = SystemClock.elapsedRealtime()
        val res = Core.lyrics(artist, track.title, track.album, track.durationMs)
        val ms = SystemClock.elapsedRealtime() - t0
        if (!res.optBoolean("ok", false)) {
            val msg = res.optString("error").trim().ifEmpty { "No lyrics found for this song." }
            SpyLogger.warn("LYRICS", "fetch_failed track=${track.title.take(80)} artist=${artist.take(60)} ms=$ms error=${msg.take(200)}")
            if (ms >= 1500L) SpyLogger.slow("lyrics", "fetch", ms, "ok=false")
            return Lyrics(error = msg)
        }
        val src = res.optString("source")
        SpyLogger.event("LYRICS", "fetch_ok track=${track.title.take(80)} artist=${artist.take(60)} ms=$ms source=${src.take(60)} synced=${res.optString("synced").length} plainLen=${res.optString("plain").length}")
        if (ms >= 1500L) SpyLogger.slow("lyrics", "fetch", ms, "ok=true source=${src.take(60)}")
        val synced = Json.parseLrc(res.optString("synced"))
        val plain = res.optString("plain").lines().map { it.trim() }.filter { it.isNotEmpty() }
        return Lyrics(
            synced = synced,
            plain = plain,
            instrumental = res.optBoolean("instrumental", false),
            source = res.optString("source")
        )
    }

    /** Adds real English translations from the translation service, never invented text. */
    private fun addTranslation(base: Lyrics, translate: Boolean): Lyrics {
        if (!translate || base.instrumental || base.isEmpty || base.error != null) return base
        val texts = ArrayList<String>()
        val targets = ArrayList<Pair<Boolean, Int>>()
        if (base.synced.isNotEmpty()) {
            base.synced.forEachIndexed { i, line ->
                if (line.text.isNotBlank()) {
                    texts.add(line.text)
                    targets.add(true to i)
                }
            }
        } else {
            base.plain.forEachIndexed { i, line ->
                if (line.isNotBlank()) {
                    texts.add(line)
                    targets.add(false to i)
                }
            }
        }
        if (texts.isEmpty()) return base
        val arr = JSONArray()
        texts.forEach { arr.put(it) }
        val res = Core.translateLyrics(arr)
        if (!res.optBoolean("ok", false)) return base
        val language = res.optString("language")
        if (!res.optBoolean("translated", false)) return base.copy(language = language)
        val tr = res.optJSONArray("translations") ?: return base.copy(language = language)
        val synced = base.synced.toMutableList()
        val plainTr = MutableList(base.plain.size) { "" }
        for ((k, target) in targets.withIndex()) {
            val text = tr.optString(k).trim()
            if (text.isEmpty()) continue
            if (target.first) {
                val idx = target.second
                synced[idx] = synced[idx].copy(translation = text)
            } else {
                plainTr[target.second] = text
            }
        }
        return base.copy(synced = synced, plainTranslations = plainTr, language = language)
    }

    fun lyrics(track: Track, translate: Boolean = AppState.settings.translateLyrics, force: Boolean = false, cb: (Lyrics) -> Unit) {
        val token = lyricsSeq.incrementAndGet()
        lyricsResult({
            // A newer track/translation request replaced this queued job: skip the network work.
            if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
            if (force) translationMiss.remove(track.id)
            val translatedKey = track.id + "|tr"
            val cachedBase = lyricCache.get(track.id)
            if (!translate) {
                cachedBase?.let { return@lyricsResult it }
            } else {
                cachedBase?.takeIf { it.hasTranslation }?.let { return@lyricsResult it }
                lyricCache.get(translatedKey)?.let { return@lyricsResult it }
            }
            val saved = store.savedLyrics(track.id)
            if (saved != null) {
                if (!translate || saved.hasTranslation) {
                    lyricCache.put(if (translate) translatedKey else track.id, saved)
                    if (saved.hasTranslation) translationMiss.remove(track.id)
                    return@lyricsResult saved
                }
            }
            if (translate && translationMiss.get(track.id) == true) {
                cachedBase?.let { return@lyricsResult it }
            }
            val base: Lyrics = cachedBase ?: run {
                if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
                val fetched = networkLyrics(track)
                if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
                if (fetched.error != null) return@lyricsResult (saved ?: fetched)
                fetched
            }
            if (base.error != null) return@lyricsResult (saved ?: base)
            if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
            val result = addTranslation(base, translate)
            if (!translate) {
                lyricCache.put(track.id, base)
            } else if (result.hasTranslation) {
                lyricCache.put(track.id, base)
                lyricCache.put(translatedKey, result)
                translationMiss.remove(track.id)
            } else if (result.language.isNotEmpty()) {
                // Translation was checked and none exists (or the song is English): cache the answer.
                lyricCache.put(track.id, result)
                lyricCache.put(translatedKey, result)
            } else {
                // Translation service failed: keep the original lines and remember the miss for a while.
                lyricCache.put(track.id, base)
                translationMiss.put(track.id, true)
            }
            if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
            result
        }, { res -> cb(res.getOrElse { Lyrics(error = "No lyrics found for this song.") }) })
    }

    // ---- Downloads (real decrypted audio plus info, artwork and lyrics) ----

    fun toggleDownload(track: Track, cb: (Result<Boolean>) -> Unit) {
        if (track.id in store.downloadIds) {
            SpyLogger.event("DOWNLOAD", "remove track=${track.title.take(80)}")
            store.removeDownload(track.id)
            Core.removeDownload(track.uri)
            cb(Result.success(false))
            return
        }
        SpyLogger.event("DOWNLOAD", "start track=${track.title.take(80)} artist=${track.artist.take(60)}")
        synchronized(downloadingIds) {
            if (!downloadingIds.add(track.id)) {
                cb(Result.failure(IllegalStateException("This song is already downloading.")))
                return
            }
        }
        val epoch = downloadEpoch
        downloadIo.execute {
            val t0 = SystemClock.elapsedRealtime()
            var pinned = false
            val result = runCatching {
                val audio = Core.downloadTrack(track.uri)
                if (!audio.optBoolean("ok", false)) {
                    throw IllegalStateException(audio.optString("error", "Couldn't download this song."))
                }
                pinned = true
                if (epoch != downloadEpoch) {
                    if (pinned) Core.removeDownload(track.uri)
                    return@runCatching false
                }
                var lyrics: Lyrics? = lyricCache.get(track.id + "|tr") ?: lyricCache.get(track.id)
                if (lyrics != null && !lyrics.hasTranslation && AppState.settings.translateLyrics && lyrics.error == null) {
                    lyrics = addTranslation(lyrics, true)
                }
                if (lyrics == null) {
                    val base = networkLyrics(track)
                    if (base.error == null) lyrics = addTranslation(base, AppState.settings.translateLyrics)
                }
                val artFile = store.artFileFor(track.id)
                if (track.artUrl.isNotEmpty() && !track.artUrl.startsWith("file://")) {
                    ImageLoader.downloadBytes(track.artUrl)?.let { bytes -> saveArt(bytes, artFile, 512) }
                }
                if (epoch != downloadEpoch) {
                    if (pinned) Core.removeDownload(track.uri)
                    return@runCatching false
                }
                val audioBytes = audio.optLong("bytes", 0L).takeIf { it > 0L } ?: Core.downloadSize(track.uri).optLong("bytes", 0L)
                if (!store.saveDownload(track, lyrics, if (artFile.exists()) artFile else null, audioBytes)) {
                    if (pinned) Core.removeDownload(track.uri)
                    throw IllegalStateException("Couldn't save this download. Check free space.")
                }
                val savedLyrics = lyrics
                if (savedLyrics != null && savedLyrics.hasTranslation) {
                    translationMiss.remove(track.id)
                    lyricCache.put(track.id + "|tr", savedLyrics)
                }
                true
            }.onFailure {
                // Never leave pinned audio behind when a later step fails.
                if (pinned) runCatching { Core.removeDownload(track.uri) }
            }
            synchronized(downloadingIds) { downloadingIds.remove(track.id) }
            val ms = SystemClock.elapsedRealtime() - t0
            result.exceptionOrNull()?.let { SpyLogger.error("DOWNLOAD", "failed track=${track.title.take(80)} ms=$ms", it) }
            SpyLogger.event("DOWNLOAD", "done track=${track.title.take(80)} ok=${result.isSuccess} ms=$ms bytes=${result.getOrNull().let { if (it == true) "saved" else "none" }}")
            if (ms >= 8000L) SpyLogger.slow("download", "track", ms, "ok=${result.isSuccess}")
            main.post { cb(result) }
        }
    }

    /** Current or last "Download all" job state. Reads only memory; no work runs here. */
    fun bulkDownloadState(): BulkDownloadState = synchronized(bulkLock) { bulkState }

    /**
     * Starts one "Download all" job that queues every song not on disk yet and
     * skips songs already downloaded. Only one job runs at a time; returns false
     * when another job is still running. Callbacks run on the main thread.
     */
    fun startBulkDownload(
        key: String,
        tracks: List<Track>,
        estBytes: Long,
        onUpdate: (BulkDownloadState) -> Unit,
        onDone: (BulkDownloadState) -> Unit
    ): Boolean {
        val missing = tracks.filter { it.id !in store.downloadIds }
        val start: BulkDownloadState
        synchronized(bulkLock) {
            if (bulkState.running) return false
            start = BulkDownloadState(key = key, running = missing.isNotEmpty(), total = missing.size, bytes = if (missing.isNotEmpty()) estBytes else 0L)
            bulkState = start
        }
        if (missing.isEmpty()) {
            onUpdate(start)
            onDone(start)
            return true
        }
        onUpdate(start)
        var done = 0
        var saved = 0
        var failed = 0
        fun publish(running: Boolean) {
            val st = synchronized(bulkLock) {
                BulkDownloadState(key, running, done, missing.size, saved, failed, estBytes).also { bulkState = it }
            }
            onUpdate(st)
        }
        fun finish() {
            val st = synchronized(bulkLock) {
                BulkDownloadState(key, false, done, missing.size, saved, failed, estBytes).also { bulkState = it }
            }
            onDone(st)
        }
        fun next(i: Int) {
            if (i >= missing.size) {
                finish()
                return
            }
            val t = missing[i]
            if (t.id in store.downloadIds) {
                done++
                saved++
                publish(true)
                next(i + 1)
                return
            }
            toggleDownload(t) { res ->
                done++
                val value = res.getOrNull()
                if (value == true) saved++
                else if (res.isFailure) failed++
                publish(i + 1 < missing.size)
                next(i + 1)
            }
        }
        next(0)
        return true
    }

    /** Removes every saved download, including its pinned audio. */
    fun clearDownloads(cb: (() -> Unit)? = null) {
        SpyLogger.event("DOWNLOAD", "clear_all")
        downloadEpoch++
        downloadIo.execute {
            val tracks = store.downloadedTracks()
            for (t in tracks) Core.removeDownload(t.uri)
            store.clearDownloads()
            cb?.let { main.post(it) }
        }
    }

    /** Clears streamed audio cache, cached artwork and memory lyrics. Downloads are kept. */
    fun clearCache(cb: (Result<Long>) -> Unit) = bgResult({
        val res = Core.clearCache()
        if (!res.optBoolean("ok", true)) throw IllegalStateException(res.optString("error", "Could not clear the cache."))
        val audioFreed = res.optLong("freedBytes", 0L)
        val artFreed = ImageLoader.clearCache()
        lyricCache.evictAll()
        translationMiss.evictAll()
        SpyLogger.event("CACHE", "clear ok=true audioFreed=$audioFreed artFreed=$artFreed spyLogsUntouched=${SpyLogger.files().size} files")
        audioFreed + artFreed
    }, cb)

    // ---- DJ mix and normal shuffle ----

    private fun shuffled(tracks: List<Track>): List<Track> {
        if (tracks.size < 2) return tracks
        val out = tracks.toMutableList()
        val rnd = java.util.Random()
        for (i in out.size - 1 downTo 1) {
            val j = rnd.nextInt(i + 1)
            val tmp = out[i]; out[i] = out[j]; out[j] = tmp
        }
        return out
    }

    fun shuffleOrder(tracks: List<Track>): List<Track> = shuffled(tracks)

    fun buildDjMix(cb: (Result<List<Track>>) -> Unit) = bgResult({
        val pool = LinkedHashMap<String, Track>()
        val recentRes = get("/me/player/recently-played?limit=20")
        val topRes = get("/me/top/tracks?limit=20&time_range=medium_term")
        val likedRes = get("/me/tracks?limit=20")
        Json.parseTrackList(recentRes.asObject()?.optJSONArray("items")).forEach { pool[it.id] = it }
        Json.parseTrackList(topRes.asObject()?.optJSONArray("items")).forEach { pool[it.id] = it }
        Json.parseTrackList(likedRes.asObject()?.optJSONArray("items")).forEach { pool[it.id] = it }
        if (pool.isEmpty()) {
            val failed = listOf(recentRes, topRes, likedRes).firstOrNull { !it.ok }
            if (failed != null) throw IllegalStateException(apiError(failed, "Couldn't reach Spotify."))
            throw IllegalStateException("DJ found no playable tracks.")
        }
        shuffled(pool.values.toList()).take(20)
    }, cb)

    // ---- Login (Spotify device pairing in the browser) ----

    fun loginStart(cb: (Result<JSONObject>) -> Unit) = bgResult({
        val res = Core.loginStart()
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Couldn't start sign in."))
        res
    }, cb)

    fun loginPoll(cb: (Result<JSONObject>) -> Unit) = bgResult({
        val res = Core.loginPoll()
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Couldn't check sign in."))
        res
    }, cb)

    // Token writes go through one lock and a sequence number from the engine,
    // so a late write can never replace a newer rotated pair or survive sign-out.
    // Core calls always happen outside tokenLock (the native rotation callback
    // holds the engine lock while it calls into TokenBridge.persist).
    private val tokenLock = Any()
    @Volatile
    private var savedTokenStamp: String = ""
    @Volatile
    private var savedTokenSeq: Long = -1L
    @Volatile
    private var signedOut: Boolean = true
    @Volatile
    private var sessionExpiryNotified: Boolean = false

    private fun stamp(access: String, refresh: String, expiresAtMs: Long): String =
        "$expiresAtMs|${access.hashCode()}|${refresh.hashCode()}"

    /** Called from TokenBridge on the native refresh thread with rotated tokens. */
    fun persistRotatedTokens(access: String, refresh: String, expiresAtMs: Long, seq: Long) {
        synchronized(tokenLock) {
            if (signedOut) return
            if (seq <= savedTokenSeq) return
            if (app.tokenStore.save(SavedTokens(access, refresh, expiresAtMs))) {
                savedTokenStamp = stamp(access, refresh, expiresAtMs)
                savedTokenSeq = seq
            }
        }
    }

    /** Persists the approved device-login tokens in the encrypted TokenStore. */
    fun saveDeviceSession(access: String, refresh: String, expiresAtMs: Long, username: String): Boolean {
        if (access.isEmpty() && refresh.isEmpty()) return false
        val st = Core.tokenStatus()
        val seq = if (st.optBoolean("active", false)) st.optLong("tokenSeq", 0L) else 0L
        val nextStamp = stamp(access, refresh, expiresAtMs)
        var saved = false
        var accountChanged = false
        synchronized(tokenLock) {
            if (seq < savedTokenSeq) {
                // A newer rotation was already written by the native callback.
                saved = true
            } else {
                accountChanged = savedTokenStamp.isNotEmpty() && savedTokenStamp != nextStamp
                saved = app.tokenStore.save(SavedTokens(access, refresh, expiresAtMs))
                if (saved) {
                    savedTokenStamp = nextStamp
                    savedTokenSeq = seq
                    signedOut = false
                }
            }
        }
        if (!saved) {
            Core.clearTokens()
            return false
        }
        signedOut = false
        sessionExpiryNotified = false
        if (username.isNotBlank()) AppState.profileName = username
        if (accountChanged) clearAccountCaches()
        return true
    }

    /** Saves refreshed or rotated tokens into the encrypted TokenStore when they changed. */
    fun syncSessionToStore() {
        val st = Core.tokenStatus()
        if (!st.optBoolean("active", false)) return
        val access = st.optString("access")
        val refresh = st.optString("refresh")
        val expiresAtMs = st.optLong("expiresAtMs", 0L)
        val seq = st.optLong("tokenSeq", -1L)
        if (access.isEmpty() && refresh.isEmpty()) return
        val next = stamp(access, refresh, expiresAtMs)
        synchronized(tokenLock) {
            if (signedOut) return
            if (seq < savedTokenSeq) return
            if (seq == savedTokenSeq && next == savedTokenStamp) return
            if (app.tokenStore.save(SavedTokens(access, refresh, expiresAtMs))) {
                savedTokenStamp = next
                savedTokenSeq = seq
            }
        }
    }

    fun restoreSession(): Boolean {
        SpyLogger.event("SESSION", "restore_start")
        val saved = app.tokenStore.load() ?: return false
        if (saved.access.isEmpty() && saved.refresh.isEmpty()) return false
        val res = Core.setSession(saved.access, saved.refresh, saved.expiresAtMs, "")
        if (!res.optBoolean("ok", false)) return false
        val st = Core.tokenStatus()
        val seq = if (st.optBoolean("active", false)) st.optLong("tokenSeq", 0L) else 0L
        synchronized(tokenLock) {
            savedTokenStamp = stamp(saved.access, saved.refresh, saved.expiresAtMs)
            savedTokenSeq = seq
            signedOut = false
            sessionExpiryNotified = false
        }
        return true
    }

    private fun clearAccountCaches() {
        store.resumeState = ""
        store.likedIds = HashSet()
        likedMemory.clear()
        lyricCache.evictAll()
        translationMiss.evictAll()
        clearHomeCache()
    }

    fun signOut() {
        SpyLogger.event("SESSION", "signout")
        Core.clearTokens()
        synchronized(tokenLock) {
            signedOut = true
            savedTokenStamp = ""
            savedTokenSeq = -1L
            app.tokenStore.clear()
        }
        sessionExpiryNotified = false
        clearAccountCaches()
    }
}
