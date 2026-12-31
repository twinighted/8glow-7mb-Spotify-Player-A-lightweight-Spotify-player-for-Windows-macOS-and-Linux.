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
    val albums: List<Album> = emptyList()
)

data class QueueData(val queue: List<Track> = emptyList())

data class LibraryData(
    val kind: String,
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList()
)

data class Device(val id: String, val name: String, val type: String, val active: Boolean)

/** Data layer: routes calls to the Rust core (Spotify Web API) or the offline preview catalog. */
object Repo {
    private const val TAG = "RustifyRepo"
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rustify-io").apply { isDaemon = true } }
    private val lyricCache = android.util.LruCache<String, Lyrics>(24)

    lateinit var app: RustifyApp
    private val store: Store get() = app.store

    fun api(method: String, path: String, body: String = ""): ApiResult {
        if (store.demoMode) return DemoCatalog.handle(method, path, body)
        val res = Core.api(method, path, body)
        // The Rust core may have refreshed the access token; mirror it into encrypted storage.
        syncSessionToStore()
        if (!res.ok && res.status == 401 && !hasCoreTokens()) expireLocalSession()
        return res
    }

    private fun hasCoreTokens(): Boolean {
        val st = Core.tokenStatus()
        return st.optBoolean("hasAccess", false) || st.optBoolean("hasRefresh", false)
    }

    /** Spotify rejected the refresh token: drop the dead session and tell the UI to sign out. */
    private fun expireLocalSession() {
        if (sessionExpiryNotified) return
        sessionExpiryNotified = true
        savedTokenStamp = ""
        app.tokenStore.clear()
        AppState.signedIn = false
        AppState.profileName = ""
        main.post {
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
        if (recent.isEmpty() && top.isEmpty() && playlists.isEmpty() && !recentRes.ok && !topRes.ok && !plRes.ok) {
            throw IllegalStateException(recentRes.error ?: topRes.error ?: plRes.error ?: "Couldn't reach Spotify.")
        }
        HomeData(recent = recent, topTracks = top, playlists = playlists)
    }, cb)

