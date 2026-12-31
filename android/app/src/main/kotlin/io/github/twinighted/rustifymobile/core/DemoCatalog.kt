package io.github.twinighted.rustifymobile.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * Offline preview catalog. It answers the same Spotify Web API paths as the Rust
 * core, so the UI code path is the same. Preview tracks have no audio.
 */
object DemoCatalog {
    private data class ArtistDef(val id: String, val name: String, val color: String, val genres: List<String>, val followers: Long)
    private data class AlbumDef(val id: String, val name: String, val artistId: String, val year: String, val color: String)
    private data class TrackDef(val id: String, val title: String, val artistId: String, val albumId: String, val sec: Int, val color: String, val lyrics: List<String>)
    private data class PlaylistDef(val id: String, val name: String, val owner: String, val description: String, val color: String, val trackIds: List<String>)

    private val artists = listOf(
        ArtistDef("demo_art_neon", "Neon Harbour", "#FF3D81", listOf("synthwave", "dream pop"), 1_284_330L),
        ArtistDef("demo_art_lumen", "Lumen Fields", "#3DA5FF", listOf("indie", "electronic"), 842_110L),
        ArtistDef("demo_art_kite", "Kite & Ember", "#FFB23D", listOf("folk", "acoustic"), 512_900L),
        ArtistDef("demo_art_velvet", "Velvet Static", "#A66BFF", listOf("alt", "shoegaze"), 976_540L)
    )

    private val albums = listOf(
        AlbumDef("demo_alb_tide", "Midnight Tide", "demo_art_neon", "2026", "#FF3D81"),
        AlbumDef("demo_alb_skies", "Open Skies", "demo_art_lumen", "2025", "#3DA5FF"),
        AlbumDef("demo_alb_lantern", "Lantern Season", "demo_art_kite", "2026", "#FFB23D"),
        AlbumDef("demo_alb_machines", "Soft Machines", "demo_art_velvet", "2025", "#A66BFF")
    )

    private val lyricsNeon = listOf(
        "Glass horizon, city lights are low",
        "We drive until the morning starts to glow",
        "Every red light turns into a star",
        "Telling us exactly where we are",
        "Hold the wheel and let the night unwind",
        "Leave the quiet streets far behind",
        "Midnight tide is pulling at the shore",
        "Turn the radio up and ask for more",
        "Afterglow is painted on the glass",
        "Watch the silver seconds slowly pass",
        "If the sun comes up before we land",
        "Keep the chorus ringing in your hand"
    )
    private val lyricsLumen = listOf(
        "Paper lanterns drifting in the blue",
        "Open skies are opening for you",
        "Satellite hearts are beating out of time",
        "Sending little signals up the line",
        "Blue hour radio is playing soft",
        "Counting all the wishes that we lost",
        "Slow motion sea, carry me away",
        "Let the quiet morning have its say",
        "Every little star is on our side",
        "Riding on the glow of the midnight tide",
        "When the signal fades into the air",
        "Hum the melody and I'll be there"
    )
    private val lyricsKite = listOf(
        "Amber roads are winding through the pines",
        "Little comets tangled in the vines",
        "Lantern season, gold is in the dust",
        "Summer taught us both how to trust",
        "Kites above the meadow, string in hand",
        "Tracing every shadow in the sand",
        "Embers in the fire, slow and bright",
        "Keep the porch light burning through the night",
        "If the wind turns round and takes you home",
        "You never have to walk those roads alone",
        "Amber roads are calling out your name",
        "Every little ember holds a flame"
    )
    private val lyricsVelvet = listOf(
        "Static blooming softly in the dark",
        "Low light lover, leaving us a spark",
        "Soft machines are humming in the wall",
        "Velvet echo drifting down the hall",
        "Glass and silver folded on the floor",
        "Every quiet knock is at your door",
        "Hold the glow until the colours fade",
        "Velvet echo, every promise made",
        "If the signal breaks and goes astray",
        "Soft machines will find another way",
        "Static bloom is settling on your skin",
        "Turn the volume down and let it in"
    )

