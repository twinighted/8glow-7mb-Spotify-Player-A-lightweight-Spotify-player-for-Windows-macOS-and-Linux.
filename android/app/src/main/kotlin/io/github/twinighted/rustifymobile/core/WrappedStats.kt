package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** One song row in the local listening stats. */
data class WrappedSong(
    val id: String,
    val title: String,
    val artist: String,
    val artUrl: String,
    val minutes: Double,
    val plays: Int
)

/** One artist row aggregated from the local listening stats. */
data class WrappedArtist(val name: String, val minutes: Double, val plays: Int)

/** One bar of the simple listening graph. */
data class WrappedDay(val dayOfYearOrLabel: String, val minutes: Double)

/** Totals and top lists for one chosen period. */
data class WrappedSnapshot(
    val totalMinutes: Double,
    val totalPlays: Int,
    val averageSystemVolumePercent: Int,
    val topSongs: List<WrappedSong>,
    val topArtists: List<WrappedArtist>,
    val days: List<WrappedDay>,
    val uniqueSongs: Int = 0,
    val uniqueArtists: Int = 0
)

/**
 * Local listening statistics ("Wrapped") kept on this phone only.
 *
 * No account, no server and no background timer. The controller calls [onPlayStarted]
 * and [onPlayStopped] on real playback changes and [tick] from the visible playing
 * ticker; only [tick] adds whole played seconds, so paused, hidden or stopped playback
 * adds nothing and costs no CPU. The file is compact: recent daily rows are kept for
 * about 13 months, older days roll into monthly totals, and months older than three
 * years roll into one small archive total. Disk writes are atomic and serialized on
 * one daemon thread.
 */
object WrappedStats {
    private const val FILE_NAME = "wrapped-stats.json"
    // v2 counts whole played seconds only while the visible ticker is running and puts
    // each second into the real local day. v1 files had inflated minutes and one-day
    // buckets, so they are reset once on load instead of being carried forward.
    private const val VERSION = 2
    private const val KEEP_DAYS = 400L
    private const val KEEP_MONTHS = 36L
    private const val VOLUME_SAMPLE_EVERY_MS = 15_000L
    private const val MAX_FILE_BYTES = 8L * 1024L * 1024L
    private const val MAX_DAY_MS = 24L * 60L * 60L * 1000L
    private const val TICK_SAVE_EVERY_SECONDS = 30
    // Caps keep a heavy listener's file around 1–2 MB per year instead of growing
    // without limit. Top songs of a day/month still survive; only tiny tail entries go.
    private const val MAX_SONGS_PER_DAY = 18
    private const val MAX_SONGS_PER_MONTH = 60
    private const val MAX_ARCHIVE_SONGS = 300
    private const val OTHER_ID = "__other__"

    private class SongAgg(
        var title: String = "",
        var artist: String = "",
        var art: String = "",
        var ms: Long = 0L,
        var plays: Int = 0,
        var volSum: Long = 0L,
        var volCount: Int = 0
    )

    private class DayAgg {
        val songs = HashMap<String, SongAgg>()
    }

    private class MonthAgg {
        var ms: Long = 0L
        var plays: Int = 0
        var volSum: Long = 0L
        var volCount: Int = 0
        val songs = HashMap<String, SongAgg>()
    }

    private class Totals {
        var ms: Long = 0L
        var plays: Int = 0
        var volSum: Long = 0L
        var volCount: Int = 0
    }

    private class ArtistAgg(var minutes: Double = 0.0, var plays: Int = 0)

    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rustify-wrapped").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null
    private var metaPrefs: SharedPreferences? = null
    private var file: File? = null
    private var loaded = false
    private val days = HashMap<String, DayAgg>()
    private val months = HashMap<String, MonthAgg>()
    private val archive = Totals()
    /** Minutes per archived month (older than the kept month window), for the All graph. */
    private val history = HashMap<String, Long>()
    /** Top songs from months rolled into the archive, so All-time top lists keep old favourites. */
    private val archiveSongs = HashMap<String, SongAgg>()

