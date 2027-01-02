package io.github.twinighted.rustifymobile.core
import io.github.twinighted.rustifymobile.PlaybackService
import io.github.twinighted.rustifymobile.RustifyApp

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.twinighted.rustifymobile.SleepTimerReceiver
import io.github.twinighted.rustifymobile.ui.Ui
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One source of truth for playback.
 *
 * The on-device Rust playback engine owns audio. While the UI is visible AND
 * playing, its snapshot is polled; paused or hidden stops all polling. Track,
 * play, pause and seek changes in the background wake this controller through
 * a native event (no timer), so the system MediaSession, notification, widget
 * and quick-settings tile stay correct without CPU cost while idle.
 */
class PlayerController(private val app: RustifyApp) {
    interface Listener {
        fun onTrackChanged() {}
        fun onPlaybackChanged() {}
        fun onProgress() {}
        fun onLyricsChanged() {}
        fun onQueueChanged() {}
        fun onError(message: String) {}
        /** Playback failed (for example HTTP 429). The UI shows a retry card. */
        fun onPlaybackErrorChanged() {}
        /** A short one-off message that must not cover the lyrics (for example end of queue). */
        fun onNotice() {}
        /** Song palette arrived from the artwork; repaint accents and wash. */
        fun onAppearanceChanged() {}
    }

    val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    var state: PlaybackState = PlaybackState()
        private set

    @Volatile
    var lyrics: Lyrics? = null
        private set

    @Volatile
    var lyricsLoading: Boolean = false
        private set

    @Volatile
    var queue: List<Track> = emptyList()
        private set

    /** Short message for the current playback failure, or null when all is well. */
    @Volatile
    var playbackError: String? = null
        private set

    /** Latest one-off notice (for example "End of queue."). */
    @Volatile
    var notice: String? = null
        private set

    /** Real wait seconds that came with the current playback error, or 0. */
    @Volatile
    var playbackRetryAfterSecs: Long = 0L
        private set

    private var retryWaitUntilElapsed = 0L
    private var skipInFlight = false
    private var pendingSkip = 0
    private var queueExtensionCount = 0

    var visible: Boolean = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var ticking = false
    private var fetchedAtElapsed = 0L
    private var lastPollElapsed = 0L
    private var lyricsTrackId: String? = null
    private var lyricsRequestSeq = 0L
    private var sessionEpoch = 0
    private var lastErrorSerial = 0L
    private var lastEndSerial = 0L
    private var lastQueueEndSerial = 0L
    private var lastFinishedSerial = 0L
    private var wrappedPlayKey = ""
    private var lastOrder: List<Track> = emptyList()
    /** Artwork URLs kept in memory for the current song and its queue. */
    private var artUrls: Set<String> = emptySet()
    private var lastIndex: Int = 0
    private var lastLabel: String = "Queue"
    private var lastContextUri: String? = null
    private var serviceRunning = false
    /** True after a sleep-timer stop or a media Stop action: no service until an explicit play. */
    private var serviceSuppressed = false
    private var lastPushPlaying: Boolean? = null
    private var lastPushPosition: Long = 0L
    private var lastPushAccent: Int = 0
    private var lastPushTrackKey: String = ""
    private var lastObservedPosition: Long = 0L
    private var lastObservedElapsed: Long = 0L
    private var paletteTrackId: String? = null
    private var paletteWarmedFor: String? = null
    // Logging edition state (no effect on playback behavior).
    private var logPlayReqAt = 0L
    private var logPlayReqId = ""
    private var logFirstSoundKey = ""
    private var logTrackStartedAt = 0L
    private var logTrackEndedAt = 0L
    private var logStateAt = 0L
    private var logPlayMs = 0L
    private var logPauseMs = 0L
    private var logLastSeekPos = -1L
    private var logSeekCount = 0
    private var logTimingReqAt = 0L
    private var logTimingReqCount = 0
    private var logTimingRescans = 0
    private var logLastTimingTextKey = ""
    private var logSkipAt = 0L
    private var logLastError: String? = null

    private val delayedRefresh = Runnable { refreshNow() }

    /** Live equaliser levels for smooth visuals, polled lightly between full snapshots. */
    @Volatile var liveBass: Float = 0f
        private set
    @Volatile var liveMid: Float = 0f
        private set
    @Volatile var liveTreble: Float = 0f
        private set
    /** NaN while no valid tempo/phase has been measured (before lock or right after a seek). */
    @Volatile var liveBeatPhaseMs: Float = Float.NaN
        private set
    /** Whole-track pulse timing map text of the current song (empty until ready). */
    @Volatile var timingText: String = ""
        private set
    private var lastLevelPollElapsed = 0L
    private var levelPollInFlight = false
    private var timingPollInFlight = false
    private var lastTimingPollElapsed = 0L

    private fun fetchTiming(trackId: String) {
        if (timingPollInFlight || !app.nativeReady || trackId.isEmpty()) return
        timingPollInFlight = true
        logTimingReqAt = SystemClock.elapsedRealtime()
        logTimingReqCount++
        lastTimingPollElapsed = logTimingReqAt
        Repo.bg {
            val res = runCatching { Core.playerTiming() }.getOrNull()
            handler.post {
                timingPollInFlight = false
                if (res != null && res.optBoolean("ok", false) && res.optBoolean("ready", false) && state.track?.id == trackId) {
                    val map = res.optString("map", "")
                    if (map.isNotEmpty() && map != timingText) {
                        val key = trackId + "|" + map.length
                        if (logLastTimingTextKey.startsWith("$trackId|")) logTimingRescans++
                        logLastTimingTextKey = key
                        timingText = map
                        SpyLogger.event("MAP", "file_load id=$trackId bytes=${map.toByteArray().size} polls=$logTimingReqCount waitMs=${SystemClock.elapsedRealtime() - logTimingReqAt} rescans=$logTimingRescans source=saved")
                        notifyPlaybackChanged()
                    }
                }
            }
        }
    }

    private fun pollLevels() {
        if (levelPollInFlight || !app.nativeReady) return
        levelPollInFlight = true
        Repo.bg {
            val res = runCatching { Core.playerLevels() }.getOrNull()
            handler.post {
                levelPollInFlight = false
                if (res != null && res.optBoolean("ok", false) && res.optBoolean("active", false) && state.isPlaying) {
                    liveBass = res.optDouble("bass", 0.0).toFloat().coerceIn(0f, 1f)
                    liveMid = res.optDouble("mid", 0.0).toFloat().coerceIn(0f, 1f)
                    liveTreble = res.optDouble("treble", 0.0).toFloat().coerceIn(0f, 1f)
                    val liveBpm = res.optDouble("bpm", 0.0)
                    liveBeatPhaseMs = if (liveBpm.isFinite() && liveBpm >= 40.0 && liveBpm <= 600.0) {
                        res.optDouble("beatPhaseMs", 0.0).toFloat().let { if (it.isFinite() && it >= 0f) it else Float.NaN }
                    } else {
                        Float.NaN
                    }
                }
            }
        }
    }

