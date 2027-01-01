package io.github.twinighted.rustifymobile.core

import org.json.JSONObject

/**
 * Builds the real Rich Presence payload from the user's "Discord card" settings
 * and the real playing song. The gateway activity type is Listening (2) and
 * the activity name is Spotify, so Discord writes the heading itself:
 *
 *   Listening to Spotify        (card heading; Spotify + activity type 2)
 *   <details>                   (song title)
 *   <state>                     (artists joined with ", ")
 *
 * The activity sets status_display_type to STATE (1), so the Discord member
 * list shows "Listening to <artist>" next to the note instead of just the app
 * name. The card is cleared with an empty activities array when playback stops
 * or pauses.
 *
 * The card keeps the song on the first line and the artists below it, like the
 * official Spotify card. When the cover setting is on and the track has a valid
 * HTTPS cover URL of 1..300 characters, it is sent as the activity's large image
 * URL; otherwise no large image is sent and Discord shows the app icon.
 */
object DiscordCard {
    data class Options(
        val lineTemplate: String,
        val order: String,
        val joinWords: String,
        val showAlbum: Boolean,
        val showProgress: Boolean,
        val showCoverArt: Boolean
    )

    data class Payload(
        /** First line under the heading: song title. */
        val details: String,
        /** Second line: artists joined with ", ". */
        val state: String,
        val startSec: Long,
        val endSec: Long,
        /** External HTTPS cover URL for the gateway activity large image, or empty for the app icon. */
        val largeImage: String,
        /** Top line as Discord shows it, for the Settings preview. */
        val previewTop: String,
        /** Short description for the honest status text. */
        val label: String
    )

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
            showCoverArt = o?.optBoolean("discord_cover_art", true) ?: true
        )
    }

    /** The gateway activity large image URL is sent only when it is HTTPS and 1..300 characters. */
    fun usableCoverUrl(raw: String): String {
        val url = raw.trim()
        if (url.length !in 1..300 || !url.startsWith("https://")) return ""
        if (url.any { it.isISOControl() || it.isWhitespace() || it == '"' || it == '\\' }) return ""
        return url
    }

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
     * Builds a payload for the real playing track. Returns null when paused,
     * stopped or no track is loaded, so the card is cleared fully.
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
        val previewTop = if (appId == DISCORD_DEFAULT_APP_ID) "Listening to Spotify" else "Listening to <Discord app name>"
        val song = track?.title.orEmpty().trim()
        val artist = track?.artist.orEmpty().filter { !it.isISOControl() }.trim()
        val album = track?.album.orEmpty().trim()
        if (!playing || track == null || song.isEmpty()) return null
        val detail = field(song)
        if (detail.isEmpty()) return null
        val state = field(artist)
        var startSec = 0L
        var endSec = 0L
        // Timestamps run while playing; pause/stop returns null above and clears the card.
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
            label = "Listening to " + song.take(60) +
                if (artist.isNotEmpty()) " · ${artist.take(40)}" else ""
        )
    }
}