    private var current: Track? = null
    private var active = false
    private var lastTickElapsed = 0L
    private var pendingMs = 0L
    private var secondsSinceSave = 0
    private var lastVolumeElapsed = 0L
    private var currentDayKey = ""
    private var dirty = false
    private var lastPlayKey = ""

    /** Loads the compact stats file once. Safe to call more than once. */
    fun init(context: Context) {
        synchronized(lock) {
            if (appContext == null) appContext = context.applicationContext
            if (file == null) file = File(appContext!!.filesDir, FILE_NAME)
            if (metaPrefs == null) {
                metaPrefs = appContext!!.getSharedPreferences("wrapped_meta", Context.MODE_PRIVATE)
                if (lastPlayKey.isEmpty()) lastPlayKey = metaPrefs?.getString("last_play_key", "").orEmpty()
                metaPrefs?.edit()?.remove("playing")?.apply()
            }
            if (!loaded) {
                loaded = true
                loadLocked()
            }
        }
    }

    /**
     * Writes already counted playing seconds now and discards the partial tick.
     * Called when the app goes to the background; it never adds a hidden gap and
     * does not start a timer or keep anything awake.
     */
    fun flush() {
        synchronized(lock) {
            if (!ensureReadyLocked()) return
            // Only saves what the real playback ticks already counted; it never adds a
            // wall-clock gap for hidden, paused or sleeping time.
            if (active) {
                lastTickElapsed = SystemClock.elapsedRealtime()
                pendingMs = 0L
            }
            if (dirty) {
                persistAsyncLocked()
            }
        }
    }

    /**
     * Call when a song really starts playing. Adds one play unless this is a resume or
     * a process restart while the same song is still playing, stores the song details
     * and records the phone's system media volume.
     */
    fun onPlayStarted(track: Track, newPlay: Boolean = true) {
        synchronized(lock) {
            if (!ensureReadyLocked()) return
            val now = SystemClock.elapsedRealtime()
            val today = LocalDate.now()
            rollOldLocked(today)
            val key = today.toString()
            val id = songId(track)
            // Resume of the same song in the same process is one play. A fresh start,
            // a natural end or a reset counts as a new play (process death stops audio).
            val sameResume = !newPlay && lastPlayKey == id
            current = track
            currentDayKey = key
            active = true
            pendingMs = 0L
            lastTickElapsed = now
            metaPrefs?.edit()?.putString("last_play_key", id)?.apply()
            if (!sameResume) {
                lastPlayKey = id
                val day = days.getOrPut(key) { DayAgg() }
                val song = day.songs.getOrPut(id) { SongAgg() }
                song.title = track.title
                song.artist = track.artist
                song.art = track.artUrl
                song.plays += 1
                trimSongs(day.songs, id, MAX_SONGS_PER_DAY)
                dirty = true
                // Save the play count right away, off the main thread.
                persistAsyncLocked()
            }
            val vol = systemVolumePercent()
            if (vol >= 0) {
                val day = days.getOrPut(key) { DayAgg() }
                val song = day.songs.getOrPut(id) { SongAgg() }
                song.volSum += vol.toLong()
                song.volCount += 1
                lastVolumeElapsed = now
                dirty = true
            }
        }
    }

    /**
     * Keeps a map bounded while never dropping the song currently being played.
     * Trimmed tail minutes/plays fold into one "Other songs" row so the sum of song
     * minutes still equals the stored period totals and day bars.
     */
    private fun trimSongs(songs: HashMap<String, SongAgg>, keepId: String, max: Int) {
        if (songs.size <= max) return
        val hasOther = OTHER_ID in songs
        val excess = if (hasOther) songs.size - max else songs.size - (max - 1)
        val victims = songs.entries
            .filter { it.key != keepId && it.key != OTHER_ID }
            .sortedBy { it.value.ms }
            .take(excess.coerceAtLeast(1))
        if (victims.isEmpty()) return
        val other = songs.getOrPut(OTHER_ID) { SongAgg(title = "Other songs", artist = "Various artists") }
        other.title = "Other songs"
        other.artist = "Various artists"
        other.art = ""
        for (v in victims) {
            songs.remove(v.key)
            other.ms += v.value.ms
            other.plays += v.value.plays
            other.volSum += v.value.volSum
            other.volCount += v.value.volCount
        }
    }

