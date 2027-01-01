package io.github.twinighted.rustifymobile.core

import org.json.JSONObject

/**
 * Builds the real Rich Presence payload from the user's "Discord card" settings
 * and the real playing song. Discord shows a Listening card as:
 *
 *   Listening to <name>      (top line; Discord adds "Listening to ")
 *   <details>                (song / artist line)
 *   <state>                  (optional album line)
 *
 * The user's line template fills <name>. If it already starts with
 * "Listening to ", that prefix is not repeated. Song, artist and album always
 * come from the real track. Nothing here invents listening data.
 */
object DiscordCard {
    data class Options(
        val lineTemplate: String,
        val order: String,
        val joinWords: String,
        val showAlbum: Boolean,
        val showProgress: Boolean,
        val coverArt: Boolean,
        val idleText: String
    )

    data class Payload(
        /** Activity name sent to Discord (without the "Listening to " prefix Discord adds). */
        val name: String,
        val details: String,
        val state: String,
        val largeImage: String,
        val largeText: String,
        val startSec: Long,
        val endSec: Long,
        /** Full top line as Discord shows it, for the Settings preview. */
        val previewTop: String,
        /** True when this is the paused/stopped idle card instead of a real song. */
        val idle: Boolean,
        /** Short description for the honest status text. */
        val label: String
    )

    private val songRe = Regex("\\{song\\}", RegexOption.IGNORE_CASE)
    private val artistRe = Regex("\\{artist\\}", RegexOption.IGNORE_CASE)
    private val albumRe = Regex("\\{album\\}", RegexOption.IGNORE_CASE)
    private const val LISTENING_PREFIX = "Listening to "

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
            coverArt = o?.optBoolean("discord_cover_art", true) ?: true,
            idleText = clean("discord_idle_text", "", 120)
        )
    }

    fun expand(template: String, song: String, artist: String, album: String): String =
        template
            .replace(songRe, song)
            .replace(artistRe, artist)
            .replace(albumRe, album)
            .trim()

    /** Discord adds "Listening to " to the activity name; keep it from being doubled. */
    private fun stripListeningPrefix(text: String): String {
        val t = text.trim()
        return if (t.regionMatches(0, LISTENING_PREFIX, 0, LISTENING_PREFIX.length, ignoreCase = true)) {
            t.substring(LISTENING_PREFIX.length).trim()
        } else t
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
     * Builds a payload for the real track, or the idle card when paused/stopped
     * and idle text is set. Returns null when nothing should be shown (cleared).
     */
    fun build(o: Options, track: Track?, playing: Boolean, positionMs: Long, nowMs: Long = System.currentTimeMillis()): Payload? {
        val song = track?.title.orEmpty().trim()
        val artist = track?.artist.orEmpty().trim()
        val album = track?.album.orEmpty().trim()
        if (track == null || !playing) {
            val idleTemplate = o.idleText.trim()
            if (idleTemplate.isEmpty()) return null
            val expanded = expand(idleTemplate, song, artist, album)
            if (expanded.isEmpty()) return null
            val nm = field(stripListeningPrefix(expanded)).ifEmpty { "Spotify" }
            val detail = field(expanded)
            if (detail.isEmpty()) return null
            return Payload(
                name = nm,
                details = detail,
                state = "",
                largeImage = "",
                largeText = "",
                startSec = 0L,
                endSec = 0L,
                previewTop = LISTENING_PREFIX + nm.trim(),
                idle = true,
                label = "idle card \"${expanded.take(40)}\""
            )
        }
        if (song.isEmpty()) return null
        val expandedLine = expand(o.lineTemplate, song, artist, album)
        val nm = field(stripListeningPrefix(expandedLine)).ifEmpty { field(song) }.ifEmpty { "Spotify" }
        val details = field(artistLine(o, song, artist))
        if (details.isEmpty()) return null
        val state = if (o.showAlbum && album.isNotEmpty()) field(album) else ""
        val cover = if (o.coverArt && track.artUrl.startsWith("https://") && track.artUrl.length <= 300) track.artUrl else ""
        val largeText = if (cover.isNotEmpty()) field(song) else ""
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
            name = nm,
            details = details,
            state = state,
            largeImage = cover,
            largeText = largeText,
            startSec = startSec,
            endSec = endSec,
            previewTop = LISTENING_PREFIX + nm.trim(),
            idle = false,
            label = "Listening to ${song.take(60)}" + if (artist.isNotEmpty()) " · ${artist.take(40)}" else ""
        )
    }
}
