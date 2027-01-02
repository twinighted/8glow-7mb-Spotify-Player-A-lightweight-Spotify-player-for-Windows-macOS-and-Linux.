package io.github.twinighted.rustifymobile.core

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** Public Discord app values shown as defaults in Settings; safe to embed, never secrets. */
const val DISCORD_DEFAULT_APP_ID = "1588358877445882008"
const val DISCORD_APP_NAME = "Spotify"

data class Track(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val artistId: String,
    val album: String,
    val albumId: String,
    val artUrl: String,
    val durationMs: Long,
    val explicit: Boolean = false,
    val colorHex: String? = null,
    /** Playlist row id (GraphQL uid) used to remove or move this row. */
    val uid: String = "",
    /** Upcoming queue source group (user, context or autoplay); empty outside the queue. */
    val queueGroup: String = "",
    /** True when the player pins this upcoming row (repeat-context current song). */
    val queueFixed: Boolean = false,
    /** Real audio size in bytes for a saved download (0 when unknown or not saved). */
    val downloadBytes: Long = 0L,
    /** Wall time when this track was saved for offline listening (0 when not saved). */
    val savedAtMs: Long = 0L
)

data class Artist(
    val id: String,
    val uri: String,
    val name: String,
    val artUrl: String,
    val followers: Long = 0,
    val genres: List<String> = emptyList(),
    val colorHex: String? = null
)

data class Album(
    val id: String,
    val uri: String,
    val name: String,
    val artist: String,
    val artUrl: String,
    val releaseDate: String = "",
    val totalTracks: Int = 0,
    val colorHex: String? = null
)

data class Playlist(
    val id: String,
    val uri: String,
    val name: String,
    val owner: String = "",
    val artUrl: String = "",
    val trackCount: Int = 0,
    val description: String = "",
    val colorHex: String? = null
)

data class PlaybackState(
    val isPlaying: Boolean = false,
    val track: Track? = null,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val progressMs: Long = 0L,
    val volume: Float = 0.8f,
    val bpm: Float = 0f,
    /** Smoothed bass, mid and treble energy of the audible song (0..1). */
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    /** Beat grid phase relative to track start, in ms. */
    val beatPhaseMs: Float = 0f,
    /** Known/measured song loudness in LUFS and peak in dB, when available. */
    val loudnessLufs: Float? = null,
    val peakDb: Float? = null,
    /** Per-song load source and split cache/network time in ms. */
    val audioLoadSource: String = "none",
    val audioLoadCacheMs: Long = 0L,
    val audioLoadNetworkMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: String = "off",
    val contextUri: String? = null
)

data class LyricLine(val timeMs: Long, val text: String, val translation: String = "")