    private val tracks = listOf(
        TrackDef("demo_trk_1", "Glass Horizon", "demo_art_neon", "demo_alb_tide", 222, "#FF3D81", lyricsNeon),
        TrackDef("demo_trk_2", "Afterglow Drive", "demo_art_neon", "demo_alb_tide", 198, "#FF5C8A", lyricsNeon),
        TrackDef("demo_trk_3", "Paper Lanterns", "demo_art_neon", "demo_alb_tide", 245, "#FF3D81", lyricsNeon),
        TrackDef("demo_trk_4", "Slow Motion Sea", "demo_art_lumen", "demo_alb_skies", 231, "#3DA5FF", lyricsLumen),
        TrackDef("demo_trk_5", "Blue Hour Radio", "demo_art_lumen", "demo_alb_skies", 207, "#4FB0FF", lyricsLumen),
        TrackDef("demo_trk_6", "Satellite Hearts", "demo_art_lumen", "demo_alb_skies", 216, "#3DA5FF", lyricsLumen),
        TrackDef("demo_trk_7", "Amber Roads", "demo_art_kite", "demo_alb_lantern", 192, "#FFB23D", lyricsKite),
        TrackDef("demo_trk_8", "Little Comets", "demo_art_kite", "demo_alb_lantern", 224, "#FFC15A", lyricsKite),
        TrackDef("demo_trk_9", "Gold in the Dust", "demo_art_kite", "demo_alb_lantern", 241, "#FFB23D", lyricsKite),
        TrackDef("demo_trk_10", "Static Bloom", "demo_art_velvet", "demo_alb_machines", 209, "#A66BFF", lyricsVelvet),
        TrackDef("demo_trk_11", "Velvet Echo", "demo_art_velvet", "demo_alb_machines", 235, "#B27BFF", lyricsVelvet),
        TrackDef("demo_trk_12", "Low Light Lover", "demo_art_velvet", "demo_alb_machines", 252, "#A66BFF", lyricsVelvet)
    )

    private val playlists = listOf(
        PlaylistDef("demo_pl_drive", "Night Drive", "Rustify", "Synth glow for late roads.", "#FF3D81", listOf("demo_trk_1", "demo_trk_2", "demo_trk_5", "demo_trk_10", "demo_trk_3", "demo_trk_11")),
        PlaylistDef("demo_pl_focus", "Focus Flow", "Rustify", "Soft beats without words.", "#3DA5FF", listOf("demo_trk_4", "demo_trk_6", "demo_trk_10", "demo_trk_11", "demo_trk_2")),
        PlaylistDef("demo_pl_throwback", "Lantern Throwback", "Rustify", "Warm strings and amber light.", "#FFB23D", listOf("demo_trk_7", "demo_trk_8", "demo_trk_9", "demo_trk_1")),
        PlaylistDef("demo_pl_calm", "Something Calm Before Sleep", "Rustify", "Slow songs for the end of the day.", "#A66BFF", listOf("demo_trk_4", "demo_trk_11", "demo_trk_2", "demo_trk_8"))
    )

    @Volatile
    var likedIds: Set<String> = emptySet()

    @Volatile
    var playerProvider: (() -> PlaybackState)? = null

    @Volatile
    var queueProvider: (() -> List<Track>)? = null

    fun lyricsFor(track: Track): Lyrics {
        val def = tracks.firstOrNull { it.id == track.id } ?: return Lyrics(error = "Lyrics unavailable")
        val dur = def.sec * 1000L
        val lines = ArrayList<LyricLine>()
        val start = 6000L
        val span = (dur - start - 4000L).coerceAtLeast(1000L)
        val step = span / def.lyrics.size
        def.lyrics.forEachIndexed { i, text ->
            lines.add(LyricLine(start + i * step, text))
        }
        return Lyrics(synced = lines, plain = def.lyrics)
    }

    // ---- JSON builders (Spotify Web API shapes) ----

    private fun artistDef(id: String): ArtistDef? = artists.firstOrNull { it.id == id }
    private fun albumDef(id: String): AlbumDef? = albums.firstOrNull { it.id == id }

    private fun artistJson(a: ArtistDef): JSONObject = JSONObject()
        .put("id", a.id).put("uri", "spotify:artist:${a.id}").put("name", a.name)
        .put("type", "artist").put("images", JSONArray())
        .put("followers", JSONObject().put("total", a.followers))
        .put("genres", JSONArray(a.genres)).put("color", a.color).put("demo", true)

    private fun albumJson(a: AlbumDef): JSONObject {
        val artist = artistDef(a.artistId)
        return JSONObject()
            .put("id", a.id).put("uri", "spotify:album:${a.id}").put("name", a.name)
            .put("type", "album").put("images", JSONArray())
            .put("artists", JSONArray().put(JSONObject().put("id", artist?.id ?: "").put("name", artist?.name ?: "Unknown")))
            .put("release_date", a.year).put("total_tracks", tracks.count { it.albumId == a.id })
            .put("color", a.color).put("demo", true)
    }

    private fun trackJson(d: TrackDef): JSONObject {
        val artist = artistDef(d.artistId)
        val album = albumDef(d.albumId)
        return JSONObject()
            .put("id", d.id).put("uri", "spotify:track:${d.id}").put("name", d.title)
            .put("type", "track").put("duration_ms", d.sec * 1000).put("explicit", false)
            .put("artists", JSONArray().put(JSONObject().put("id", artist?.id ?: "").put("name", artist?.name ?: "Unknown artist")))
            .put("album", JSONObject().put("id", album?.id ?: "").put("name", album?.name ?: "").put("images", JSONArray()))
            .put("color", d.color).put("demo", true)
    }