    /** Call when playback pauses, stops, switches song or the app goes hidden. */
    fun onPlayStopped() {
        synchronized(lock) {
            if (!ensureReadyLocked()) return
            active = false
            current = null
            currentDayKey = ""
            pendingMs = 0L
            lastTickElapsed = 0L
            if (dirty) {
                persistAsyncLocked()
            }
        }
    }

    /** Adds real playing time since the last mark in memory only. Cheap; called by the visible ticker only. */
    fun tick() {
        synchronized(lock) {
            if (!ensureReadyLocked() || !active) return
            val now = SystemClock.elapsedRealtime()
            val delta = now - lastTickElapsed
            lastTickElapsed = now
            // A gap longer than one and a half ticks means the ticker was stopped
            // (hidden, screen off, pause or Doze): never count that gap as listening.
            if (delta in 0L..1_500L) {
                pendingMs += delta
                while (pendingMs >= 1_000L) {
                    pendingMs -= 1_000L
                    addSecondLocked()
                }
            } else {
                pendingMs = 0L
            }
            if (secondsSinceSave >= TICK_SAVE_EVERY_SECONDS) {
                secondsSinceSave = 0
                if (dirty) persistAsyncLocked()
            }
            if (now - lastVolumeElapsed >= VOLUME_SAMPLE_EVERY_MS) {
                lastVolumeElapsed = now
                val track = current
                if (track != null) {
                    val day = days.getOrPut(currentDayKey) { DayAgg() }
                    val song = day.songs.getOrPut(songId(track)) { SongAgg() }
                    val vol = systemVolumePercent()
                    if (vol >= 0) {
                        song.volSum += vol.toLong()
                        song.volCount += 1
                        dirty = true
                    }
                }
            }
            // Disk saves are batched: on a real song change, pause/stop, hide and
            // once every 30 counted seconds while a song is playing.
        }
    }