data class Lyrics(
    val synced: List<LyricLine> = emptyList(),
    val plain: List<String> = emptyList(),
    val instrumental: Boolean = false,
    val error: String? = null,
    val plainTranslations: List<String> = emptyList(),
    val language: String = "",
    val source: String = ""
) {
    val isEmpty: Boolean get() = synced.isEmpty() && plain.isEmpty() && !instrumental
    val hasTranslation: Boolean
        get() = synced.any { it.translation.isNotBlank() } || plainTranslations.any { it.isNotBlank() }

    fun lineIndexAt(positionMs: Long): Int {
        if (synced.isEmpty()) return -1
        var lo = 0
        var hi = synced.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (synced[mid].timeMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }
}

data class Settings(
    val amoledIdle: Boolean = true,
    /** Glass and animated-overlay transparency: 0 is clear, 0.8 is solid. */
    val glassOpacity: Float = 0.22f,
    val autoAdvance: Boolean = true,
    val transparentGlass: Boolean = false,
    val translateLyrics: Boolean = true,
    val bpmPulse: Boolean = true,
    val animations: Boolean = true,
    val animPlay: Boolean = true,
    val animSkip: Boolean = true,
    val animPress: Boolean = true,
    val animRipple: Boolean = true,
    val animTransitions: Boolean = true,
    val animWash: Boolean = true,
    val animSpeed: Float = 1.0f,
    val cacheLimitMb: Int = 512,
    /** "song" follows the artwork palette; "custom" uses one fixed colour. */
    val pulseMode: String = "song",
    /** Custom accent colour in #RRGGBB form. */
    val customColor: String = "#FF5FA2",
    /** Brightness of button and card outlines (0..1). */
    val outlineOpacity: Float = 0.55f,
    /** Stronger light and outlines behind every glass control. */
    val strongerOutlines: Boolean = false,
    /** Re-read the beat and equaliser during the song so the pulse fits slow and fast songs. */
    val accuratePulses: Boolean = true,
    /** Beat filler: adds filled beats to haptics and the pulse. Off by default. */
    val beatFiller: Boolean = false,
    /** Dark veil over the player cover backdrop and page wash (0..1, 0.5 = default). */
    val backdropDim: Float = 0.5f,
    /** Hide the glass bubble behind the selected bottom tab. */
    val tabBubbleTransparent: Boolean = false,
    /** Restore the last song, queue and position on app open. */
    val resumeLast: Boolean = false,
    /** Double tap the player cover's left or right side to seek. */
    val doubleTapSeek: Boolean = false,
    /** Seconds jumped by a double tap: 5, 10, 15 or 30. */
    val doubleTapSeekSeconds: Int = 10,
    /** Text size for Settings and list text: "small", "normal" or "large". */
    val textSize: String = "normal",
    /** Share the playing song through the Discord gateway (optional; needs Discord sign-in). */
    val discordPresence: Boolean = false,
    /** Top line text template for the Discord card; supports {song}, {artist}, {album}. */
    val discordLineTemplate: String = "Listening to {song}",
    /** "song_first" or "artist_first" on the line under the heading. */
    val discordOrder: String = "song_first",
    /** Words between song and artist, default "by". */
    val discordJoinWords: String = "by",
    val discordShowAlbum: Boolean = false,
    val discordShowProgress: Boolean = true,
    /** Use the real song cover URL as the Discord large image when valid HTTPS and 300 chars or less. */
    val discordCoverArt: Boolean = true,
    /** Double tap the mini pill to skip to the next song (off by default). */
    val doubleTapMiniSkip: Boolean = false,
    /** Pause when headphones unplug and resume when they plug back in. */
    val pauseOnUnplug: Boolean = true,
    val pulseLyrics: Boolean = true,
    val pulseAllText: Boolean = false,
    val pulseThumbnail: Boolean = true,
    /** Soft linear pulse: straight-line rise and fall per beat. On by default. */
    val pulseLinear: Boolean = true,
    /** Soft haptic tick in time with the beat (on by default, stronger than earlier builds). */
    val pulseHaptic: Boolean = true,
    /** Haptic strength from light (0f) to strong (1f). */
    val hapticStrength: Float = 0.9f,
    /** Short haptic feedback on taps, toggles, chips, dock tabs and controls. */
    val hapticEverywhere: Boolean = false,
    /** Glass VFX level: \"off\", \"normal\" or \"insane\". */
    val glassVfxMode: String = "normal",
    /** Moving song-colour glow around the dock, mini player and dock icons. Off by default. */
    val dockGlow: Boolean = false,
    /** Moving glow speed from slow (0) to fast (1), default low 0.25. */
    val dockGlowSpeed: Float = 0.25f,
    /** Moving glow opacity from clear (0) to strong (1), default 0.5. */
    val dockGlowOpacity: Float = 0.5f,
    /** Bass-driven art rim and glow. */
    val vfxBassRim: Boolean = true,
    /** Beat-bouncing dock icons. */
    val vfxDockBounce: Boolean = true,
    /** Soft play/pause fade. */
    val vfxPlayFade: Boolean = true,
    /** Cover-colour drift across the player backdrop. */
    val vfxColorDrift: Boolean = true,
    /** BitChord-style full player layout (off by default). */
    val bitchordPlayer: Boolean = false,
    /** Optional glass circle behind the BitChord transport controls. */
    val bitchordGlassCircle: Boolean = false,
    /** Soft blur across the bottom of the BitChord player. */
    val bitchordBottomBlur: Boolean = true,
    /** Animated background blending the thumbnail in Insane mode. */
    val insaneBackground: Boolean = true,
    /** Centre the current lyric line in the lyrics panel. */
    val lyricsCentered: Boolean = false,
    val hideTabLabels: Boolean = false,
    val weatherShader: Boolean = false,
    val weatherType: String = "off",
    val weatherSakuraTree: Boolean = true,
    val weatherDirection: String = "top",
    val weatherSpeed: Float = 1f,
    val weatherOpacity: Float = 0.85f,
    val weatherIntensity: Float = 0.6f,
    val weatherWetGlass: Boolean = true,
    val weatherPile: Boolean = true,
    val weatherLightning: Boolean = true,
    val weatherSunMoon: Boolean = true,
    val weatherFog: Boolean = true,
    val weatherSongPetals: Boolean = true,
    /** Second rain design: drops stick to glass buttons and move with them. */
    val rainStyle: String = "classic",
    /** Per-effect switches for layers drawn over the player. */
    val fxRain: Boolean = true,
    val fxMoon: Boolean = true,
    val fxSun: Boolean = true,
    val fxBubbles: Boolean = true,
    val fxSnow: Boolean = true,
    val fxLightning: Boolean = true,
    val fxFog: Boolean = true,
    val fxWetGlass: Boolean = true,
    /** Home header visualizer and its colour choice. */
    val homeVisualizer: Boolean = true,
    val homeVisualizerMode: String = "song",
    val homeVisualizerColor: String = "#1ED760",
    /** Blur only the bottom strip behind the glass tab bar. */
    val tabStripBlur: Boolean = false,
    /** Strip blur strength behind the glass tab bar (0..1, low default 0.30). */
    val tabBlurStrength: Float = 0.30f,
    /** Page opened first: home, search, library or settings. */
    val startPage: String = "home",
    /** Skip the splash and engine warm-up on app start (off by default). */
    val quickStartup: Boolean = false,
    /** Launcher icon style: default or glass. */
    val launcherIcon: String = "default",
    val volumeNormalise: Boolean = false,
    val offlineMode: Boolean = false,
    val discordAppId: String = DISCORD_DEFAULT_APP_ID,
    val tabHome: Boolean = true,
    val tabSearch: Boolean = true,
    val tabLibrary: Boolean = true
) {
    /** Accent used for labels, outlines and glass when no song colour applies. */
    fun accentColor(fallback: Int): Int {
        if (pulseMode == "custom") {
            val parsed = runCatching { Color.parseColor(customColor) }.getOrNull()
            if (parsed != null) return parsed
        }
        return fallback
    }
}

data class SavedTokens(val access: String, val refresh: String, val expiresAtMs: Long)

data class HomeData(
    val recent: List<Track> = emptyList(),
    val topTracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    /** Set when one of the Home requests failed but other sections loaded. */
    val warning: String? = null,
)

object Json {
    fun strings(o: JSONObject, key: String): List<String> {
        val arr = o.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    fun firstImage(images: JSONArray?): String {
        if (images == null) return ""
        for (i in 0 until images.length()) {
            val url = images.optJSONObject(i)?.optString("url").orEmpty()
            if (url.isNotEmpty()) return url
        }
        return ""
    }

    fun optStringOrNull(o: JSONObject?, key: String): String? {
        if (o == null || !o.has(key) || o.isNull(key)) return null
        val s = o.optString(key)
        return if (s.isEmpty()) null else s
    }

    fun parseTrack(o: JSONObject?, fallbackAlbum: String = "", fallbackAlbumId: String = "", fallbackArt: String = ""): Track? {
        if (o == null) return null
        if (o.has("track") && o.opt("track") is JSONObject) {
            // Playlist item wrapper: the row uid sits on the wrapper.
            val inner = parseTrack(o.optJSONObject("track"), fallbackAlbum, fallbackAlbumId, fallbackArt) ?: return null
            val uid = optStringOrNull(o, "uid").orEmpty()
            return if (uid.isNotEmpty() && inner.uid.isEmpty()) inner.copy(uid = uid) else inner
        }
        val type = o.optString("type", "track")
        if (type == "episode") return null
        val id = o.optString("id")
        val title = o.optString("name")
        if (title.isEmpty()) return null
        val artistsArr = o.optJSONArray("artists")
        val names = ArrayList<String>()
        var firstArtistId = ""
        if (artistsArr != null) {
            for (i in 0 until artistsArr.length()) {
                val a = artistsArr.optJSONObject(i) ?: continue
                val n = a.optString("name")
                if (n.isNotEmpty()) names.add(n)
                if (firstArtistId.isEmpty()) firstArtistId = a.optString("id")
            }
        }
        val albumObj = o.optJSONObject("album")
        val albumName = albumObj?.optString("name")?.takeIf { it.isNotEmpty() } ?: fallbackAlbum
        val albumId = albumObj?.optString("id")?.takeIf { it.isNotEmpty() } ?: fallbackAlbumId
        val art = firstImage(albumObj?.optJSONArray("images")).ifEmpty { fallbackArt }
        val uri = o.optString("uri").ifEmpty { if (id.isNotEmpty()) "spotify:track:$id" else "" }
        return Track(
            id = id,
            uri = uri,
            title = title,
            artist = if (names.isEmpty()) "Unknown artist" else names.joinToString(", "),
            artistId = firstArtistId,
            album = albumName,
            albumId = albumId,
            artUrl = art,
            durationMs = o.optLong("duration_ms", 0L),
            explicit = o.optBoolean("explicit", false),
            colorHex = Json.optStringOrNull(o, "color"),
            uid = optStringOrNull(o, "uid").orEmpty()
        )
    }

    fun parseArtist(o: JSONObject?): Artist? {
        if (o == null) return null
        val id = o.optString("id")
        val name = o.optString("name")
        if (name.isEmpty()) return null
        val followers = o.optJSONObject("followers")?.optLong("total", 0L) ?: 0L
        return Artist(
            id = id,
            uri = o.optString("uri").ifEmpty { if (id.isNotEmpty()) "spotify:artist:$id" else "" },
            name = name,
            artUrl = firstImage(o.optJSONArray("images")),
            followers = followers,
            genres = strings(o, "genres"),
            colorHex = Json.optStringOrNull(o, "color")
        )
    }

    fun parseAlbum(o: JSONObject?): Album? {
        if (o == null) return null
        val id = o.optString("id")
        val name = o.optString("name")
        if (name.isEmpty()) return null
        val artistsArr = o.optJSONArray("artists")
        val names = ArrayList<String>()
        if (artistsArr != null) {
            for (i in 0 until artistsArr.length()) {
                val n = artistsArr.optJSONObject(i)?.optString("name").orEmpty()
                if (n.isNotEmpty()) names.add(n)
            }
        }
        return Album(
            id = id,
            uri = o.optString("uri").ifEmpty { if (id.isNotEmpty()) "spotify:album:$id" else "" },
            name = name,
            artist = if (names.isEmpty()) "Unknown artist" else names.joinToString(", "),
            artUrl = firstImage(o.optJSONArray("images")),
            releaseDate = o.optString("release_date"),
            totalTracks = o.optInt("total_tracks", 0),
            colorHex = Json.optStringOrNull(o, "color")
        )
    }

    fun parsePlaylist(o: JSONObject?): Playlist? {
        if (o == null) return null
        val id = o.optString("id")
        val name = o.optString("name")
        if (name.isEmpty()) return null
        return Playlist(
            id = id,
            uri = o.optString("uri").ifEmpty { if (id.isNotEmpty()) "spotify:playlist:$id" else "" },
            name = name,
            owner = o.optJSONObject("owner")?.optString("display_name").orEmpty(),
            artUrl = firstImage(o.optJSONArray("images")),
            trackCount = o.optJSONObject("tracks")?.optInt("total", 0) ?: o.optInt("total_tracks", 0),
            description = o.optString("description"),
            colorHex = Json.optStringOrNull(o, "color")
        )
    }

    /** Parses a track object sent by the native playback engine. */
    fun parseEngineTrack(o: JSONObject?): Track? {
        if (o == null || o == JSONObject.NULL) return null
        fun str(key: String): String = if (o.isNull(key)) "" else o.optString(key)
        val title = str("title")
        if (title.isEmpty()) return null
        val uri = str("uri")
        val id = str("id").ifEmpty { uri.removePrefix("spotify:track:") }
        return Track(
            id = id,
            uri = uri,
            title = title,
            artist = str("artist").ifEmpty { "Unknown artist" },
            artistId = str("artistId"),
            album = str("album"),
            albumId = str("albumId"),
            artUrl = str("artUrl"),
            durationMs = o.optLong("durationMs", 0L),
            explicit = o.optBoolean("explicit", false),
            colorHex = optStringOrNull(o, "colorHex"),
            uid = optStringOrNull(o, "uid").orEmpty(),
            queueGroup = str("queueGroup"),
            queueFixed = o.optBoolean("queueFixed", false)
        )
    }

    fun parseTrackList(arr: JSONArray?): List<Track> {
        if (arr == null) return emptyList()
        val out = ArrayList<Track>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val t = if (item.has("track")) parseTrack(item) else parseTrack(item)
            if (t != null) out.add(t)
        }
        return out
    }

    fun parseLrc(text: String): List<LyricLine> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<LyricLine>()
        val tag = Regex("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
        for (raw in text.lines()) {
            val matches = tag.findAll(raw).toList()
            if (matches.isEmpty()) continue
            val content = raw.substring(matches.last().range.last + 1).trim()
            if (content.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val frac = when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                out.add(LyricLine(min * 60_000 + sec * 1000 + frac, content))
            }
        }
        out.sortBy { it.timeMs }
        return out
    }

    fun formatTime(ms: Long): String {
        val totalSec = if (ms < 0) 0 else ms / 1000
        val m = totalSec / 60
        val s = totalSec % 60
        return "%d:%02d".format(m, s)
    }
}