    private fun clearLiveLevels() {
        liveBass = 0f
        liveMid = 0f
        liveTreble = 0f
        liveBeatPhaseMs = Float.NaN
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!visible || !state.isPlaying) {
                ticking = false
                clearLiveLevels()
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastLevelPollElapsed >= LEVEL_POLL_MS) {
                lastLevelPollElapsed = now
                pollLevels()
            }
            if (timingText.isEmpty() && now - lastTimingPollElapsed >= TIMING_POLL_MS) {
                state.track?.id?.let { fetchTiming(it) }
            }
            if (now - lastPollElapsed >= POLL_INTERVAL_MS) {
                lastPollElapsed = now
                pollNow()
            }
            WrappedStats.tick()
            notifyProgress()
            handler.postDelayed(this, TICK_MS)
        }
    }

    fun addListener(l: Listener) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    private fun notifyTrackChanged() { for (l in listeners) l.onTrackChanged() }
    private fun notifyPlaybackChanged() {
        SpyLogger.playbackActive = state.isPlaying
        for (l in listeners) l.onPlaybackChanged()
    }
    private fun notifyProgress() { for (l in listeners) l.onProgress() }
    private fun notifyLyrics() { for (l in listeners) l.onLyricsChanged() }
    private fun notifyQueue() { for (l in listeners) l.onQueueChanged() }
    private fun notifyPlaybackError() { for (l in listeners) l.onPlaybackErrorChanged() }
    private fun notifyNotice() { for (l in listeners) l.onNotice() }
    private fun notifyAppearance() { for (l in listeners) l.onAppearanceChanged() }

    private fun error(message: String) {
        SpyLogger.error("PLAY", "ERROR ${logInfo()} msgHash=${Integer.toHexString(message.hashCode())} msgLen=${message.length}")
        for (l in listeners) l.onError(message)
    }

    private fun logInfo(s: PlaybackState = state): String {
        val t = s.track
        // Opaque hash only: song titles, artists, lyrics, queries and profile names are never logged.
        return "trackHash=${Integer.toHexString(t?.id?.hashCode() ?: 0)} durationMs=${t?.durationMs ?: 0L} localFile=${t?.uri?.startsWith("local") ?: false} posMs=${s.progressMs} source=${s.contextUri ?: "local"} vol=${String.format(java.util.Locale.US, "%.2f", s.volume)} loudnessLufs=${s.loudnessLufs?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "NA"} peakDb=${s.peakDb?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "NA"} audioLoadSource=${s.audioLoadSource} audioLoadCacheMs=${s.audioLoadCacheMs} audioLoadNetworkMs=${s.audioLoadNetworkMs}"
    }

    /** MainActivity sets this so queue actions can show a short Undo toast. */
    @Volatile
    var undoToast: ((String, () -> Unit) -> Unit)? = null

    /** Shares a short one-off message with the UI (shown in the player, not over lyrics). */
    fun postNotice(message: String) {
        if (message.isEmpty()) return
        SpyLogger.event("PLAY", "notice msgHash=${Integer.toHexString(message.hashCode())} msgLen=${message.length} ${logInfo()}")
        notice = message
        notifyNotice()
    }

    private fun clearPlaybackError() {
        val had = playbackError != null || playbackRetryAfterSecs != 0L
        playbackError = null
        playbackRetryAfterSecs = 0L
        retryWaitUntilElapsed = 0L
        if (had) notifyPlaybackError()
    }

    private fun failPlayback(message: String) {
        SpyLogger.error("PLAY", "FAIL ${logInfo()} errorHash=${Integer.toHexString(message.hashCode())} errorLen=${message.length}")
        playbackError = message.ifBlank { "Couldn't play this song. Tap Retry." }
        playbackRetryAfterSecs = 0L
        retryWaitUntilElapsed = 0L
        notifyPlaybackError()
    }

    /** Whole wait left in milliseconds for the real Spotify rate-limit wait. */
    fun retryRemainingMs(): Long {
        if (retryWaitUntilElapsed <= 0L) return 0L
        return (retryWaitUntilElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }

    // ---- Position ----

    fun positionMs(): Long {
        val s = state
        if (!s.isPlaying) return s.progressMs
        val delta = SystemClock.elapsedRealtime() - fetchedAtElapsed
        val max = s.track?.durationMs ?: Long.MAX_VALUE
        return (s.progressMs + delta).coerceIn(0L, if (max > 0) max else Long.MAX_VALUE)
    }

    // ---- Visibility and ticker ----

    fun setVisible(visibleNow: Boolean) {
        if (visible == visibleNow) return
        visible = visibleNow
        if (visibleNow) {
            refreshNow()
            if (state.isPlaying) startTicker()
        } else {
            stopTicker()
            handler.removeCallbacks(delayedRefresh)
        }
    }

    private fun startTicker() {
        if (ticking || !visible || !state.isPlaying) return
        ticking = true
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MS)
    }

    private fun stopTicker() {
        ticking = false
        handler.removeCallbacks(tick)
    }

    fun refreshNow() {
        if (!visible || !app.nativeReady) return
        val epoch = sessionEpoch
        Repo.playerSnapshot { result ->
            if (epoch != sessionEpoch) return@playerSnapshot
            result.onSuccess { applySnapshot(it) }
                .onFailure { error(it.message ?: "Couldn't read the player.") }
        }
    }

    private fun pollNow() {
        if (!visible || !app.nativeReady) return
        val epoch = sessionEpoch
        Repo.playerSnapshot { result ->
            if (epoch != sessionEpoch) return@playerSnapshot
            result.onSuccess { applySnapshot(it) }
        }
    }

    /**
     * Called from the native player thread when transport changes (song, play,
     * pause, seek). Posts one lightweight read; there is no timer or polling.
     */
    fun onNativePlaybackEvent() {
        handler.post {
            if (!app.nativeReady || sessionEpoch < 0) return@post
            val epoch = sessionEpoch
            Repo.playerSnapshot { result ->
                if (epoch != sessionEpoch) return@playerSnapshot
                result.onSuccess { applySnapshot(it, backgroundEvent = !visible) }
            }
        }
    }

    private fun applySnapshot(snap: PlayerSnapshot, backgroundEvent: Boolean = false) {
        val prevTrack = state.track
        val prevTrackId = prevTrack?.id
        val prevPlaying = state.isPlaying
        val prevBpm = state.bpm
        val queueChanged = queue != snap.queue
        val next = snap.state
        state = next
        val logNow = SystemClock.elapsedRealtime()
        val elapsedSinceObserved = if (lastObservedElapsed == 0L) 0L else logNow - lastObservedElapsed
        val expected = lastObservedPosition + if (next.isPlaying) elapsedSinceObserved else 0L
        val seekDetected = prevTrackId == next.track?.id && Math.abs(next.progressMs - expected) > 1800L
        lastObservedPosition = next.progressMs
        lastObservedElapsed = logNow
        fetchedAtElapsed = logNow
        queue = snap.queue
        evictLeftQueueArt(next.track, snap.queue)
        val newTrackId = next.track?.id
        val trackChanged = newTrackId != prevTrackId
        if (trackChanged) {
            val gap = if (logTrackEndedAt > 0L) logNow - logTrackEndedAt else 0L
            SpyLogger.noteAction("track", "fromHash=${Integer.toHexString(prevTrack?.id?.hashCode() ?: 0)} toHash=${Integer.toHexString(newTrackId?.hashCode() ?: 0)} playing=${next.isPlaying}")
            SpyLogger.event("PLAY", "track_change fromHash=${Integer.toHexString(prevTrack?.id?.hashCode() ?: 0)} toHash=${Integer.toHexString(newTrackId?.hashCode() ?: 0)} durationMs=${next.track?.durationMs ?: 0L} posMs=${next.progressMs} source=${next.contextUri ?: "local"} playing=${next.isPlaying} gapFromLastEndMs=$gap tapToSoundMs=${SpyLogger.consumeActionTapToSoundMs()} loadTransport=${SpyLogger.currentTransport()} loudnessLufs=${next.loudnessLufs?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "NA"} peakDb=${next.peakDb?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "NA"} audioLoadSource=${next.audioLoadSource} audioLoadCacheMs=${next.audioLoadCacheMs} audioLoadNetworkMs=${next.audioLoadNetworkMs}")
            if (logTrackStartedAt > 0L) SpyLogger.event("PLAY", "track_end previousHash=${Integer.toHexString(prevTrack?.id?.hashCode() ?: 0)} playedMs=${logNow - logTrackStartedAt}")
            if (gap > 0L) SpyLogger.event("PLAY", "track_gap nextStartMs=$gap id=${newTrackId ?: "-"} kind=${if (logNow - logSkipAt < 2000L) "skip" else "natural_or_action"}")
            logTrackStartedAt = logNow
            logTrackEndedAt = 0L
            logFirstSoundKey = ""
            timingText = ""
            timingPollInFlight = false
            lastTimingPollElapsed = 0L
            logTimingReqAt = logNow
            logTimingReqCount = 0
            logTimingRescans = 0
            logLastTimingTextKey = ""
            next.track?.id?.let { fetchTiming(it) }
            if (!backgroundEvent) loadLyrics(next.track) else {
                lyrics = null
                lyricsLoading = false
                lyricsTrackId = null
                notifyLyrics()
            }
            notifyTrackChanged()
        }
        if (queueChanged) {
            SpyLogger.event("PLAY", "queue_change size=${snap.queue.size} action=engine_update ${logInfo(next)}")
            notifyQueue()
        }
        syncService(next)
        val playingChanged = next.isPlaying != prevPlaying
        updateWrapped(prevTrack, next, trackChanged, playingChanged)
        if (playingChanged) {
            val stateMs = if (logStateAt > 0L) logNow - logStateAt else 0L
            if (prevPlaying) logPlayMs += stateMs else logPauseMs += stateMs
            SpyLogger.playbackActive = next.isPlaying
            if (next.isPlaying) {
                AudioFocusTracker.acquire()
                val firstSound = logPlayReqId.isNotEmpty() && logPlayReqId == (newTrackId ?: "") && logFirstSoundKey != newTrackId
                if (firstSound) {
                    logFirstSoundKey = newTrackId ?: ""
                    SpyLogger.event("PLAY", "first_sound id=${newTrackId ?: "-"} waitMs=${if (logPlayReqAt > 0L) logNow - logPlayReqAt else 0L} bufferingMs=${if (logPlayReqAt > 0L) logNow - logPlayReqAt else 0L} timeline tap=${logPlayReqAt} audio=${logNow} firstPulse=pending lyrics=pending tapToSoundMs=${SpyLogger.sinceLastTapMs()} loadTransport=${SpyLogger.currentTransport()} cacheLoadMs=${next.audioLoadCacheMs} networkLoadMs=${next.audioLoadNetworkMs} loadSource=${next.audioLoadSource} loudnessLufs=${next.loudnessLufs?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "NA"} peakDb=${next.peakDb?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "NA"}")
                }
                SpyLogger.event("PLAY", "resume state=playing ${logInfo(next)}")
            } else {
                if (logTrackStartedAt > 0L) logTrackEndedAt = logNow
                AudioFocusTracker.release()
                SpyLogger.event("PLAY", "pause state=paused ${logInfo(next)} playedMs=${if (logTrackStartedAt > 0L) logNow - logTrackStartedAt else 0L} sessionPlayMs=$logPlayMs sessionPauseMs=$logPauseMs")
            }
            SpyLogger.onPlaybackStateChanged(next.isPlaying, next.volume)
        }
        if (seekDetected) {
            val dist = (next.progressMs - expected).let { if (it < 0) -it else it }
            logSeekCount++
            SpyLogger.event("PLAY", "seek detected fromMs=$expected toMs=${next.progressMs} distanceMs=$dist count=$logSeekCount ${logInfo(next)}")
        }
        logStateAt = logNow
        if (trackChanged && next.isPlaying && next.track != null) app.store.historyCleared = false
        if (trackChanged || playingChanged || seekDetected) saveResumeState()
        if ((trackChanged || playingChanged || seekDetected) && AppState.discordRuntimeOn) DiscordGatewayPresence.onPlaybackChanged(next, AppState.signedIn)
        val bpmChanged = Math.abs(next.bpm - prevBpm) > 0.05f
        if (playingChanged || bpmChanged) {
            notifyPlaybackChanged()
            if (playingChanged) {
                if (next.isPlaying) startTicker() else stopTicker()
            }
        }
        if (next.isPlaying && visible && !ticking) startTicker()
        // Push the system media card only on a real change: song, play/pause or seek.
        if (trackChanged || playingChanged || seekDetected) {
            pushSystemState(force = true)
            updateWidgetSnapshot()
        }
        if (trackChanged) warmPaletteFor(next.track)
        val snapError = snap.error
        if (snapError != null) {
            if (snap.errorSerial != lastErrorSerial) {
                lastErrorSerial = snap.errorSerial
                if (snapError != logLastError) {
                    logLastError = snapError
                    SpyLogger.error("PLAY", "error serial=${snap.errorSerial} msgHash=${Integer.toHexString(snapError.hashCode())} msgLen=${snapError.length} retryAfterSecs=${snap.retryAfterSecs} ${logInfo()}")
                }
                playbackError = snapError
                playbackRetryAfterSecs = snap.retryAfterSecs.coerceAtLeast(0L)
                retryWaitUntilElapsed = if (snap.retryAfterSecs > 0L) {
                    SystemClock.elapsedRealtime() + snap.retryAfterSecs * 1000L
                } else 0L
                notifyPlaybackError()
            } else if (snap.retryAfterSecs > 0L && playbackRetryAfterSecs != snap.retryAfterSecs) {
                // The engine may report a smaller real remaining wait after a retry.
                playbackRetryAfterSecs = snap.retryAfterSecs
                retryWaitUntilElapsed = SystemClock.elapsedRealtime() + snap.retryAfterSecs * 1000L
                notifyPlaybackError()
            }
        } else if (playbackError != null) {
            clearPlaybackError()
        }
        if (snap.endSerial != lastEndSerial) {
            val grew = snap.endSerial > lastEndSerial
            lastEndSerial = snap.endSerial
            if (grew && snap.endSerial > 0L && snap.autoAdvance) extendWithSameArtist()
        }
        // Natural end of the last song (auto-advance on): keep the music going with
        // more tracks from the same artist instead of stopping silently at the end.
        if (snap.queueEndSerial != lastQueueEndSerial) {
            val grew = snap.queueEndSerial > lastQueueEndSerial
            lastQueueEndSerial = snap.queueEndSerial
            if (grew && snap.queueEndSerial > 0L) {
                // A completed song starts a fresh play when played again.
                wrappedPlayKey = ""
                WrappedStats.resetPlayKey()
                if (snap.autoAdvance && !next.isPlaying) extendWithSameArtist()
            }
        }
        // Repeat-one restarts the same track in place: count each repeat as a new play.
        if (snap.finishedSerial != lastFinishedSerial) {
            val grew = snap.finishedSerial > lastFinishedSerial
            lastFinishedSerial = snap.finishedSerial
            if (grew && !trackChanged && next.isPlaying && next.track != null) {
                wrappedPlayKey = ""
                WrappedStats.resetPlayKey()
                WrappedStats.onPlayStarted(next.track, newPlay = true)
            }
        }
        notifyProgress()
    }

    /** Wrapped counts real playing time; called only on real state changes. */
    private fun updateWrapped(prev: Track?, next: PlaybackState, trackChanged: Boolean, playingChanged: Boolean) {
        val nowPlaying = next.isPlaying && next.track != null
        // Switching straight from one playing song to another keeps the stats run
        // active: onPlayStarted switches the current song and drops the partial tick.
        // Only stop first when the new state is not playing.
        if (trackChanged && !nowPlaying) WrappedStats.onPlayStopped()
        if (nowPlaying && (trackChanged || playingChanged)) {
            val t = next.track
            val key = t.id.ifEmpty { t.uri }.ifEmpty { t.title }
            val newPlay = wrappedPlayKey != key
            wrappedPlayKey = key
            WrappedStats.onPlayStarted(t, newPlay)
        } else if (!nowPlaying && !trackChanged && (trackChanged || playingChanged)) {
            WrappedStats.onPlayStopped()
        }
    }

    /**
     * When the queue ends, keep the music going with more songs from the same
     * artist (Spotify top tracks) instead of stopping silently. Limited to a
     * few automatic extensions per manual start so it can never spin forever.
     */
    private fun extendWithSameArtist() {
        val current = state.track
        val artistId = current?.artistId.orEmpty()
        val artistName = current?.artist.orEmpty()
        if (artistId.isEmpty() || queueExtensionCount >= MAX_QUEUE_EXTENSIONS) {
            postNotice("End of queue.")
            return
        }
        queueExtensionCount++
        val epoch = sessionEpoch
        Repo.bg {
            val res = Repo.api("GET", "/artists/$artistId/top-tracks?market=from_token")
            val tracks = ArrayList<Track>()
            res.asObject()?.optJSONArray("tracks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    Json.parseTrack(arr.optJSONObject(i))?.let { t ->
                        if (t.artistId.isEmpty()) tracks.add(t.copy(artistId = artistId)) else tracks.add(t)
                    }
                }
            }
            handler.post {
                if (epoch != sessionEpoch) return@post
                val valid = tracks.filter { isPlayableTrack(it) }
                if (valid.isEmpty()) {
                    postNotice("End of queue.")
                    return@post
                }
                startPlayback(valid, 0, if (artistName.isNotBlank()) "More by $artistName" else "More from this artist", null, resetExtensions = false)
            }
        }
    }

    /** Frees cover bitmaps for songs that are no longer current or in the queue. */
    private fun evictLeftQueueArt(track: Track?, nextQueue: List<Track>) {
        val keep = HashSet<String>()
        track?.artUrl?.takeIf { it.isNotEmpty() }?.let { keep.add(it) }
        for (t in nextQueue) t.artUrl.takeIf { it.isNotEmpty() }?.let { keep.add(it) }
        val removed = artUrls - keep
        if (removed.isNotEmpty()) ImageLoader.evictUrls(removed)
        artUrls = keep
    }

    private fun warmPaletteFor(track: Track?) {
        paletteTrackId = track?.id
        val t = track ?: return
        if (paletteWarmedFor == t.id) return
        paletteWarmedFor = t.id
        ImageLoader.warmPalette(t) { pal ->
            if (paletteTrackId == t.id && state.track?.id == t.id) {
                notifyAppearance()
                pushSystemState(force = true)
                updateWidgetSnapshot()
            }
        }
    }

    /** Foreground service keeps real on-device audio alive in the background; it also owns the MediaSession. */
    private fun syncService(s: PlaybackState) {
        if (s.track == null) {
            stopService()
            return
        }
        // A sleep timer or the notification Stop action keeps the song loaded but removes
        // the media card. Only an explicit play may start a service again.
        if (serviceSuppressed) return
        if (!PlaybackService.active && !serviceRunning) {
            // Never start a foreground service from the background: Android would refuse it.
            if (!visible) return
            if (PlaybackService.start(app, s.isPlaying)) {
                serviceRunning = true
                lastPushTrackKey = ""
            } else {
                return
            }
        }
        lastPushPlaying = s.isPlaying
        // Wake lock only while actually playing; paused service stays idle at 0% CPU.
        PlaybackService.setPlayingWake(app, s.isPlaying)
    }

    private fun stopService() {
        if (!serviceRunning && !PlaybackService.active) return
        serviceRunning = false
        lastPushPlaying = null
        lastPushTrackKey = ""
        PlaybackService.stop(app)
    }

    /**
     * Called by PlaybackService when it stops itself (notification Stop action or media
     * session onStop) or is destroyed by the system. A user stop keeps the service off
     * until an explicit play; a system destroy only clears the running flag so the next
     * visible refresh or play can start a fresh foreground service.
     */
    fun onServiceStopped(userStop: Boolean = false) {
        if (PlaybackService.active) return
        serviceRunning = false
        lastPushPlaying = null
        lastPushTrackKey = ""
        if (userStop) serviceSuppressed = true
    }

    /** Pushes the current MediaSession / notification card. Force only on real changes. */
    private fun pushSystemState(force: Boolean = false) {
        val s = state
        val t = s.track ?: return
        if (!PlaybackService.active && !serviceRunning) return
        val accent = AppState.settings.accentColor(ImageLoader.accentFor(t))
        val pos = positionMs()
        val trackKey = "${t.id}|${t.title}|${t.artist}|${t.artUrl}"
        val unchanged = !force && lastPushTrackKey == trackKey && lastPushPlaying == s.isPlaying &&
            lastPushAccent == accent && Math.abs(pos - lastPushPosition) < 1200L
        if (unchanged) return
        lastPushTrackKey = trackKey
        lastPushPlaying = s.isPlaying
        lastPushPosition = pos
        lastPushAccent = accent
        PlaybackService.update(app, s, pos, accent)
    }

    private fun updateWidgetSnapshot() {
        val t = state.track
        val accent = if (t != null) AppState.settings.accentColor(ImageLoader.accentFor(t)) else AppState.settings.accentColor(Ui.GREEN)
        app.store.writeMediaSnapshot(
            title = t?.title.orEmpty(),
            artist = t?.artist.orEmpty(),
            artUrl = t?.artUrl.orEmpty(),
            playing = state.isPlaying,
            accent = accent,
            hasTrack = t != null
        )
        PlaybackService.refreshWidgetAndTile(app)
    }

    /** Same rule as the Rust engine: Spotify tracks and registered local files can be played. */
    private fun isPlayableTrack(t: Track): Boolean {
        if (t.title.isBlank()) return false
        if (t.uri.startsWith("spotify:local:")) return t.uri.length <= 2048
        val prefix = "spotify:track:"
        if (!t.uri.startsWith(prefix) || t.uri.length > 96) return false
        val id = t.uri.substring(prefix.length)
        return id.isNotEmpty() && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
    }

    private fun loadLyrics(track: Track?, translate: Boolean = AppState.settings.translateLyrics, force: Boolean = false) {
        val request = ++lyricsRequestSeq
        if (track == null) {
            lyrics = null
            lyricsLoading = false
            lyricsTrackId = null
            notifyLyrics()
            return
        }
        val key = track.id + if (translate) "|tr" else "|plain"
        if (lyricsTrackId == key && lyrics != null) return
        lyricsTrackId = key
        lyrics = null
        lyricsLoading = true
        notifyLyrics()
        val lyrAt = SystemClock.elapsedRealtime()
        SpyLogger.noteLyrics("load_start", "id=${track.id} translate=$translate force=$force")
        Repo.lyrics(track, translate, force) { result ->
            // Only the newest request may update the lyrics, even when the key is the same.
            if (request != lyricsRequestSeq || lyricsTrackId != key) return@lyrics
            lyrics = result
            lyricsLoading = false
            val ms = SystemClock.elapsedRealtime() - lyrAt
            SpyLogger.noteLyrics("loaded", "id=${track.id} ms=$ms synced=${result.synced.size} plain=${result.plain.size} source=${result.source} hasTranslation=${result.hasTranslation} hasError=${result.error != null}")
            if (result.error != null) SpyLogger.warn("LYRICS", "error id=${track.id} errorHash=${Integer.toHexString(result.error.hashCode())} errorLen=${result.error.length}")
            if (result.synced.isEmpty() && result.plain.isNotEmpty() && !result.instrumental && result.error == null) {
                SpyLogger.warn("LYRICS", "sync_error id=${track.id} plainOnly=1 lines=${result.plain.size}")
            }
            notifyLyrics()
        }
    }

    fun reloadLyrics(translate: Boolean = AppState.settings.translateLyrics, force: Boolean = false) {
        val track = state.track ?: return
        lyricsTrackId = null
        lyrics = null
        loadLyrics(track, translate, force)
    }

    fun loadQueue() {
        notifyQueue()
        refreshNow()
    }

    fun moveQueueItem(from: Int, to: Int, cb: ((Result<Unit>) -> Unit)? = null) {
        if (from == to || from < 0 || to < 0) {
            cb?.invoke(Result.success(Unit))
            return
        }
        SpyLogger.noteQueueEdit("move", "from=$from to=$to size=${queue.size}")
        SpyLogger.event("PLAY", "queue_move from=$from to=$to size=${queue.size}")
        Repo.playerMoveUpcoming(from, to) { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 120L)
                handler.postDelayed(delayedRefresh, 500L)
            }.onFailure {
                // The player refused (for example a cross-source row): tell the user, do not fail silently.
                postNotice(it.message ?: "This song can't move there in the current queue.")
            }
            cb?.invoke(res)
        }
    }

    // ---- Playback commands ----

    fun playTracks(tracks: List<Track>, startIndex: Int = 0, contextUri: String? = null) {
        if (tracks.isEmpty()) {
            error("No playable tracks here.")
            return
        }
        val pickedUri = tracks.getOrNull(startIndex.coerceIn(0, tracks.size - 1))?.takeIf { isPlayableTrack(it) }?.uri
        val valid = tracks.filter { isPlayableTrack(it) }
        if (valid.isEmpty()) {
            error("No playable tracks here.")
            return
        }
        // Tapping the row of the song that is already playing must never restart it.
        if (state.isPlaying && state.track != null && pickedUri != null && state.track?.uri == pickedUri) return
        // Resolve the tapped song after filtering so the index matches the native queue.
        val start = if (pickedUri != null) {
            valid.indexOfFirst { it.uri == pickedUri }.coerceAtLeast(0)
        } else {
            startIndex.coerceIn(0, valid.size - 1)
        }
        val label = if (valid.size == 1) "Single" else "Queue"
        val picked = valid.getOrNull(start.coerceIn(0, valid.size - 1))
        logPlayReqAt = SystemClock.elapsedRealtime()
        logPlayReqId = picked?.id ?: ""
        SpyLogger.event("PLAY", "request action=play trackHash=${Integer.toHexString(picked?.id?.hashCode() ?: 0)} durationMs=${picked?.durationMs ?: 0L} source=${contextUri ?: label} count=${valid.size} start=$start label=$label")
        startPlayback(valid, start, label, contextUri)
    }

    /** Sends a real play request to the Rust engine and remembers it for Retry. */
    private fun startPlayback(ordered: List<Track>, playIndex: Int, label: String, contextUri: String?, resetExtensions: Boolean = true) {
        lastOrder = ordered
        lastIndex = playIndex.coerceIn(0, (ordered.size - 1).coerceAtLeast(0))
        lastLabel = label
        lastContextUri = contextUri
        if (resetExtensions) queueExtensionCount = 0
        clearPlaybackError()
        serviceSuppressed = false
        // Start the foreground service right away while the screen is still in front;
        // if the user leaves before the network call returns, audio still has a service.
        if (!PlaybackService.active && !serviceRunning && visible) {
            if (PlaybackService.start(app, true)) serviceRunning = true
        }
        Repo.playContext(ordered, playIndex, label, contextUri) { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 900L)
            }.onFailure {
                if (state.track == null) stopService() else syncService(state)
                failPlayback(it.message ?: "Couldn't start playback. Tap Retry.")
            }
        }
    }

    /**
     * Stores the current song, queue and position on this phone for
     * "Resume where you left off". Called only on real playback changes, pause
     * and app hide, so it costs nothing while idle.
     */
    private fun saveResumeState() {
        // Nothing is written while the setting is off (default), so idle storage stays untouched.
        if (!AppState.settings.resumeLast) return
        val s = state
        val t = s.track
        if (t == null) {
            app.store.resumeState = ""
            return
        }
        val order = if (lastOrder.any { it.uri == t.uri }) lastOrder else listOf(t) + queue
        val idx = order.indexOfFirst { it.uri == t.uri }.coerceAtLeast(0)
        val arr = JSONArray()
        for (tr in order.take(100)) {
            arr.put(JSONObject().apply {
                put("id", tr.id)
                put("uri", tr.uri)
                put("title", tr.title)
                put("artist", tr.artist)
                put("artistId", tr.artistId)
                put("album", tr.album)
                put("albumId", tr.albumId)
                put("artUrl", tr.artUrl)
                put("durationMs", tr.durationMs)
            })
        }
        val root = JSONObject().apply {
            put("uri", t.uri)
            put("index", idx)
            put("label", lastLabel)
            put("contextUri", lastContextUri ?: "")
            put("positionMs", positionMs())
            put("tracks", arr)
        }
        app.store.resumeState = root.toString()
    }

    /**
     * Adopts the restored queue/bookmarks after "Resume where you left off", so the
     * next resume save keeps the full restored queue instead of the upcoming window.
     */
    fun hydrateRestoredQueue(ordered: List<Track>, index: Int, label: String, contextUri: String?) {
        if (ordered.isEmpty()) return
        lastOrder = ordered
        lastIndex = index.coerceIn(0, ordered.size - 1)
        lastLabel = label
        lastContextUri = contextUri
    }

    /** Saves the current position when the app goes to the background or screen off. */
    fun flushResume() {
        if (AppState.settings.resumeLast && state.track != null) saveResumeState()
    }

    /** Removes every "up next" song without stopping the current one. Shows Undo for a few seconds. */
    fun clearUpcoming() {
        SpyLogger.noteQueueEdit("clear_upcoming", "size=${queue.size}")
        Repo.playerClearUpcoming { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 600L)
                undoToast?.invoke("Cleared up next") { undoQueueChange() }
            }.onFailure { postNotice(it.message ?: "Couldn't clear the queue.") }
        }
    }

    /** Removes one upcoming song by its row index. Shows Undo for a few seconds. */
    fun removeQueueItem(index: Int, onDone: ((Boolean) -> Unit)? = null) {
        if (index < 0) {
            onDone?.invoke(false)
            return
        }
        SpyLogger.noteQueueEdit("remove", "index=$index size=${queue.size}")
        Repo.playerRemoveUpcoming(index) { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 120L)
                handler.postDelayed(delayedRefresh, 500L)
                undoToast?.invoke("Removed from queue") { undoQueueChange() }
                onDone?.invoke(true)
            }.onFailure {
                postNotice(it.message ?: "This song can't be removed from the current queue.")
                onDone?.invoke(false)
            }
        }
    }

    /** Restores the queue to the state before the last remove or clear. */
    fun undoQueueChange() {
        SpyLogger.noteQueueEdit("undo", "size=${queue.size}")
        Repo.playerUndoUpcoming { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 120L)
                handler.postDelayed(delayedRefresh, 500L)
            }.onFailure { postNotice(it.message ?: "Couldn't undo the queue change.") }
        }
    }

    /** Retries the failed song, or the queue around the current song. */
    fun retryPlayback() {
        // Respect the real Spotify wait; after it elapses Retry is unlocked and
        // sends a fresh play request (the native cooldown has expired by then).
        if (retryRemainingMs() > 0L) return
        val current = state.track
        var ordered = lastOrder
        var index = if (current != null) ordered.indexOfFirst { it.uri == current.uri } else -1
        if (ordered.isEmpty()) {
            val fallback = ArrayList<Track>()
            if (current != null && isPlayableTrack(current)) fallback.add(current)
            for (t in queue) {
                if (isPlayableTrack(t) && fallback.none { it.uri == t.uri }) fallback.add(t)
            }
            if (fallback.isEmpty()) return
            ordered = fallback
            index = 0
        } else if (index < 0) {
            index = lastIndex.coerceIn(0, ordered.size - 1)
        }
        val label = lastLabel.ifBlank { if (ordered.size == 1) "Single" else "Queue" }
        startPlayback(ordered, index, label, lastContextUri)
    }

    /** Starts the foreground media service before any resume, including widget/tile taps while hidden. */
    private fun ensureServiceForResume(): Boolean {
        serviceSuppressed = false
        if (PlaybackService.active) return true
        if (PlaybackService.start(app, true)) {
            serviceRunning = true
            lastPushTrackKey = ""
            return true
        }
        return false
    }

    fun togglePlay() {
        val track = state.track
        if (track == null) {
            error("Choose a song to begin.")
            return
        }
        if (!state.isPlaying && playbackError != null) {
            // Pressing play after a failure retries the song instead of sending a pause toggle to a dead queue.
            retryPlayback()
            return
        }
        val pause = state.isPlaying
        SpyLogger.event("PLAY", "toggle action=${if (pause) "pause" else "play"} ${logInfo()}")
        if (!pause) {
            // Never resume audio without the media service: no silent playback without controls.
            if (!ensureServiceForResume()) {
                if (visible) error("Couldn't start playback. Open Rustify and try again.")
                return
            }
        }
        state = state.copy(isPlaying = !pause)
        if (!pause) AudioFocusTracker.acquire() else AudioFocusTracker.release()
        notifyPlaybackChanged()
        pushSystemState(force = true)
        updateWidgetSnapshot()
        pushDiscordPlayback()
        if (!pause) startTicker() else stopTicker()
        saveResumeState()
        Repo.playerSetPaused(pause) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 120L) }
                .onFailure {
                    state = state.copy(isPlaying = pause)
                    notifyPlaybackChanged()
                    pushSystemState(force = true)
                    updateWidgetSnapshot()
                    pushDiscordPlayback()
                    error(it.message ?: if (pause) "Couldn't pause." else "Couldn't play.")
                }
        }
    }

    /** System media control: play. Works while the app is hidden. */
    fun onMediaPlay() {
        if (state.track == null || state.isPlaying) return
        SpyLogger.event("PLAY", "media_play ${logInfo()}")
        // A sleep-timer stop removes the service but keeps the song loaded; restart it before resuming.
        if (!ensureServiceForResume()) return
        state = state.copy(isPlaying = true)
        AudioFocusTracker.acquire()
        notifyPlaybackChanged()
        pushSystemState(force = true)
        updateWidgetSnapshot()
        pushDiscordPlayback()
        if (visible) startTicker()
        saveResumeState()
        Repo.playerSetPaused(false) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure {
                    state = state.copy(isPlaying = false)
                    notifyPlaybackChanged()
                    pushSystemState(force = true)
                    updateWidgetSnapshot()
                    pushDiscordPlayback()
                }
        }
    }

    /** System media control: pause. */
    fun onMediaPause() {
        if (state.track == null || !state.isPlaying) return
        SpyLogger.event("PLAY", "media_pause ${logInfo()}")
        AudioFocusTracker.release()
        state = state.copy(isPlaying = false)
        state = state.copy(progressMs = positionMs())
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        notifyPlaybackChanged()
        pushSystemState(force = true)
        updateWidgetSnapshot()
        pushDiscordPlayback()
        stopTicker()
        saveResumeState()
        Repo.playerSetPaused(true) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
        }
    }

    fun next() = requestSkip(1)

    fun previous() = requestSkip(-1)

    /**
     * Counts fast skip taps: only one Next/Previous request is in flight on the
     * native player thread, and rapid taps are queued (up to 8) and replayed one by
     * one instead of stacking a storm of network requests. The Rust engine also
     * cancels the old download as soon as the follow-up track request arrives.
     */
    private fun requestSkip(dir: Int) {
        if (skipInFlight) {
            // Count every tap (up to a safe bound) and play them back one by one,
            // so four fast Next taps really skip four songs without a request storm.
            pendingSkip = (pendingSkip + dir).coerceIn(-8, 8)
            return
        }
        if (!ensureServiceForResume()) {
            if (visible) error("Couldn't start playback. Open Rustify and try again.")
            return
        }
        skipInFlight = true
        logSkipAt = SystemClock.elapsedRealtime()
        SpyLogger.noteAction("skip", "dir=$dir pending=$pendingSkip")
        val skipTapMs = SpyLogger.sinceLastTapMs()
        SpyLogger.captureActionTap()
        SpyLogger.event("PLAY", "skip dir=$dir playedMs=${if (logTrackStartedAt > 0L) logSkipAt - logTrackStartedAt else 0L} pending=$pendingSkip tapToActionMs=$skipTapMs tapPending=true ${logInfo()}")
        val cb: (Result<Unit>) -> Unit = { res ->
            skipInFlight = false
            res.onSuccess {
                clearPlaybackError()
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 800L)
            }.onFailure { error(it.message ?: if (dir > 0) "Couldn't skip this song." else "Couldn't go back.") }
            if (pendingSkip != 0) {
                val step = if (pendingSkip > 0) {
                    pendingSkip -= 1
                    1
                } else {
                    pendingSkip += 1
                    -1
                }
                handler.post { requestSkip(step) }
            }
        }
        if (dir > 0) Repo.playerNext(cb) else Repo.playerPrevious(cb)
    }

    /** Volume slider 0..1. Changes are sent to the native engine; no polling timer is added. */
    fun setVolume(value: Float) {
        val v = if (value.isFinite()) value.coerceIn(0f, 1f) else 0.8f
        if (Math.abs(state.volume - v) < 0.002f) return
        state = state.copy(volume = v)
        notifyPlaybackChanged()
        Repo.playerSetVolume(v) { res ->
            res.onFailure { error(it.message ?: "Couldn't change the volume.") }
        }
    }

    fun seekTo(ms: Long) {
        val duration = state.track?.durationMs ?: 0L
        val target = if (duration > 0) ms.coerceIn(0L, duration) else ms.coerceAtLeast(0L)
        SpyLogger.event("PLAY", "seek_request fromMs=${state.progressMs} toMs=$target distanceMs=${kotlin.math.abs(target - state.progressMs)} count=${logSeekCount + 1} ${logInfo()}")
        state = state.copy(progressMs = target)
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        lastObservedPosition = target
        lastObservedElapsed = fetchedAtElapsed
        notifyProgress()
        pushSystemState(force = true)
        saveResumeState()
        Repo.playerSeek(target) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { error(it.message ?: "Couldn't seek.") }
        }
    }

    fun toggleShuffle() {
        SpyLogger.event("PLAY", "shuffle request=${!state.shuffle} previous=${state.shuffle}")
        Repo.playerSetShuffle(!state.shuffle) { res ->
            res.onSuccess {
                SpyLogger.event("PLAY", "shuffle set=${!state.shuffle}")
                handler.postDelayed(delayedRefresh, 200L)
            }
                .onFailure { error(it.message ?: "Couldn't change shuffle.") }
        }
    }

    fun cycleRepeat() {
        val next = when (state.repeatMode) {
            "off" -> "context"
            "context" -> "track"
            else -> "off"
        }
        SpyLogger.noteQueueEdit("repeat", "mode=$next previous=${state.repeatMode}")
        SpyLogger.event("PLAY", "repeat request=$next previous=${state.repeatMode} tapToActionMs=${SpyLogger.sinceLastTapMs()}")
        Repo.playerSetRepeat(next) { res ->
            res.onSuccess {
                SpyLogger.event("PLAY", "repeat set=$next")
                handler.postDelayed(delayedRefresh, 200L)
            }
                .onFailure { error(it.message ?: "Couldn't change repeat.") }
        }
    }

    fun startDjMix(cb: (String?) -> Unit) {
        Repo.buildDjMix { result ->
            result.onSuccess { tracks ->
                playTracks(tracks, 0)
                cb(null)
            }.onFailure {
                cb(it.message ?: "DJ is unavailable right now.")
            }
        }
    }

    // ---- Sleep timer (single system alarm + short fade, no polling timer) ----

    fun setSleepTimer(minutes: Int) {
        val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            app, 0, Intent(app, SleepTimerReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        SpyLogger.event("PLAY", "sleep_timer set minutes=$minutes endWallMs=${if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L}")
        if (minutes <= 0) {
            am.cancel(pi)
            val wasActive = app.store.sleepEndWallMs != 0L
            app.store.sleepEndWallMs = 0L
            app.store.sleepMinutes = 0
            // Cancel during the last 6 s fade: bring the volume back so music stays audible.
            if (wasActive) {
                val saved = app.store.sleepSavedVolume.coerceIn(0.05f, 1f)
                if (app.nativeReady) Repo.playerSetVolume(saved)
                if (Math.abs(state.volume - saved) > 0.002f) state = state.copy(volume = saved)
            }
        } else {
            app.store.sleepMinutes = minutes
            val endAt = System.currentTimeMillis() + minutes * 60_000L
            app.store.sleepEndWallMs = endAt
            val savedVolume = if (state.volume > 0.05f) state.volume else 0.8f
            app.store.sleepSavedVolume = savedVolume
            // Start the short fade just before the chosen time; fade finishes near endAt.
            val triggerAt = endAt - FADE_MS
            am.setWindow(AlarmManager.RTC_WAKEUP, triggerAt, 5_000L, pi)
        }
        notifyPlaybackChanged()
    }

    /** Selected length in minutes, or 0 when the timer is off. */
    fun sleepTimerMinutes(): Int = app.store.sleepMinutes

    fun sleepTimerRemainingMinutes(): Int {
        val end = app.store.sleepEndWallMs
        val left = end - System.currentTimeMillis()
        if (left <= 0) return 0
        return ((left + 59_999L) / 60_000L).toInt()
    }

    /** Called when the sleep alarm fires (after the receiver's volume fade). */
    fun onSleepTimerFired() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { onSleepTimerFired() }
            return
        }
        val expectedEnd = app.store.sleepEndWallMs
        val fireErrorMs = if (expectedEnd > 0L) System.currentTimeMillis() - expectedEnd else 0L
        SpyLogger.event("PLAY", "sleep_timer_fired expectedEndMs=$expectedEnd accuracyMs=$fireErrorMs requestedMinutes=${app.store.sleepMinutes} ${logInfo()}")
        if (kotlin.math.abs(fireErrorMs) > 5000L) SpyLogger.slow("sleepTimer", "alarm", kotlin.math.abs(fireErrorMs), "expectedEndMs=$expectedEnd fireErrorMs=$fireErrorMs")
        stopTicker()
        handler.removeCallbacks(delayedRefresh)
        WrappedStats.onPlayStopped()
        WrappedStats.resetPlayKey()
        wrappedPlayKey = ""
        app.store.sleepEndWallMs = 0L
        app.store.sleepMinutes = 0
        val saved = app.store.sleepSavedVolume.coerceIn(0.05f, 1f)
        val wasPlaying = state.isPlaying
        if (wasPlaying) {
            state = state.copy(isPlaying = false, progressMs = positionMs())
            fetchedAtElapsed = SystemClock.elapsedRealtime()
        }
        if (app.nativeReady) {
            Repo.playerSetPaused(true)
            Repo.playerSetVolume(saved)
        }
        if (Math.abs(state.volume - saved) > 0.002f) {
            state = state.copy(volume = saved)
        }
        notifyPlaybackChanged()
        notifyProgress()
        pushDiscordPlayback()
        // Sleep timer stops playback and removes the media card. Keep the service off
        // until the user presses play again.
        stopService()
        serviceSuppressed = true
        saveResumeState()
        updateWidgetSnapshot()
    }

    /** Pushes the real play/pause state to Discord immediately; background updates stay active. */
    private fun pushDiscordPlayback() {
        if (AppState.discordRuntimeOn) DiscordGatewayPresence.onPlaybackChanged(state, AppState.signedIn)
    }

    fun resetForSession() {
        sessionEpoch++
        stopTicker()
        handler.removeCallbacks(delayedRefresh)
        stopService()
        serviceSuppressed = false
        WrappedStats.onPlayStopped()
        WrappedStats.resetPlayKey()
        wrappedPlayKey = ""
        skipInFlight = false
        pendingSkip = 0
        queueExtensionCount = 0
        state = PlaybackState()
        fetchedAtElapsed = 0L
        lastErrorSerial = 0L
        lastEndSerial = 0L
        playbackError = null
        notice = null
        lastOrder = emptyList()
        lastIndex = 0
        lastLabel = "Queue"
        lastContextUri = null
        lastObservedPosition = 0L
        lastObservedElapsed = 0L
        paletteTrackId = null
        paletteWarmedFor = null
        lyrics = null
        lyricsLoading = false
        lyricsTrackId = null
        lyricsRequestSeq++
        queue = emptyList()
        if (artUrls.isNotEmpty()) ImageLoader.evictUrls(artUrls)
        artUrls = emptySet()
        app.store.writeMediaSnapshot("", "", "", false, Ui.GREEN, false)
        PlaybackService.refreshWidgetAndTile(app)
        if (AppState.discordRuntimeOn) {
            DiscordGatewayPresence.clear()
            AppState.discordRuntimeOn = false
            AppState.discordInitFailed = false
        }
        notifyTrackChanged()
        notifyPlaybackChanged()
        notifyLyrics()
        notifyQueue()
        notifyProgress()
        notifyPlaybackError()
    }

    companion object {
        private const val TICK_MS = 250L
        private const val POLL_INTERVAL_MS = 500L
        private const val LEVEL_POLL_MS = 90L
        private const val TIMING_POLL_MS = 2_000L
        const val FADE_MS = 6_000L
        private const val MAX_QUEUE_EXTENSIONS = 6
    }
}
