package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Plain on-device UI state (not secrets): demo flag, login settings, likes,
 * downloads metadata, recent searches, sleep timer and the last tab.
 */
class Store(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences("rustify_store", Context.MODE_PRIVATE)

    // Demo preview is a signed-out-only browsing mode. It lives in memory only,
    // so a stale flag can never survive a restart or override a real sign-in.
    @Volatile
    private var demo = false

    var demoMode: Boolean
        get() = demo
        set(value) { demo = value }

    init {
        // Drop the old persisted demo flag from earlier versions.
        if (prefs.contains("demo")) prefs.edit().remove("demo").apply()
    }

    var clientId: String
        get() = prefs.getString("client_id", "") ?: ""
        set(value) = prefs.edit().putString("client_id", value).apply()

    var redirectUri: String
        get() = prefs.getString("redirect_uri", DEFAULT_REDIRECT) ?: DEFAULT_REDIRECT
        set(value) = prefs.edit().putString("redirect_uri", value).apply()

    var lastTab: Int
        get() = prefs.getInt("last_tab", 0)
        set(value) = prefs.edit().putInt("last_tab", value.coerceIn(0, 3)).apply()

    var sleepEndWallMs: Long
        get() = prefs.getLong("sleep_end", 0L)
        set(value) = prefs.edit().putLong("sleep_end", value).apply()

    var sleepMinutes: Int
        get() = prefs.getInt("sleep_minutes", 0)
        set(value) = prefs.edit().putInt("sleep_minutes", value).apply()

    var likedIds: MutableSet<String>
        get() = HashSet(prefs.getStringSet("liked_ids", emptySet()) ?: emptySet())
        set(value) = prefs.edit().putStringSet("liked_ids", HashSet(value)).apply()

    var demoLikedIds: MutableSet<String>
        get() = HashSet(prefs.getStringSet("demo_liked_ids", emptySet()) ?: emptySet())
        set(value) = prefs.edit().putStringSet("demo_liked_ids", HashSet(value)).apply()

    var downloadIds: MutableSet<String>
        get() = HashSet(prefs.getStringSet("download_ids", emptySet()) ?: emptySet())
        set(value) = prefs.edit().putStringSet("download_ids", HashSet(value)).apply()

    var recentSearches: List<String>
        get() = prefs.getString("recent_searches", "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
        set(value) = prefs.edit().putString("recent_searches", value.take(8).joinToString("\n")).apply()

    fun addRecentSearch(q: String) {
        val query = q.trim()
        if (query.isEmpty()) return
        recentSearches = (listOf(query) + recentSearches.filter { !it.equals(query, true) }).take(8)
    }

    // ---- Downloads (pinned audio in files/audio/pinned plus track metadata, artwork and lyrics) ----

    fun downloadsDir(): File = File(appContext.filesDir, "downloads").apply { mkdirs() }

    private fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)

    fun saveDownload(track: Track, lyrics: Lyrics?, artFile: File?): Boolean {
        return try {
            val json = JSONObject()
                .put("id", track.id).put("uri", track.uri).put("title", track.title)
                .put("artist", track.artist).put("artistId", track.artistId)
                .put("album", track.album).put("albumId", track.albumId)
                .put("artUrl", track.artUrl).put("durationMs", track.durationMs)
                .put("explicit", track.explicit).put("colorHex", track.colorHex ?: "")
                .put("demo", track.demo)
                .put("artFile", artFile?.absolutePath ?: "")
                .put("savedAt", System.currentTimeMillis())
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
                        demo = o.optBoolean("demo")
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

    companion object {
        const val DEFAULT_REDIRECT = "rustifymobile://callback"
    }
}
