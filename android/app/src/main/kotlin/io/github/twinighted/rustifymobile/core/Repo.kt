package io.github.twinighted.rustifymobile.core
import io.github.twinighted.rustifymobile.RustifyApp

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Calendar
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
    val demo: Boolean,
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
    val endSerial: Long = 0L
)

/** Data layer: routes calls to the Rust core (Spotify Web API) or the offline preview catalog. */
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
    private val canvasCache = HashMap<String, String?>()
    private val lyricCache = android.util.LruCache<String, Lyrics>(24)
    private val translationMiss = android.util.LruCache<String, Boolean>(24)
    private val lyricsSeq = java.util.concurrent.atomic.AtomicLong()

    lateinit var app: RustifyApp
    private val store: Store get() = app.store

    /** Demo preview is only possible while signed out. A signed-in session never uses it. */
    val isDemo: Boolean get() = store.demoMode && !AppState.signedIn

    /** Short, user-facing text for a failed Web API call. */
    fun apiError(res: ApiResult, fallback: String = "Couldn't reach Spotify. Check your connection."): String {
        val raw = res.error?.trim().orEmpty()
        return when (res.status) {
            429 -> raw.ifEmpty {
                if (res.retryAfter > 0) "Spotify is busy. Wait ${res.retryAfter} seconds and try again."
                else "Spotify is busy. Try again in a minute."
            }
            0 -> raw.ifEmpty { "Couldn't reach Spotify. Check your connection." }
            401 -> raw.ifEmpty { "Spotify session expired. Sign in again." }
            403 -> raw.ifEmpty { "Spotify refused this request for your account." }
            404 -> raw.ifEmpty { "Spotify could not find this item." }
            else -> raw.ifEmpty { fallback }
        }
    }

    fun api(method: String, path: String, body: String = ""): ApiResult {
        if (isDemo) return DemoCatalog.handle(method, path, body)
        val res = Core.api(method, path, body)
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
        Core.clearTokens()
        synchronized(tokenLock) {
            signedOut = true
            savedTokenStamp = ""
            savedTokenSeq = -1L
            app.tokenStore.clear()
        }
        main.post {
            // Session flags belong to the main thread, like every other UI read.
            store.demoMode = false
            AppState.signedIn = false
            AppState.profileName = ""
            // Also stop the player and foreground service when no activity is alive.
            runCatching { app.controller.resetForSession() }
            AppState.notifyChanged()
            app.onSessionExpired?.invoke()
        }
    }

    fun bg(block: () -> Unit) {
        io.execute { runCatching(block).onFailure { Log.w(TAG, "background task failed", it) } }
    }

    fun <T> bgResult(block: () -> T, then: (Result<T>) -> Unit) {
        io.execute {
            val result = runCatching(block)
            main.post { then(result) }
        }
    }

    /** Lyrics fetch and translation run apart from catalog calls, so a slow translation never stalls screens. */
    private fun <T> lyricsResult(block: () -> T, then: (Result<T>) -> Unit) {
        lyricsIo.execute {
            val result = runCatching(block)
            main.post { then(result) }
        }
    }

    /** Player snapshots and controls use their own thread, so a slow catalog load never delays them. */
    private fun <T> playerResult(block: () -> T, then: (Result<T>) -> Unit) {
        playerIo.execute {
            val result = runCatching(block)
            main.post { then(result) }
        }
    }

    private fun get(path: String): ApiResult = api("GET", path)
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    // ---- Browsing ----

    fun loadHome(cb: (Result<HomeData>) -> Unit) = bgResult({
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
        HomeData(recent = recent, topTracks = top, playlists = playlists, warning = warning)
    }, cb)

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
        SearchResults(tracks, artists, albums, playlists)
    }, cb)

    fun loadLibrary(kind: String, cb: (Result<LibraryData>) -> Unit) = bgResult({
        when (kind) {
            "downloads" -> LibraryData(kind, tracks = store.downloadedTracks().filter { isDemo || !it.demo })
            "liked" -> {
                val res = get("/me/tracks?limit=50")
                if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't load your library."))
                LibraryData(kind, tracks = Json.parseTrackList(res.asObject()?.optJSONArray("items")))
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

    fun loadDetail(kind: String, id: String, cb: (Result<DetailData>) -> Unit) = bgResult({
        when (kind) {
            "playlist" -> {
                val res = get("/playlists/$id?limit=100")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(apiError(res, "Couldn't load this playlist."))
                val pl = Json.parsePlaylist(root) ?: throw IllegalStateException("Couldn't load this playlist.")
                val tracks = Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items"))
                DetailData(kind, id, pl.uri, pl.name, "Playlist · ${pl.owner.ifEmpty { "Spotify" }} · ${tracks.size} songs", pl.artUrl, pl.description, pl.colorHex, pl.demo, tracks = tracks)
            }
            "album" -> {
                val res = get("/albums/$id?market=from_token")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(apiError(res, "Couldn't load this album."))
                val al = Json.parseAlbum(root) ?: throw IllegalStateException("Couldn't load this album.")
                val tracks = Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items"))
                    .map { it.copy(album = al.name, albumId = al.id, artUrl = it.artUrl.ifEmpty { al.artUrl }, colorHex = it.colorHex ?: al.colorHex) }
                val year = al.releaseDate.take(4)
                DetailData(kind, id, al.uri, al.name, "Album · ${al.artist}${if (year.isNotEmpty()) " · $year" else ""}", al.artUrl, "", al.colorHex, al.demo, tracks = tracks)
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
                DetailData(kind, id, ar.uri, ar.name, "Artist$followers", ar.artUrl, ar.genres.joinToString(" · "), ar.colorHex, ar.demo, tracks = tracks, albums = albums, warning = warning)
            }
            else -> throw IllegalStateException("Unknown item")
        }
    }, cb)

    // ---- On-device playback (native Rust engine) ----

    private fun trackJson(t: Track): JSONObject {
        val o = JSONObject()
            .put("id", t.id).put("uri", t.uri).put("title", t.title)
            .put("artist", t.artist).put("artistId", t.artistId)
            .put("album", t.album).put("albumId", t.albumId)
            .put("artUrl", t.artUrl).put("durationMs", t.durationMs)
            .put("explicit", t.explicit).put("demo", t.demo)
        if (t.colorHex != null) o.put("colorHex", t.colorHex)
        if (t.canvasUrl != null) o.put("canvasUrl", t.canvasUrl)
        return o
    }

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
            shuffle = res.optBoolean("shuffle", false),
            repeatMode = repeat,
            contextUri = res.optString("contextUri").takeIf { it.startsWith("spotify:") },
            demo = false
        )
        val upcoming = ArrayList<Track>()
        res.optJSONArray("upcoming")?.let { arr ->
            for (i in 0 until arr.length()) {
                Json.parseEngineTrack(arr.optJSONObject(i))?.let { upcoming.add(it) }
            }
        }
        val error = if (res.isNull("error")) null else res.optString("error").takeIf { it.isNotEmpty() }
        PlayerSnapshot(state, upcoming, error, res.optLong("errorSerial", 0L), res.optLong("emptyNextSerial", 0L))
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

    /** Looks up the real Canvas loop URL for a track; results are cached per track. */
    fun canvasUrl(track: Track, cb: (String?) -> Unit) = bgResult({
        if (track.demo || !track.uri.startsWith("spotify:track:")) {
            null
        } else {
            synchronized(canvasCache) {
                if (canvasCache.containsKey(track.id)) return@bgResult canvasCache[track.id]
            }
            val res = Core.canvasUrl(track.uri)
            if (!res.optBoolean("ok", false)) {
                // Do not cache failures: a later attempt in the same session can retry.
                throw IllegalStateException(res.optString("error", "Canvas lookup failed."))
            }
            val url = res.optString("url").takeIf { it.startsWith("https://") }
            synchronized(canvasCache) {
                if (canvasCache.size > 256) canvasCache.clear()
                canvasCache[track.id] = url
            }
            url
        }
    }, { result -> cb(result.getOrNull()) })

    // ---- Likes ----

    private val likedMemory = HashMap<String, Boolean>()

    private fun rememberLiked(id: String, value: Boolean) {
        if (likedMemory.size > 512) likedMemory.clear()
        likedMemory[id] = value
    }

    fun liked(track: Track): Boolean = likedMemory[track.id]
        ?: (if (track.demo) track.id in store.demoLikedIds else track.id in store.likedIds)

    fun refreshLiked(track: Track, cb: ((Boolean) -> Unit)? = null) {
        if (isDemo || track.demo) {
            val v = track.id in store.demoLikedIds
            rememberLiked(track.id, v)
            DemoCatalog.likedIds = store.demoLikedIds
            cb?.invoke(v)
            return
        }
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
        val now = liked(track)
        val next = !now
        if (isDemo || track.demo) {
            val ids = store.demoLikedIds
            if (next) ids.add(track.id) else ids.remove(track.id)
            store.demoLikedIds = ids
            DemoCatalog.likedIds = ids
            rememberLiked(track.id, next)
            next
        } else {
            val res = api(if (next) "PUT" else "DELETE", "/me/tracks?ids=${enc(track.id)}")
            if (!res.ok) throw IllegalStateException(apiError(res, "Couldn't update Liked Songs."))
            rememberLiked(track.id, next)
            val ids = store.likedIds
            if (next) ids.add(track.id) else ids.remove(track.id)
            store.likedIds = ids
            next
        }
    }, cb)

    private fun saveArt(bytes: ByteArray, file: java.io.File, maxDim: Int) {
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

    private fun networkLyrics(track: Track): Lyrics? {
        val artist = track.artist.substringBefore(",").trim()
        val res = Core.lyrics(artist, track.title, track.album, track.durationMs)
        if (!res.optBoolean("ok", false)) return null
        val synced = Json.parseLrc(res.optString("synced"))
        val plain = res.optString("plain").lines().map { it.trim() }.filter { it.isNotEmpty() }
        return Lyrics(synced = synced, plain = plain, instrumental = res.optBoolean("instrumental", false))
    }

    /** Adds real English translations from the translation service, never invented text. */
    private fun addTranslation(base: Lyrics, translate: Boolean): Lyrics {
        if (!translate || base.instrumental || base.isEmpty) return base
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
            val base: Lyrics = when {
                track.demo -> DemoCatalog.lyricsFor(track)
                cachedBase != null -> cachedBase
                else -> {
                    if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
                    val fetched = networkLyrics(track)
                    if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
                    fetched ?: return@lyricsResult (saved ?: Lyrics(error = "Lyrics unavailable"))
                }
            }
            if (base.error != null) return@lyricsResult (saved ?: base)
            if (token != lyricsSeq.get()) return@lyricsResult Lyrics()
            val result = if (track.demo) base else addTranslation(base, translate)
            if (track.demo || !translate) {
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
        }, { res -> cb(res.getOrElse { Lyrics(error = "Lyrics unavailable") }) })
    }

    // ---- Downloads (real decrypted audio plus info, artwork and lyrics) ----

    fun toggleDownload(track: Track, cb: (Result<Boolean>) -> Unit) {
        if (track.id in store.downloadIds) {
            store.removeDownload(track.id)
            if (!track.demo && !isDemo) Core.removeDownload(track.uri)
            cb(Result.success(false))
            return
        }
        synchronized(downloadingIds) {
            if (!downloadingIds.add(track.id)) {
                cb(Result.failure(IllegalStateException("This song is already downloading.")))
                return
            }
        }
        val epoch = downloadEpoch
        downloadIo.execute {
            val demoOnly = isDemo || track.demo
            var pinned = false
            val result = runCatching {
                if (!demoOnly) {
                    val audio = Core.downloadTrack(track.uri)
                    if (!audio.optBoolean("ok", false)) {
                        throw IllegalStateException(audio.optString("error", "Couldn't download this song."))
                    }
                    pinned = true
                }
                if (epoch != downloadEpoch) {
                    // Downloads were cleared while this one ran: drop it without saving.
                    if (pinned) Core.removeDownload(track.uri)
                    return@runCatching false
                }
                var lyrics: Lyrics? = lyricCache.get(track.id + "|tr") ?: lyricCache.get(track.id)
                if (lyrics == null && demoOnly) lyrics = DemoCatalog.lyricsFor(track)
                if (lyrics != null && !demoOnly && !lyrics.hasTranslation && AppState.settings.translateLyrics) {
                    lyrics = addTranslation(lyrics, true)
                }
                if (lyrics == null) {
                    val base = networkLyrics(track)
                    if (base != null) lyrics = addTranslation(base, AppState.settings.translateLyrics)
                }
                val artFile = store.artFileFor(track.id)
                if (track.artUrl.isNotEmpty()) {
                    ImageLoader.downloadBytes(track.artUrl)?.let { bytes -> saveArt(bytes, artFile, 512) }
                }
                if (epoch != downloadEpoch) {
                    if (pinned) Core.removeDownload(track.uri)
                    return@runCatching false
                }
                if (!store.saveDownload(track, lyrics, if (artFile.exists()) artFile else null)) {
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
            main.post { cb(result) }
        }
    }

    /** Removes every saved download, including its pinned audio. */
    fun clearDownloads(cb: (() -> Unit)? = null) {
        downloadEpoch++
        downloadIo.execute {
            val tracks = store.downloadedTracks()
            for (t in tracks) {
                if (!t.demo) Core.removeDownload(t.uri)
            }
            store.clearDownloads()
            cb?.let { main.post(it) }
        }
    }

    // ---- DJ mix and smart shuffle ----

    fun smartShuffleOrder(tracks: List<Track>): List<Track> {
        if (tracks.size < 2) return tracks
        val items = JSONArray()
        tracks.forEach { items.put(JSONObject().put("u", it.uri).put("a", it.artist)) }
        val res = Core.smartShuffle(items.toString())
        val uris = res.optJSONArray("uris") ?: return tracks
        val byUri = tracks.associateBy { it.uri }
        val out = ArrayList<Track>(tracks.size)
        for (i in 0 until uris.length()) byUri[uris.optString(i)]?.let { out.add(it) }
        return if (out.size == tracks.size) out else tracks
    }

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
        smartShuffleOrder(pool.values.toList()).take(20)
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
        store.demoMode = false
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
        // Sessions from the old PKCE login (user's developer app) cannot play audio here.
        if (store.clientId.isNotEmpty()) {
            store.clientId = ""
            store.redirectUri = ""
            Core.clearTokens()
            synchronized(tokenLock) {
                signedOut = true
                savedTokenStamp = ""
                savedTokenSeq = -1L
                app.tokenStore.clear()
            }
            return false
        }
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
        // A restored real session always ends demo preview.
        store.demoMode = false
        return true
    }

    private fun clearAccountCaches() {
        store.likedIds = HashSet()
        store.demoLikedIds = HashSet()
        likedMemory.clear()
        lyricCache.evictAll()
        translationMiss.evictAll()
        synchronized(canvasCache) { canvasCache.clear() }
    }

    fun signOut() {
        Core.clearTokens()
        synchronized(tokenLock) {
            signedOut = true
            savedTokenStamp = ""
            savedTokenSeq = -1L
            app.tokenStore.clear()
        }
        sessionExpiryNotified = false
        store.demoMode = false
        clearAccountCaches()
    }
}