    private fun trackJsonById(id: String): JSONObject? = tracks.firstOrNull { it.id == id }?.let { trackJson(it) }

    private fun playlistJson(p: PlaylistDef): JSONObject = JSONObject()
        .put("id", p.id).put("uri", "spotify:playlist:${p.id}").put("name", p.name)
        .put("type", "playlist").put("images", JSONArray())
        .put("owner", JSONObject().put("display_name", p.owner))
        .put("tracks", JSONObject().put("total", p.trackIds.size))
        .put("description", p.description).put("color", p.color).put("demo", true)

    private fun ok(data: Any?): ApiResult = ApiResult(true, 200, data, null)
    private fun fail(status: Int, msg: String): ApiResult = ApiResult(false, status, null, msg)

    private fun parseQuery(raw: String): Map<String, String> {
        val out = HashMap<String, String>()
        if (raw.isEmpty()) return out
        for (part in raw.split("&")) {
            val i = part.indexOf('=')
            if (i <= 0) continue
            val k = runCatching { URLDecoder.decode(part.substring(0, i), "UTF-8") }.getOrDefault("")
            val v = runCatching { URLDecoder.decode(part.substring(i + 1), "UTF-8") }.getOrDefault("")
            out[k] = v
        }
        return out
    }

    fun handle(method: String, pathWithQuery: String, body: String): ApiResult {
        val qIdx = pathWithQuery.indexOf('?')
        val path = if (qIdx >= 0) pathWithQuery.substring(0, qIdx) else pathWithQuery
        val query = parseQuery(if (qIdx >= 0) pathWithQuery.substring(qIdx + 1) else "")
        return try {
            route(method.uppercase(), path, query, body)
        } catch (t: Throwable) {
            fail(500, "Demo data error")
        }
    }

