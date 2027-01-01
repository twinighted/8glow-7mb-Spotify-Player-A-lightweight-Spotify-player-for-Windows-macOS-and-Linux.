package io.github.twinighted.rustifymobile.core

import org.json.JSONObject

/**
 * Builds the real Rich Presence payload from the user's "Discord card" settings
 * and the real playing song. The SDK uses ActivityTypes::Playing, so Discord
 * shows:
 *
 *   Playing Spotify             (top line; the app's registered name)
 *   <details>                   (line template, default "Listening to <song>")
 *   <state>                     (song/artist line and optional album)
 *
 * The visible "Listening to ..." wording lives in details so the card still
 * reads the way the user wants. Song, artist and album always come from the
 * real track. When the cover setting is on and the track has a valid HTTPS
 * cover URL of 1..300 characters, it is sent as ActivityAssets large image
 * (Discord Social SDK 1.11 allows a registered asset key or external URL);
 * otherwise Discord shows the app icon.
 */
object DiscordCard {
    data class Options(
        val lineTemplate: String,
        val order: String,
        val joinWords: String,
        val showAlbum: Boolean,
        val showProgress: Boolean,
        val showCoverArt: Boolean,
        val idleText: String
    )

    data class Payload(
        /** Main line under "Playing Spotify"; defaults to "Listening to <song>". */
        val details: String,
        /** Song and artist line, with optional album appended. */
        val state: String,
        val startSec: Long,
        val endSec: Long,
        /** External HTTPS cover URL for ActivityAssets large image, or empty for the app icon. */
        val largeImage: String,
        /** Top line as Discord shows it, for the Settings preview. */
        val previewTop: String,
        /** True when this is the paused/stopped idle card instead of a real song. */
        val idle: Boolean,
        /** Short description for the honest status text. */
        val label: String
    )

    private val songRe = Regex("\\{song\\}", RegexOption.IGNORE_CASE)
    private val artistRe = Regex("\\{artist\\}", RegexOption.IGNORE_CASE)
    private val albumRe = Regex("\\{album\\}", RegexOption.IGNORE_CASE)
    /** Reads the saved Discord card settings JSON (used by AppState and the isolated service). */
    fun optionsFromJson(o: JSONObject?): Options {
        fun clean(key: String, def: String, maxChars: Int): String {
            val raw = o?.optString(key, def) ?: def
            return raw.filter { !it.isISOControl() }.take(maxChars).trim()
        }
        return Options(
            lineTemplate = clean("discord_line_template", "Listening to {song}", 120).ifEmpty { "Listening to {song}" },
            order = if (o?.optString("discord_order", "song_first") == "artist_first") "artist_first" else "song_first",
            joinWords = clean("discord_join_words", "by", 16).ifEmpty { "by" },
            showAlbum = o?.optBoolean("discord_show_album", false) ?: false,
            showProgress = o?.optBoolean("discord_show_progress", true) ?: true,
            showCoverArt = o?.optBoolean("discord_cover_art", true) ?: true,
            idleText = clean("discord_idle_text", "", 120)
        )
    }

    /** ActivityAssets large image accepts an asset key or external URL of 1..300 chars; only HTTPS is sent. */
    fun usableCoverUrl(raw: String): String {
        val url = raw.trim()
        if (url.length !in 1..300 || !url.startsWith("https://")) return ""
        if (url.any { it.isISOControl() || it.isWhitespace() || it == '"' || it == '\\' }) return ""
        return url
    }

    fun expand(template: String, song: String, artist: String, album: String): String =
        template
            .replace(songRe, song)
            .replace(artistRe, artist)
            .replace(albumRe, album)
            .trim()

    /** Discord requires 2-128 characters for details and state; empty means "leave out". */
    private fun field(text: String): String {
        val t = text.filter { !it.isISOControl() }.trim()
        if (t.isEmpty()) return ""
        val padded = if (t.length == 1) "$t " else t
        return padded.take(128)
    }

    private fun artistLine(o: Options, song: String, artist: String): String {
        val join = o.joinWords.trim()
        val a = if (artist.isBlank()) "" else artist
        return when {
            o.order == "artist_first" -> when {
                a.isEmpty() -> song
                song.isEmpty() -> a
                join.isEmpty() -> "$a $song"
                else -> "$a $join $song"
            }
            else -> when {
                song.isEmpty() -> a
                a.isEmpty() -> song
                join.isEmpty() -> "$song $a"
                else -> "$song $join $a"
            }
        }
    }

    /**
     * Builds a payload for the real track, or the idle card when paused/stopped
     * and idle text is set. Returns null when nothing should be shown (cleared).
     */
    /** Registered Discord application name for the built-in app id; empty lets the SDK use its default. */
    fun appNameFor(appId: String): String = if (appId == DISCORD_DEFAULT_APP_ID) DISCORD_APP_NAME else ""

    fun build(
        o: Options,
        track: Track?,
        playing: Boolean,
        positionMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        appId: String = ""
    ): Payload? {
        val previewTop = if (appId == DISCORD_DEFAULT_APP_ID) "Playing Spotify" else "Playing <Discord app name>"
        val song = track?.title.orEmpty().trim()
        val artist = track?.artist.orEmpty().trim()
        val album = track?.album.orEmpty().trim()
        if (track == null || !playing) {
            val idleTemplate = o.idleText.trim()
            if (idleTemplate.isEmpty()) return null
            val expanded = expand(idleTemplate, song, artist, album)
            if (expanded.isEmpty()) return null
            val detail = field(expanded)
            if (detail.isEmpty()) return null
            return Payload(
                details = detail,
                state = "",
                startSec = 0L,
                endSec = 0L,
                largeImage = "",
                previewTop = previewTop,
                idle = true,
                label = "idle card \"${expanded.take(40)}\""
            )
        }
        if (song.isEmpty()) return null
        val expandedLine = expand(o.lineTemplate, song, artist, album).ifEmpty { "Listening to $song" }
        val detail = field(expandedLine)
        if (detail.isEmpty()) return null
        var stateText = artistLine(o, song, artist)
        if (o.showAlbum && album.isNotEmpty()) {
            stateText = if (stateText.isEmpty()) album else "$stateText · $album"
        }
        val state = field(stateText)
        var startSec = 0L
        var endSec = 0L
        if (o.showProgress && track.durationMs > 0L) {
            val nowSec = nowMs / 1000L
            val posSec = (positionMs.coerceIn(0L, track.durationMs)) / 1000L
            startSec = (nowSec - posSec).coerceAtLeast(0L)
            val totalSec = (track.durationMs / 1000L).coerceAtLeast(1L)
            endSec = startSec + totalSec
        }
        return Payload(
            details = detail,
            state = state,
            startSec = startSec,
            endSec = endSec,
            largeImage = if (o.showCoverArt) usableCoverUrl(track.artUrl) else "",
            previewTop = previewTop,
            idle = false,
            label = "Listening to ${song.take(60)}" + if (artist.isNotEmpty()) " · ${artist.take(40)}" else ""
        )
    }
}
