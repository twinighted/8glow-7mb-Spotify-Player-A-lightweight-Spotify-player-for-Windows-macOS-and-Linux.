package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Plain on-device UI state (not secrets): likes, downloads metadata, recent
 * searches, sleep timer, last tab and the widget/tile media snapshot.
 */
class Store(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences("rustify_store", Context.MODE_PRIVATE)

    init {
        // Drop old demo and removed-feature flags from earlier versions.
        prefs.edit().remove("demo").remove("demo_liked_ids").apply()
    }

    var lastTab: Int
        get() = prefs.getInt("last_tab", 0)
        set(value) = prefs.edit().putInt("last_tab", value.coerceIn(0, 3)).apply()

    /** Small cached profile name and avatar URL so the header picture survives an offline restart. */
    var profileName: String
        get() = prefs.getString("profile_name", "") ?: ""
        set(value) = prefs.edit().putString("profile_name", value.take(80)).apply()

    var profileAvatarUrl: String
        get() = prefs.getString("profile_avatar_url", "") ?: ""
        set(value) = prefs.edit().putString("profile_avatar_url", value.take(400)).apply()

    var sleepEndWallMs: Long
        get() = prefs.getLong("sleep_end", 0L)
        set(value) = prefs.edit().putLong("sleep_end", value).apply()

    var sleepMinutes: Int
        get() = prefs.getInt("sleep_minutes", 0)
        set(value) = prefs.edit().putInt("sleep_minutes", value).apply()

    /** Volume before the sleep fade, restored after stopping so the next song is audible. */
    var sleepSavedVolume: Float
        get() = prefs.getFloat("sleep_volume", 0.8f)
        set(value) = prefs.edit().putFloat("sleep_volume", value).apply()

    var likedIds: MutableSet<String>
        get() = HashSet(prefs.getStringSet("liked_ids", emptySet()) ?: emptySet())
        set(value) = prefs.edit().putStringSet("liked_ids", HashSet(value)).apply()

    var downloadIds: MutableSet<String>
        get() = HashSet(prefs.getStringSet("download_ids", emptySet()) ?: emptySet())
        set(value) = prefs.edit().putStringSet("download_ids", HashSet(value)).apply()

    var recentSearches: List<String>
        get() = prefs.getString("recent_searches", "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
        set(value) = prefs.edit().putString("recent_searches", value.take(8).joinToString("\n")).apply()

    /** True after Clear listening history, until a new song starts playing. */
    var historyCleared: Boolean
        get() = prefs.getBoolean("history_cleared", false)
        set(value) = prefs.edit().putBoolean("history_cleared", value).apply()

    /** Saved last-session playback for "Resume where you left off", as compact JSON. */
    var resumeState: String
        get() = prefs.getString("resume_state", "") ?: ""
        set(value) = prefs.edit().putString("resume_state", value.take(160_000)).apply()

    fun addRecentSearch(q: String) {
        val query = q.trim()
        if (query.isEmpty()) return
        recentSearches = (listOf(query) + recentSearches.filter { !it.equals(query, true) }).take(8)
    }

    // ---- Widget / quick settings tile snapshot (written on real playback changes only) ----

    fun writeMediaSnapshot(title: String, artist: String, artUrl: String, playing: Boolean, accent: Int, hasTrack: Boolean) {
        val o = JSONObject()
            .put("title", title)
            .put("artist", artist)
            .put("artUrl", artUrl)
            .put("playing", playing)
            .put("accent", accent)
            .put("hasTrack", hasTrack)
        prefs.edit().putString("media_snapshot", o.toString()).apply()
    }

    fun readMediaSnapshot(): JSONObject? = runCatching { JSONObject(prefs.getString("media_snapshot", "") ?: "") }.getOrNull()

    // ---- Downloads (pinned audio in files/audio/pinned plus track metadata, artwork and lyrics) ----

    fun downloadsDir(): File = File(appContext.filesDir, "downloads").apply { mkdirs() }

    private fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)

    fun saveDownload(track: Track, lyrics: Lyrics?, artFile: File?, audioBytes: Long = 0L): Boolean {
        return try {
            val json = JSONObject()
                .put("id", track.id).put("uri", track.uri).put("title", track.title)
                .put("artist", track.artist).put("artistId", track.artistId)
                .put("album", track.album).put("albumId", track.albumId)
                .put("artUrl", track.artUrl).put("durationMs", track.durationMs)
                .put("explicit", track.explicit).put("colorHex", track.colorHex ?: "")
                .put("artFile", artFile?.absolutePath ?: "")
                .put("savedAt", System.currentTimeMillis())
                .put("audioBytes", audioBytes.coerceAtLeast(0L))
            if (lyrics != null) {
                val l = JSONObject()
                    .put("instrumental", lyrics.instrumental)
                    .put("error", lyrics.error ?: "")
                    .put("language", lyrics.language)
                val synced = JSONArray()
                lyrics.synced.forEach { s ->
                    synced.put(JSONObject().put("t", s.timeMs).put("x", s.text).put("tr", s.translation))
                }
                l.put("synced", synced)
                l.put("plain", JSONArray(lyrics.plain))
                l.put("plainTranslations", JSONArray(lyrics.plainTranslations))
                json.put("lyrics", l)
            }
            // Write atomically: a crash mid-write must not leave a half-written download file.
            val target = File(downloadsDir(), safeName(track.id) + ".json")
            val tmp = File(downloadsDir(), safeName(track.id) + ".json.tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw java.io.IOException("Could not save download file")
            }
            val ids = downloadIds
            ids.add(track.id)
            downloadIds = ids
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun removeDownload(id: String) {
        runCatching {
            val f = File(downloadsDir(), safeName(id) + ".json")
            if (f.exists()) f.delete()
            val art = File(downloadsDir(), safeName(id) + ".art")
            if (art.exists()) art.delete()
        }
        val ids = downloadIds
        ids.remove(id)
        downloadIds = ids
    }

    fun artFileFor(id: String): File = File(downloadsDir(), safeName(id) + ".art")

    fun downloadedTracks(): List<Track> {
        val out = ArrayList<Track>()
        val files = downloadsDir().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return out
        for (f in files.sortedByDescending { it.lastModified() }) {
            runCatching {
                val o = JSONObject(f.readText())
                val artFile = o.optString("artFile")
                val art = if (artFile.isNotEmpty() && File(artFile).exists()) "file://$artFile" else o.optString("artUrl")
                out.add(
                    Track(
                        id = o.optString("id"), uri = o.optString("uri"), title = o.optString("title"),
                        artist = o.optString("artist"), artistId = o.optString("artistId"),
                        album = o.optString("album"), albumId = o.optString("albumId"),
                        artUrl = art, durationMs = o.optLong("durationMs"),
                        explicit = o.optBoolean("explicit"),
                        colorHex = o.optString("colorHex").takeIf { it.isNotEmpty() },
                        downloadBytes = o.optLong("audioBytes", 0L),
                        savedAtMs = o.optLong("savedAt", f.lastModified())
                    )
                )
            }
        }
        return out
    }

    fun savedLyrics(id: String): Lyrics? = runCatching {
        val f = File(downloadsDir(), safeName(id) + ".json")
        if (!f.exists()) return null
        val l = JSONObject(f.readText()).optJSONObject("lyrics") ?: return null
        val synced = ArrayList<LyricLine>()
        val arr = l.optJSONArray("synced")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                synced.add(LyricLine(o.optLong("t"), o.optString("x"), o.optString("tr")))
            }
        }
        val plain = ArrayList<String>()
        val p = l.optJSONArray("plain")
        if (p != null) for (i in 0 until p.length()) p.optString(i).takeIf { it.isNotEmpty() }?.let { plain.add(it) }
        val plainTr = ArrayList<String>()
        val tr = l.optJSONArray("plainTranslations")
        if (tr != null) for (i in 0 until tr.length()) plainTr.add(tr.optString(i))
        val err = l.optString("error")
        Lyrics(synced, plain, l.optBoolean("instrumental"), err.takeIf { it.isNotEmpty() }, plainTr, l.optString("language"))
    }.getOrNull()

    fun clearDownloads() {
        runCatching { downloadsDir().listFiles()?.forEach { it.delete() } }
        downloadIds = HashSet()
    }

    /** Home cache file lives in filesDir and is small (recent, top, playlists only). */
    fun homeCacheFile(): File = File(appContext.filesDir, "home-cache.json")

    companion object {
        const val DEFAULT_REDIRECT = "rustifymobile://callback"
    }
}