    fun search(query: String, cb: (Result<SearchResults>) -> Unit) = bgResult({
        val res = get("/search?q=${enc(query)}&type=track,artist,album,playlist&limit=12")
        if (!res.ok) throw IllegalStateException(res.error ?: "Search failed")
        val root = res.asObject() ?: throw IllegalStateException("Search failed")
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
            "downloads" -> LibraryData(kind, tracks = store.downloadedTracks().filter { store.demoMode || !it.demo })
            "liked" -> {
                val res = get("/me/tracks?limit=50")
                if (!res.ok) throw IllegalStateException(res.error ?: "Couldn't load your library.")
                LibraryData(kind, tracks = Json.parseTrackList(res.asObject()?.optJSONArray("items")))
            }
            "albums" -> {
                val res = get("/me/albums?limit=50")
                if (!res.ok) throw IllegalStateException(res.error ?: "Couldn't load your library.")
                val out = ArrayList<Album>()
                res.asObject()?.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parseAlbum(arr.optJSONObject(i)?.optJSONObject("album"))?.let { out.add(it) }
                }
                LibraryData(kind, albums = out)
            }
            "artists" -> {
                val res = get("/me/following?type=artist&limit=50")
                if (!res.ok) throw IllegalStateException(res.error ?: "Couldn't load your library.")
                val out = ArrayList<Artist>()
                res.asObject()?.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                    for (i in 0 until arr.length()) Json.parseArtist(arr.optJSONObject(i))?.let { out.add(it) }
                }
                LibraryData(kind, artists = out)
            }
            else -> {
                val res = get("/me/playlists?limit=50")
                if (!res.ok) throw IllegalStateException(res.error ?: "Couldn't load your library.")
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
                if (!res.ok || root == null) throw IllegalStateException(res.error ?: "Couldn't load this playlist.")
                val pl = Json.parsePlaylist(root) ?: throw IllegalStateException("Couldn't load this playlist.")
                val tracks = Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items"))
                DetailData(kind, id, pl.uri, pl.name, "Playlist · ${pl.owner.ifEmpty { "Spotify" }} · ${tracks.size} songs", pl.artUrl, pl.description, pl.colorHex, pl.demo, tracks = tracks)
            }
            "album" -> {
                val res = get("/albums/$id?market=from_token")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(res.error ?: "Couldn't load this album.")
                val al = Json.parseAlbum(root) ?: throw IllegalStateException("Couldn't load this album.")
                val tracks = Json.parseTrackList(root.optJSONObject("tracks")?.optJSONArray("items"))
                    .map { it.copy(album = al.name, albumId = al.id, artUrl = it.artUrl.ifEmpty { al.artUrl }, colorHex = it.colorHex ?: al.colorHex) }
                val year = al.releaseDate.take(4)
                DetailData(kind, id, al.uri, al.name, "Album · ${al.artist}${if (year.isNotEmpty()) " · $year" else ""}", al.artUrl, "", al.colorHex, al.demo, tracks = tracks)
            }
            "artist" -> {
                val res = get("/artists/$id")
                val root = res.asObject()
                if (!res.ok || root == null) throw IllegalStateException(res.error ?: "Couldn't load this artist.")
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
                val followers = if (ar.followers > 0) " · ${"%,d".format(ar.followers)} listeners" else ""
                DetailData(kind, id, ar.uri, ar.name, "Artist$followers", ar.artUrl, ar.genres.joinToString(" · "), ar.colorHex, ar.demo, tracks = tracks, albums = albums)
            }
            else -> throw IllegalStateException("Unknown item")
        }
    }, cb)

    // ---- Playback state and control (real mode goes through Spotify Connect) ----

    fun fetchPlayer(cb: (Result<PlaybackState>) -> Unit) = bgResult({
        val res = api("GET", "/me/player")
        if (!res.ok) throw IllegalStateException(res.error ?: "Couldn't reach Spotify.")
        Json.parsePlayback(res.asObject())
    }, cb)

    fun loadQueue(cb: (Result<QueueData>) -> Unit) = bgResult({
        val res = get("/me/player/queue")
        val root = res.asObject()
        if (!res.ok || root == null) throw IllegalStateException(res.error ?: "Couldn't load the queue.")
        QueueData(queue = Json.parseTrackList(root.optJSONArray("queue")).take(40))
    }, cb)

    fun loadDevices(cb: (Result<List<Device>>) -> Unit) = bgResult({
        val res = get("/me/player/devices")
        val out = ArrayList<Device>()
        res.asObject()?.optJSONArray("devices")?.let { arr ->
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                val did = d.optString("id")
                if (did.isNotEmpty()) out.add(Device(did, d.optString("name", "Device"), d.optString("type", ""), d.optBoolean("is_active", false)))
            }
        }
        out
    }, cb)

    private fun action(method: String, path: String, body: String = "", cb: ((ApiResult) -> Unit)? = null) {
        bg {
            val res = api(method, path, body)
            if (cb != null) main.post { cb(res) }
        }
    }

    fun playUris(uris: List<String>, offsetUri: String? = null, deviceId: String? = null, cb: ((ApiResult) -> Unit)? = null) {
        val arr = JSONArray()
        uris.forEach { arr.put(it) }
        val body = JSONObject().put("uris", arr)
        if (offsetUri != null) body.put("offset", JSONObject().put("uri", offsetUri))
        val path = if (deviceId != null) "/me/player/play?device_id=$deviceId" else "/me/player/play"
        action("PUT", path, body.toString(), cb)
    }

    fun resume(deviceId: String? = null, cb: ((ApiResult) -> Unit)? = null) =
        action("PUT", if (deviceId != null) "/me/player/play?device_id=$deviceId" else "/me/player/play", "", cb)

    fun pause(cb: ((ApiResult) -> Unit)? = null) = action("PUT", "/me/player/pause", "", cb)
    fun next(cb: ((ApiResult) -> Unit)? = null) = action("POST", "/me/player/next", "", cb)
    fun previous(cb: ((ApiResult) -> Unit)? = null) = action("POST", "/me/player/previous", "", cb)
    fun seek(positionMs: Long, cb: ((ApiResult) -> Unit)? = null) =
        action("PUT", "/me/player/seek?position_ms=${positionMs.coerceAtLeast(0)}", "", cb)
    fun setRepeat(state: String, cb: ((ApiResult) -> Unit)? = null) =
        action("PUT", "/me/player/repeat?state=${enc(state)}", "", cb)
    fun setShuffle(on: Boolean, cb: ((ApiResult) -> Unit)? = null) =
        action("PUT", "/me/player/shuffle?state=$on", "", cb)
    fun transferTo(deviceId: String, cb: ((ApiResult) -> Unit)? = null) =
        action("PUT", "/me/player", JSONObject().put("device_ids", JSONArray().put(deviceId)).put("play", true).toString(), cb)

    // ---- Likes ----

    private val likedMemory = HashMap<String, Boolean>()

    private fun rememberLiked(id: String, value: Boolean) {
        if (likedMemory.size > 512) likedMemory.clear()
        likedMemory[id] = value
    }

    fun liked(track: Track): Boolean = likedMemory[track.id]
        ?: (if (track.demo) track.id in store.demoLikedIds else track.id in store.likedIds)

    fun refreshLiked(track: Track, cb: ((Boolean) -> Unit)? = null) {
        if (store.demoMode || track.demo) {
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
        if (store.demoMode || track.demo) {
            val ids = store.demoLikedIds
            if (next) ids.add(track.id) else ids.remove(track.id)
            store.demoLikedIds = ids
            DemoCatalog.likedIds = ids
            rememberLiked(track.id, next)
            next
        } else {
            val res = api(if (next) "PUT" else "DELETE", "/me/tracks?ids=${enc(track.id)}")
            if (!res.ok) throw IllegalStateException(res.error ?: "Couldn't update Liked Songs.")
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

    fun lyrics(track: Track, cb: (Lyrics) -> Unit) = bgResult({
        lyricCache.get(track.id)?.let { return@bgResult it }
        store.savedLyrics(track.id)?.let { lyricCache.put(track.id, it); return@bgResult it }
        val result = if (track.demo) {
            DemoCatalog.lyricsFor(track)
        } else {
            val artist = track.artist.substringBefore(",").trim()
            val res = Core.lyrics(artist, track.title, track.album, track.durationMs)
            if (res.optBoolean("ok", false)) {
                val synced = Json.parseLrc(res.optString("synced"))
                val plain = res.optString("plain").lines().map { it.trim() }.filter { it.isNotEmpty() }
                Lyrics(synced = synced, plain = plain, instrumental = res.optBoolean("instrumental", false))
            } else {
                Lyrics(error = res.optString("error", "Lyrics unavailable").ifEmpty { "Lyrics unavailable" })
            }
        }
        if (result.error == null) lyricCache.put(track.id, result)
        result
    }, { res -> cb(res.getOrElse { Lyrics(error = "Lyrics unavailable") }) })

    // ---- Downloads (info, artwork and lyrics for offline viewing) ----

    fun toggleDownload(track: Track, cb: (Result<Boolean>) -> Unit) = bgResult({
        if (track.id in store.downloadIds) {
            store.removeDownload(track.id)
            false
        } else {
            var lyrics: Lyrics? = lyricCache.get(track.id)
            if (lyrics == null && track.demo) lyrics = DemoCatalog.lyricsFor(track)
            if (lyrics == null && !track.demo) {
                val res = Core.lyrics(track.artist.substringBefore(",").trim(), track.title, track.album, track.durationMs)
                if (res.optBoolean("ok", false)) {
                    lyrics = Lyrics(
                        synced = Json.parseLrc(res.optString("synced")),
                        plain = res.optString("plain").lines().map { it.trim() }.filter { it.isNotEmpty() },
                        instrumental = res.optBoolean("instrumental", false)
                    )
                }
            }
            val artFile = store.artFileFor(track.id)
            if (track.artUrl.isNotEmpty()) {
                // Download quality maps to the largest artwork edge saved for offline view.
                val maxDim = when (AppState.settings.downloadQuality) {
                    "320" -> 640
                    "160" -> 384
                    "96" -> 256
                    else -> 512
                }
                ImageLoader.downloadBytes(track.artUrl)?.let { bytes -> saveArt(bytes, artFile, maxDim) }
            }
            if (!store.saveDownload(track, lyrics, if (artFile.exists()) artFile else null)) {
                throw IllegalStateException("Couldn't save this download. Check free space.")
            }
            true
        }
    }, cb)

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
        Json.parseTrackList(get("/me/player/recently-played?limit=20").asObject()?.optJSONArray("items")).forEach { pool[it.id] = it }
        Json.parseTrackList(get("/me/top/tracks?limit=20&time_range=medium_term").asObject()?.optJSONArray("items")).forEach { pool[it.id] = it }
        Json.parseTrackList(get("/me/tracks?limit=20").asObject()?.optJSONArray("items")).forEach { pool[it.id] = it }
        if (pool.isEmpty()) throw IllegalStateException("DJ found no playable tracks.")
        smartShuffleOrder(pool.values.toList()).take(20)
    }, cb)

    // ---- Login ----

    fun createAuthUrl(clientId: String, redirectUri: String): JSONObject {
        store.clientId = clientId.trim()
        store.redirectUri = redirectUri.trim()
        return Core.createAuthUrl(clientId.trim(), redirectUri.trim())
    }

    fun completeLogin(code: String, state: String, cb: (Result<SavedTokens>) -> Unit) = bgResult({
        val res = Core.completeLogin(code, state)
        if (!res.optBoolean("ok", false)) throw IllegalStateException(res.optString("error", "Login failed"))
        val tokens = SavedTokens(res.optString("accessToken"), res.optString("refreshToken"), res.optLong("expiresAtMs"))
        if (!app.tokenStore.save(tokens)) throw IllegalStateException("Couldn't save the session.")
        savedTokenStamp = stamp(store.clientId, tokens.access, tokens.refresh, tokens.expiresAtMs)
        sessionExpiryNotified = false
        store.demoMode = false
        tokens
    }, cb)

    @Volatile
    private var savedTokenStamp: String = ""

    @Volatile
    private var sessionExpiryNotified: Boolean = false

    private fun stamp(clientId: String, access: String, refresh: String, expiresAtMs: Long): String =
        "$clientId|$expiresAtMs|${access.hashCode()}|${refresh.hashCode()}"

    /** Saves refreshed or rotated tokens into the encrypted TokenStore when they changed. */
    fun syncSessionToStore() {
        val st = Core.tokenStatus()
        if (!st.optBoolean("hasAccess", false) && !st.optBoolean("hasRefresh", false)) return
        val clientId = st.optString("clientId")
        val access = st.optString("access")
        val refresh = st.optString("refresh")
        val expiresAtMs = st.optLong("expiresAtMs", 0L)
        val next = stamp(clientId, access, refresh, expiresAtMs)
        if (next == savedTokenStamp) return
        if (app.tokenStore.save(SavedTokens(access, refresh, expiresAtMs))) savedTokenStamp = next
    }

    fun restoreSession(): Boolean {
        val saved = app.tokenStore.load() ?: return false
        if (saved.access.isEmpty() && saved.refresh.isEmpty()) return false
        val clientId = store.clientId
        Core.setTokens(clientId, saved.access, saved.refresh, saved.expiresAtMs)
        savedTokenStamp = stamp(clientId, saved.access, saved.refresh, saved.expiresAtMs)
        sessionExpiryNotified = false
        return true
    }

    fun signOut() {
        Core.clearTokens()
        app.tokenStore.clear()
        savedTokenStamp = ""
        sessionExpiryNotified = false
        store.demoMode = false
        store.likedIds = HashSet()
        store.demoLikedIds = HashSet()
        likedMemory.clear()
        lyricCache.evictAll()
    }
}