    /** Snapshot for period: "week" (7 days), "month" (30 days), "year" (12 calendar months) or "all". */
    fun snapshot(period: String): WrappedSnapshot {
        synchronized(lock) {
            if (!ensureReadyLocked()) return emptySnapshot()
            val today = LocalDate.now()
            rollOldLocked(today)
            val zone = ZoneId.systemDefault()
            val mode = when (period) {
                "week", "month", "year", "all" -> period
                else -> "all"
            }
            val cutoff: Long? = when (mode) {
                "week" -> today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
                "month" -> today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
                // Exactly the 12 calendar months drawn by the year graph.
                "year" -> YearMonth.from(today).minusMonths(11).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                else -> null
            }

            var totalMs = 0L
            var totalPlays = 0
            var volSum = 0L
            var volCount = 0
            val songsMap = HashMap<String, SongAgg>()
            val artistMap = HashMap<String, ArtistAgg>()
            val dayMsMap = HashMap<String, Long>()

            fun addSong(id: String, source: SongAgg) {
                val target = songsMap.getOrPut(id) { SongAgg() }
                if (target.title.isBlank()) target.title = source.title
                if (target.artist.isBlank()) target.artist = source.artist
                if (target.art.isBlank()) target.art = source.art
                target.ms += source.ms
                target.plays += source.plays
                target.volSum += source.volSum
                target.volCount += source.volCount
            }

            fun addArtist(artistName: String, ms: Long, plays: Int) {
                val name = artistName.substringBefore(',').trim().ifEmpty { "Unknown artist" }
                val a = artistMap.getOrPut(name) { ArtistAgg() }
                a.minutes += ms / 60_000.0
                a.plays += plays
            }

            for ((key, day) in days) {
                val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: continue
                val millis = date.atStartOfDay(zone).toInstant().toEpochMilli()
                if (cutoff != null && millis < cutoff) continue
                var dMs = 0L
                for ((id, song) in day.songs) {
                    if (song.ms <= 0L && song.plays <= 0) continue
                    totalMs += song.ms
                    totalPlays += song.plays
                    volSum += song.volSum
                    volCount += song.volCount
                    dMs += song.ms
                    addSong(id, song)
                    addArtist(song.artist, song.ms, song.plays)
                }
                dayMsMap[key] = dMs
            }

            // Older months are only stored when they are older than the daily window. They
            // are included for All time; the week/month/year views are fully covered by days.
            if (cutoff == null) {
                for (month in months.values) {
                    totalMs += month.ms
                    totalPlays += month.plays
                    volSum += month.volSum
                    volCount += month.volCount
                    for ((id, song) in month.songs) {
                        addSong(id, song)
                        addArtist(song.artist, song.ms, song.plays)
                    }
                }
                for ((id, song) in archiveSongs) {
                    addSong(id, song)
                    addArtist(song.artist, song.ms, song.plays)
                }
                totalMs += archive.ms
                totalPlays += archive.plays
                volSum += archive.volSum
                volCount += archive.volCount
            }

            val uniqueSongs = songsMap.size
            val uniqueArtists = artistMap.size
            val topSongs = songsMap.entries
                .map { (id, s) ->
                    WrappedSong(
                        id = id,
                        title = s.title.ifBlank { "Unknown song" },
                        artist = s.artist.ifBlank { "Unknown artist" },
                        artUrl = s.art,
                        minutes = s.ms / 60_000.0,
                        plays = s.plays
                    )
                }
                .sortedWith(compareByDescending<WrappedSong> { it.minutes }.thenByDescending { it.plays }.thenBy { it.title })
                .take(20)

            val topArtists = artistMap.entries
                .map { (name, a) -> WrappedArtist(name, a.minutes, a.plays) }
                .sortedWith(compareByDescending<WrappedArtist> { it.minutes }.thenByDescending { it.plays }.thenBy { it.name })
                .take(20)

            val graphDays = buildGraph(mode, today, dayMsMap, months)
            val avgVolume = if (volCount > 0) (volSum.toDouble() / volCount).roundToInt().coerceIn(0, 100) else 0
            return WrappedSnapshot(
                totalMinutes = totalMs / 60_000.0,
                totalPlays = totalPlays,
                averageSystemVolumePercent = avgVolume,
                topSongs = topSongs,
                topArtists = topArtists,
                days = graphDays,
                uniqueSongs = uniqueSongs,
                uniqueArtists = uniqueArtists
            )
        }
    }

    /** Clears the saved "last play" key so the next run of the same song counts as a new play. */
    fun resetPlayKey() {
        synchronized(lock) {
            lastPlayKey = ""
            metaPrefs?.edit()?.remove("last_play_key")?.remove("playing")?.apply()
        }
    }

    /** Deletes all local listening stats. */
    fun clear() {
        synchronized(lock) {
            lastPlayKey = ""
            metaPrefs?.edit()?.remove("last_play_key")?.remove("playing")?.apply()
            days.clear()
            months.clear()
            history.clear()
            archiveSongs.clear()
            archive.ms = 0L
            archive.plays = 0
            archive.volSum = 0L
            archive.volCount = 0
            current = null
            active = false
            currentDayKey = ""
            pendingMs = 0L
            lastTickElapsed = 0L
            secondsSinceSave = 0
            dirty = false
            runCatching { file?.delete() }
        }
    }

    // ---- Internals ----

    private fun emptySnapshot() = WrappedSnapshot(
        totalMinutes = 0.0,
        totalPlays = 0,
        averageSystemVolumePercent = 0,
        topSongs = emptyList(),
        topArtists = emptyList(),
        days = emptyList()
    )

    private fun ensureReadyLocked(): Boolean {
        if (!loaded) {
            val c = appContext ?: return false
            file = File(c.filesDir, FILE_NAME)
            loaded = true
            loadLocked()
        }
        return file != null
    }