    private fun route(method: String, path: String, q: Map<String, String>, @Suppress("UNUSED_PARAMETER") body: String): ApiResult {
        if (method != "GET") {
            // Playback actions are applied locally by PlayerController in demo mode.
            return ok(JSONObject().put("demo", true))
        }
        val limit = q["limit"]?.toIntOrNull()?.coerceIn(1, 100) ?: 20
        return when {
            path == "/me" -> ok(
                JSONObject().put("id", "demo_user").put("display_name", "Demo Listener")
                    .put("email", "").put("product", "demo").put("images", JSONArray())
            )
            path == "/me/player" -> {
                val state = playerProvider?.invoke()
                val json = JSONObject()
                    .put("is_playing", state?.isPlaying ?: false)
                    .put("progress_ms", state?.progressMs ?: 0L)
                    .put("shuffle_state", state?.shuffle ?: false)
                    .put("repeat_state", state?.repeatMode ?: "off")
                    .put("currently_playing_type", "track")
                    .put("device", JSONObject().put("id", "demo_device").put("name", "Demo preview").put("type", "Smartphone").put("volume_percent", 70))
                val track = state?.track
                if (track != null) {
                    val def = tracks.firstOrNull { it.id == track.id }
                    json.put("item", if (def != null) trackJson(def) else JSONObject())
                    if (state.contextUri != null) json.put("context", JSONObject().put("uri", state.contextUri))
                } else {
                    json.put("item", JSONObject.NULL)
                }
                ok(json)
            }
            path == "/me/player/queue" -> {
                val state = playerProvider?.invoke()
                val json = JSONObject()
                val cur = state?.track
                json.put("currently_playing", if (cur != null) trackJsonById(cur.id) ?: JSONObject.NULL else JSONObject.NULL)
                val arr = JSONArray()
                queueProvider?.invoke()?.forEach { t -> trackJsonById(t.id)?.let { arr.put(it) } }
                json.put("queue", arr)
                ok(json)
            }
            path == "/me/player/devices" -> ok(JSONObject().put("devices", JSONArray().put(
                JSONObject().put("id", "demo_device").put("name", "Demo preview").put("type", "Smartphone").put("is_active", true)
            )))
            path == "/me/player/recently-played" -> {
                val arr = JSONArray()
                tracks.take(6).forEachIndexed { i, d ->
                    arr.put(JSONObject().put("track", trackJson(d)).put("played_at", "2026-01-01T00:0${6 - i}:00Z"))
                }
                ok(JSONObject().put("items", arr))
            }
            path == "/me/top/tracks" -> {
                val arr = JSONArray()
                tracks.take(limit).forEach { arr.put(trackJson(it)) }
                ok(JSONObject().put("items", arr).put("total", tracks.size))
            }
            path == "/me/playlists" -> {
                val arr = JSONArray()
                playlists.take(limit).forEach { arr.put(playlistJson(it)) }
                ok(JSONObject().put("items", arr).put("total", playlists.size))
            }
            path == "/me/tracks" -> {
                val arr = JSONArray()
                tracks.filter { it.id in likedIds }.take(limit).forEach { arr.put(JSONObject().put("track", trackJson(it))) }
                ok(JSONObject().put("items", arr).put("total", likedIds.size))
            }
            path == "/me/tracks/contains" -> {
                val ids = q["ids"]?.split(",") ?: emptyList()
                ok(JSONArray(ids.map { it in likedIds }))
            }
            path == "/me/albums" -> {
                val arr = JSONArray()
                albums.take(limit).forEach { arr.put(JSONObject().put("album", albumJson(it))) }
                ok(JSONObject().put("items", arr).put("total", albums.size))
            }
            path == "/me/following" -> {
                val arr = JSONArray()
                artists.forEach { arr.put(artistJson(it)) }
                ok(JSONObject().put("artists", JSONObject().put("items", arr).put("total", artists.size)))
            }
            path == "/search" -> search(q["q"].orEmpty(), limit)
            path.startsWith("/playlists/") -> {
                val id = path.removePrefix("/playlists/")
                val p = playlists.firstOrNull { it.id == id } ?: return fail(404, "Playlist not found")
                val json = playlistJson(p)
                val arr = JSONArray()
                p.trackIds.forEach { tid -> trackJsonById(tid)?.let { arr.put(JSONObject().put("track", it)) } }
                json.put("tracks", JSONObject().put("items", arr).put("total", arr.length()))
                ok(json)
            }
            path.startsWith("/albums/") -> {
                val id = path.removePrefix("/albums/")
                val a = albums.firstOrNull { it.id == id } ?: return fail(404, "Album not found")
                val json = albumJson(a)
                val arr = JSONArray()
                tracks.filter { it.albumId == a.id }.forEach { arr.put(trackJson(it)) }
                json.put("tracks", JSONObject().put("items", arr).put("total", arr.length()))
                ok(json)
            }
            path.startsWith("/artists/") && path.endsWith("/top-tracks") -> {
                val id = path.removePrefix("/artists/").removeSuffix("/top-tracks")
                val arr = JSONArray()
                tracks.filter { it.artistId == id }.forEach { arr.put(trackJson(it)) }
                ok(JSONObject().put("tracks", arr))
            }
            path.startsWith("/artists/") && path.endsWith("/albums") -> {
                val id = path.removePrefix("/artists/").removeSuffix("/albums")
                val arr = JSONArray()
                albums.filter { it.artistId == id }.forEach { arr.put(albumJson(it)) }
                ok(JSONObject().put("items", arr))
            }
            path.startsWith("/artists/") -> {
                val id = path.removePrefix("/artists/")
                val a = artistDef(id) ?: return fail(404, "Artist not found")
                ok(artistJson(a))
            }
            else -> fail(404, "Not found in demo catalog")
        }
    }

    private fun search(raw: String, limit: Int): ApiResult {
        val query = raw.trim().lowercase()
        val matchingTracks = tracks.filter {
            query.isEmpty() || it.title.lowercase().contains(query) ||
                (artistDef(it.artistId)?.name?.lowercase()?.contains(query) == true) ||
                (albumDef(it.albumId)?.name?.lowercase()?.contains(query) == true)
        }.take(limit)
        val matchingArtists = artists.filter { query.isEmpty() || it.name.lowercase().contains(query) || it.genres.any { g -> g.contains(query) } }
        val matchingAlbums = albums.filter { query.isEmpty() || it.name.lowercase().contains(query) || (artistDef(it.artistId)?.name?.lowercase()?.contains(query) == true) }
        val matchingPlaylists = playlists.filter { query.isEmpty() || it.name.lowercase().contains(query) || it.description.lowercase().contains(query) }
        val tracksArr = JSONArray(); matchingTracks.forEach { tracksArr.put(trackJson(it)) }
        val artistsArr = JSONArray(); matchingArtists.forEach { artistsArr.put(artistJson(it)) }
        val albumsArr = JSONArray(); matchingAlbums.forEach { albumsArr.put(albumJson(it)) }
        val playlistsArr = JSONArray(); matchingPlaylists.forEach { playlistsArr.put(playlistJson(it)) }
        return ok(
            JSONObject()
                .put("tracks", JSONObject().put("items", tracksArr))
                .put("artists", JSONObject().put("items", artistsArr))
                .put("albums", JSONObject().put("items", albumsArr))
                .put("playlists", JSONObject().put("items", playlistsArr))
        )
    }
}