    private fun songId(track: Track): String = track.id.ifEmpty { track.uri }.ifEmpty { track.title }

    /** Adds one really played second to the current song and today's local date. */
    private fun addSecondLocked() {
        val track = current ?: return
        val today = LocalDate.now()
        val key = today.toString()
        if (key != currentDayKey) {
            rollOldLocked(today)
            currentDayKey = key
        }
        val day = days.getOrPut(key) { DayAgg() }
        var dayMs = 0L
        for (s in day.songs.values) dayMs += s.ms
        if (dayMs >= MAX_DAY_MS) return
        val id = songId(track)
        val song = day.songs.getOrPut(id) { SongAgg() }
        if (song.title.isBlank()) song.title = track.title
        if (song.artist.isBlank()) song.artist = track.artist
        if (song.art.isBlank()) song.art = track.artUrl
        song.ms = (song.ms + 1_000L).coerceAtMost(MAX_DAY_MS)
        dirty = true
        secondsSinceSave += 1
    }

    private fun systemVolumePercent(): Int {
        val c = appContext ?: return -1
        return runCatching {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return@runCatching -1
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((cur.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        }.getOrDefault(-1)
    }

    private fun rollOldLocked(today: LocalDate) {
        val cutoff = today.minusDays(KEEP_DAYS).toString()
        val oldDays = days.keys.filter { it < cutoff }.sorted()
        for (key in oldDays) {
            val day = days.remove(key) ?: continue
            val monthKey = runCatching { YearMonth.from(LocalDate.parse(key)).toString() }.getOrNull() ?: continue
            val month = months.getOrPut(monthKey) { MonthAgg() }
            for ((id, s) in day.songs) {
                month.ms += s.ms
                month.plays += s.plays
                month.volSum += s.volSum
                month.volCount += s.volCount
                val target = month.songs.getOrPut(id) { SongAgg(s.title, s.artist, s.art) }
                if (target.title.isBlank()) target.title = s.title
                if (target.artist.isBlank()) target.artist = s.artist
                if (target.art.isBlank()) target.art = s.art
                target.ms += s.ms
                target.plays += s.plays
                target.volSum += s.volSum
                target.volCount += s.volCount
            }
            trimSongs(month.songs, "", MAX_SONGS_PER_MONTH)
            dirty = true
        }
        val monthCutoff = YearMonth.from(today).minusMonths(KEEP_MONTHS).toString()
        val oldMonths = months.keys.filter { it < monthCutoff }.sorted()
        for (key in oldMonths) {
            val month = months.remove(key) ?: continue
            history[key] = (history[key] ?: 0L) + month.ms
            for ((id, s) in month.songs) {
                val target = archiveSongs.getOrPut(id) { SongAgg(s.title, s.artist, s.art) }
                if (target.title.isBlank()) target.title = s.title
                if (target.artist.isBlank()) target.artist = s.artist
                if (target.art.isBlank()) target.art = s.art
                target.ms += s.ms
                target.plays += s.plays
                target.volSum += s.volSum
                target.volCount += s.volCount
            }
            trimSongs(archiveSongs, "", MAX_ARCHIVE_SONGS)
            archive.ms += month.ms
            archive.plays += month.plays
            archive.volSum += month.volSum
            archive.volCount += month.volCount
            dirty = true
        }
    }

    private fun buildGraph(
        mode: String,
        today: LocalDate,
        dayMsMap: Map<String, Long>,
        allMonths: Map<String, MonthAgg>
    ): List<WrappedDay> {
        val out = ArrayList<WrappedDay>()
        fun minutesOf(ms: Long): Double = ms / 60_000.0
        when (mode) {
            "week" -> {
                for (back in 6 downTo 0) {
                    val date = today.minusDays(back.toLong())
                    val key = date.toString()
                    val label = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
                    out.add(WrappedDay(label, minutesOf(dayMsMap[key] ?: 0L)))
                }
            }
            "month" -> {
                for (back in 29 downTo 0) {
                    val date = today.minusDays(back.toLong())
                    val key = date.toString()
                    out.add(WrappedDay(date.dayOfMonth.toString(), minutesOf(dayMsMap[key] ?: 0L)))
                }
            }
            "year" -> {
                val byMonth = HashMap<String, Long>()
                for ((key, ms) in dayMsMap) {
                    val ym = key.take(7)
                    byMonth[ym] = (byMonth[ym] ?: 0L) + ms
                }
                val current = YearMonth.from(today)
                for (back in 11 downTo 0) {
                    val ym = current.minusMonths(back.toLong())
                    val key = ym.toString()
                    val label = ym.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
                    out.add(WrappedDay(label, minutesOf(byMonth[key] ?: 0L)))
                }
            }
            "all" -> {
                // All saved history: recent days, kept months and archived months grouped by year.
                val byMonth = HashMap<String, Long>()
                for ((key, ms) in dayMsMap) {
                    val ym = key.take(7)
                    byMonth[ym] = (byMonth[ym] ?: 0L) + ms
                }
                for ((key, month) in allMonths) {
                    byMonth[key] = (byMonth[key] ?: 0L) + month.ms
                }
                for ((key, ms) in history) {
                    byMonth[key] = (byMonth[key] ?: 0L) + ms
                }
                val byYear = HashMap<Int, Long>()
                for ((key, ms) in byMonth) {
                    val year = key.take(4).toIntOrNull() ?: continue
                    byYear[year] = (byYear[year] ?: 0L) + ms
                }
                val firstYear = byYear.keys.minOrNull() ?: today.year
                val lastYear = maxOf(today.year, byYear.keys.maxOrNull() ?: today.year)
                for (year in firstYear..lastYear) {
                    out.add(WrappedDay(year.toString(), minutesOf(byYear[year] ?: 0L)))
                }
            }
        }
        return out
    }

    private fun loadLocked() {
        days.clear()
        months.clear()
        history.clear()
        archiveSongs.clear()
        archive.ms = 0L
        archive.plays = 0
        archive.volSum = 0L
        archive.volCount = 0
        val f = file ?: return
        if (!f.exists() || f.length() <= 0L || f.length() > MAX_FILE_BYTES) return
        runCatching {
            val root = JSONObject(f.readText())
            val storedVersion = root.optInt("v", 0)
            if (storedVersion != VERSION) {
                // Version 1 could inflate minutes and lump days together. Reset it once
                // and write an empty v2 file so the wrong counters are never shown again.
                if (storedVersion in 1 until VERSION) {
                    lastPlayKey = ""
                    metaPrefs?.edit()?.remove("last_play_key")?.remove("playing")?.apply()
                    runCatching { writeAtomic(f, serializeLocked()) }
                }
                return@runCatching
            }
            root.optJSONObject("archive")?.let { a ->
                archive.ms = a.optLong("ms", 0L).coerceAtLeast(0L)
                archive.plays = a.optInt("ps", 0).coerceAtLeast(0)
                archive.volSum = a.optLong("vs", 0L).coerceAtLeast(0L)
                archive.volCount = a.optInt("vc", 0).coerceAtLeast(0)
            }
            parseSongs(root.optJSONObject("archS"), archiveSongs)
            root.optJSONObject("hist")?.let { h ->
                for (key in h.keys()) {
                    if (!validMonthKey(key)) continue
                    val ms = h.optLong(key, 0L)
                    if (ms > 0L) history[key] = ms
                }
            }
            root.optJSONObject("months")?.let { m ->
                for (key in m.keys()) {
                    if (!validMonthKey(key)) continue
                    val o = m.optJSONObject(key) ?: continue
                    val month = MonthAgg()
                    month.ms = o.optLong("ms", 0L).coerceAtLeast(0L)
                    month.plays = o.optInt("ps", 0).coerceAtLeast(0)
                    month.volSum = o.optLong("vs", 0L).coerceAtLeast(0L)
                    month.volCount = o.optInt("vc", 0).coerceAtLeast(0)
                    parseSongs(o.optJSONObject("s"), month.songs)
                    if (month.ms > 0L || month.plays > 0 || month.songs.isNotEmpty()) months[key] = month
                }
            }
            root.optJSONObject("days")?.let { d ->
                for (key in d.keys()) {
                    if (!validDayKey(key)) continue
                    val o = d.optJSONObject(key) ?: continue
                    val day = DayAgg()
                    parseSongs(o.optJSONObject("s"), day.songs)
                    if (day.songs.isNotEmpty()) days[key] = day
                }
            }
        }.onFailure {
            days.clear()
            months.clear()
            history.clear()
            archiveSongs.clear()
            archive.ms = 0L
            archive.plays = 0
            archive.volSum = 0L
            archive.volCount = 0
        }
    }

    private fun parseSongs(o: JSONObject?, into: HashMap<String, SongAgg>) {
        if (o == null) return
        for (id in o.keys()) {
            val so = o.optJSONObject(id) ?: continue
            val s = SongAgg(
                title = so.optString("t"),
                artist = so.optString("a"),
                art = so.optString("i"),
                ms = so.optLong("ms", 0L).coerceIn(0L, MAX_DAY_MS),
                plays = so.optInt("p", 0).coerceAtLeast(0),
                volSum = so.optLong("vs", 0L).coerceAtLeast(0L),
                volCount = so.optInt("vc", 0).coerceAtLeast(0)
            )
            if (s.title.isBlank() && s.artist.isBlank()) continue
            into[id] = s
        }
    }

    private fun validDayKey(key: String): Boolean = DAY_KEY.matches(key) && runCatching { LocalDate.parse(key) }.isSuccess
    private fun validMonthKey(key: String): Boolean = MONTH_KEY.matches(key) && runCatching { YearMonth.parse(key) }.isSuccess

    private val DAY_KEY = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val MONTH_KEY = Regex("\\d{4}-\\d{2}")

    private fun persistAsyncLocked() {
        io.execute { persistNow() }
    }

    private fun persistNow() {
        val json = synchronized(lock) {
            if (!dirty) return
            dirty = false
            serializeLocked()
        }
        val f = file ?: return
        runCatching { writeAtomic(f, json) }.onFailure {
            synchronized(lock) { dirty = true }
        }
    }

    private fun serializeLocked(): String {
        val root = JSONObject()
        root.put("v", VERSION)
        val arch = JSONObject()
            .put("ms", archive.ms)
            .put("ps", archive.plays)
            .put("vs", archive.volSum)
            .put("vc", archive.volCount)
        root.put("archive", arch)
        val daysObj = JSONObject()
        for ((key, day) in days) {
            daysObj.put(key, JSONObject().put("s", songsJson(day.songs)))
        }
        root.put("days", daysObj)
        val monthsObj = JSONObject()
        for ((key, month) in months) {
            monthsObj.put(
                key,
                JSONObject()
                    .put("ms", month.ms)
                    .put("ps", month.plays)
                    .put("vs", month.volSum)
                    .put("vc", month.volCount)
                    .put("s", songsJson(month.songs))
            )
        }
        root.put("months", monthsObj)
        val histObj = JSONObject()
        for ((key, ms) in history) histObj.put(key, ms)
        root.put("hist", histObj)
        root.put("archS", songsJson(archiveSongs))
        return root.toString()
    }

    private fun songsJson(songs: Map<String, SongAgg>): JSONObject {
        val out = JSONObject()
        for ((id, s) in songs) {
            out.put(
                id,
                JSONObject()
                    .put("t", s.title)
                    .put("a", s.artist)
                    .put("i", s.art)
                    .put("ms", s.ms)
                    .put("p", s.plays)
                    .put("vs", s.volSum)
                    .put("vc", s.volCount)
            )
        }
        return out
    }

    private fun writeAtomic(target: File, text: String) {
        val parent = target.parentFile ?: target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent, target.name + ".tmp")
        tmp.writeText(text)
        val ok = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
            true
        }.getOrDefault(false)
        if (!ok) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw java.io.IOException("Could not save wrapped stats")
            }
        }
    }
}
