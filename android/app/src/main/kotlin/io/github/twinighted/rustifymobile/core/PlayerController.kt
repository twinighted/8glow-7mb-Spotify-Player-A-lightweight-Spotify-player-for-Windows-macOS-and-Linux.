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
    private var lastLevelPollElapsed = 0L
    private var levelPollInFlight = false

    // Spyware build logging state (no effect on playback behavior).
    private var playReqAtElapsed = 0L
    private var playReqTrackKey = ""
    private var firstSoundLoggedKey = ""
    private var lastLoggedLoading = false
    private var bufferingSinceElapsed = 0L
    private var lastLoggedGeneration = -1L
    private var lastLoggedPlaybackError: String? = null
    private val beatMaps = HashMap<String, String>()
    private var lastBpmLogAt = 0L
    private var lastAnomalyPosMs = -1L
    private var lastAnomalyAtElapsed = 0L
    private var prevBpmForLog = 0f
    private var prevPhaseForLog = 0f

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
        SpyLogger.error("PLAY", "ERROR ${pbInfo()} msg=$message")
        for (l in listeners) l.onError(message)
    }

    /** Compact playback context for event lines: track, artist, position, quality and source. */
    private fun pbInfo(s: PlaybackState = state): String {
        val t = s.track
        val quality = listOf(s.formatLabel.ifBlank { "?" }, s.audioBackend.ifBlank { "?" }).joinToString("/")
        return "track=\"${(t?.title ?: "-").replace('"', '\'')}\" artist=\"${(t?.artist ?: "-").replace('"', '\'')}\" id=${t?.id ?: "-"} posMs=${s.progressMs} quality=$quality source=${s.contextUri ?: "local"} vol=${"%.2f".format(s.volume)} loading=${s.audioLoading}"
    }

    /** MainActivity sets this so queue actions can show a short Undo toast. */
    @Volatile
    var undoToast: ((String, () -> Unit) -> Unit)? = null

    /** Shares a short one-off message with the UI (shown in the player, not over lyrics). */
    fun postNotice(message: String) {
        if (message.isEmpty()) return
        SpyLogger.event("PLAY", "notice msg=$message ${pbInfo()}")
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
        SpyLogger.error("PLAY", "FAIL ${pbInfo()} error=$message")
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
                .onFailure { SpyLogger.error("PLAY", "FAIL snapshot ${it.message}", it); error(it.message ?: "Couldn't read the player.") }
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
        val prevPosition = state.progressMs
        val queueChanged = queue != snap.queue
        val next = snap.state
        prevBpmForLog = state.bpm
        prevPhaseForLog = state.beatPhaseMs
        state = next
        SpyLogger.playbackActive = next.isPlaying
        val elapsedSinceObserved = if (lastObservedElapsed == 0L) 0L else SystemClock.elapsedRealtime() - lastObservedElapsed
        val expected = lastObservedPosition + if (next.isPlaying) elapsedSinceObserved else 0L
        val seekDetected = prevTrackId == next.track?.id && Math.abs(next.progressMs - expected) > 1800L
        lastObservedPosition = next.progressMs
        lastObservedElapsed = SystemClock.elapsedRealtime()
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        queue = snap.queue
        val newTrackId = next.track?.id
        val trackChanged = newTrackId != prevTrackId
        if (trackChanged) {
            SpyLogger.event("PLAY", "trackChanged ${pbInfo(next)}")
            if (prevPlaying && next.isPlaying && next.track != null) SpyLogger.event("PLAY", "nextFromQueue track=\"${next.track.title.replace('"', '\'')}\" artist=\"${next.track.artist.replace('"', '\'')}\" posMs=${next.progressMs} quality=${next.formatLabel}/${next.audioBackend} source=${next.contextUri ?: "local"}")
            if (!backgroundEvent) loadLyrics(next.track) else {
                lyrics = null
                lyricsLoading = false
                lyricsTrackId = null
                notifyLyrics()
            }
            notifyTrackChanged()
        }
        if (queueChanged) notifyQueue()
        syncService(next)
        val playingChanged = next.isPlaying != prevPlaying
        updateWrapped(prevTrack, next, trackChanged, playingChanged)
        if (trackChanged && next.isPlaying && next.track != null) app.store.historyCleared = false
        if (trackChanged || playingChanged || seekDetected) saveResumeState()
        if ((trackChanged || playingChanged || seekDetected) && AppState.discordRuntimeOn) DiscordGatewayPresence.onPlaybackChanged(next, AppState.signedIn)
        val bpmChanged = Math.abs(next.bpm - prevBpm) > 0.05f
        if (playingChanged || bpmChanged) {
            notifyPlaybackChanged()
            if (playingChanged) {
                SpyLogger.event("PLAY", "state playing=${next.isPlaying} via=snapshot ${pbInfo(next)}")
                if (next.isPlaying) startTicker() else stopTicker()
            }
        }
        logSnapshotDetails(prevPosition, next, prevTrackId, bpmChanged, backgroundEvent)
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
                SpyLogger.error("PLAY", "snapshotError serial=${snap.errorSerial} retryAfter=${snap.retryAfterSecs} ${pbInfo(next)} error=$snapError")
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
            SpyLogger.event("PLAY", "end serial=${snap.endSerial} grew=$grew autoAdvance=${snap.autoAdvance} ${pbInfo(next)}")
            if (grew && snap.endSerial > 0L && snap.autoAdvance) extendWithSameArtist()
        }
        // Natural end of the last song (auto-advance on): keep the music going with
        // more tracks from the same artist instead of stopping silently at the end.
        if (snap.queueEndSerial != lastQueueEndSerial) {
            val grew = snap.queueEndSerial > lastQueueEndSerial
            lastQueueEndSerial = snap.queueEndSerial
            SpyLogger.event("PLAY", "queueEnd serial=${snap.queueEndSerial} grew=$grew autoAdvance=${snap.autoAdvance} ${pbInfo(next)}")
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
            SpyLogger.event("PLAY", "finished serial=${snap.finishedSerial} grew=$grew ${pbInfo(next)}")
            if (grew && !trackChanged && next.isPlaying && next.track != null) {
                wrappedPlayKey = ""
                WrappedStats.resetPlayKey()
                WrappedStats.onPlayStarted(next.track, newPlay = true)
            }
        }
        notifyProgress()
    }

    /** Spyware build: buffering, time to first sound, dropouts, BPM estimates and saved beat maps. */
    private fun logSnapshotDetails(prevPosition: Long, next: PlaybackState, prevTrackId: String?, bpmChanged: Boolean, backgroundEvent: Boolean) {
        val t = next.track
        val key = t?.id ?: ""
        val now = SystemClock.elapsedRealtime()
        // Buffering / audio loading transitions and time to first sound.
        if (next.audioLoading != lastLoggedLoading) {
            lastLoggedLoading = next.audioLoading
            if (next.audioLoading) {
                bufferingSinceElapsed = now
                SpyLogger.event("PLAY", "buffering=true bg=$backgroundEvent ${pbInfo(next)}")
            } else {
                val waited = if (bufferingSinceElapsed > 0L) now - bufferingSinceElapsed else 0L
                if (bufferingSinceElapsed > 0L) SpyLogger.event("PLAY", "buffering=false waitMs=$waited ${pbInfo(next)}")
                bufferingSinceElapsed = 0L
                if (waited > 3000L) SpyLogger.slow("playback", "bufferWait", waited, "track=${t?.title ?: "-"}")
            }
        }
        if (next.isPlaying && t != null && key != firstSoundLoggedKey && playReqAtElapsed > 0L && next.progressMs > 0L) {
            firstSoundLoggedKey = key
            val ms = now - playReqAtElapsed
            SpyLogger.event("PLAY", "firstSound ms=$ms ${pbInfo(next)}")
            if (ms > 4000L) SpyLogger.slow("playback", "firstSound", ms, "track=${t.title} artist=${t.artist}")
            playReqAtElapsed = 0L
        }
        // Audio dropout: playing while the engine has no audio loaded, or generation changed while playing without a track change.
        if (next.isPlaying && next.audioLoading && bufferingSinceElapsed > 0L && now - bufferingSinceElapsed > 250L && !backgroundEvent) {
            // Log once per second while an active playback keeps waiting for audio.
            if (now - lastAnomalyAtElapsed > 1000L) {
                lastAnomalyAtElapsed = now
                SpyLogger.event("PLAY", "dropout audioMissingWaitMs=${now - bufferingSinceElapsed} ${pbInfo(next)}")
            }
        }
        if (lastLoggedGeneration >= 0L && next.playbackGeneration != lastLoggedGeneration && next.isPlaying && prevTrackId == key && next.progressMs < prevPosition - 2000L) {
            SpyLogger.event("PLAY", "generationRestart old=${lastLoggedGeneration} new=${next.playbackGeneration} ${pbInfo(next)}")
        }
        lastLoggedGeneration = next.playbackGeneration
        // Playback error cleared after a real recovery.
        if (next.isPlaying && lastLoggedPlaybackError != null) {
            SpyLogger.event("PLAY", "recovered ${pbInfo(next)}")
            lastLoggedPlaybackError = null
        }
        // BPM estimates and the beat map saved for this song.
        val phaseRefined = next.bpm >= 40f && next.bpm <= 600f && Math.abs(next.beatPhaseMs - prevPhaseForLog) >= 6f && now - lastBpmLogAt >= 400L
        if (bpmChanged || phaseRefined) {
            val valid = next.bpm.isFinite() && next.bpm >= 40f && next.bpm <= 600f
            if (valid) {
                SpyLogger.event("BPM", "estimate track=${t?.title ?: "-"} artist=${t?.artist ?: "-"} id=${t?.id ?: "-"} bpm=${"%.2f".format(next.bpm)} phaseMs=${"%.1f".format(next.beatPhaseMs)} prevBpm=${"%.2f".format(prevBpmForLog)} prevPhaseMs=${"%.1f".format(prevPhaseForLog)} changed=$bpmChanged")
                lastBpmLogAt = now
            }
            if (valid && key.isNotEmpty()) {
                val map = "bpm=${"%.2f".format(next.bpm)} phaseMs=${"%.1f".format(next.beatPhaseMs)}"
                val old = beatMaps[key]
                if (old == null || bpmChanged || Math.abs(parsePhase(old) - next.beatPhaseMs) > 20f) {
                    beatMaps[key] = map
                    SpyLogger.event("BEATMAP", "save trackId=$key track=\"${t?.title ?: "-"}\" artist=\"${t?.artist ?: "-"}\" $map old=${old ?: "none"} saved=1")
                }
            }
        }
    }

    private fun parsePhase(map: String): Float = Regex("phaseMs=(-?\\d+(?:\\.\\d+)?)").find(map)?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: 0f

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
        SpyLogger.event("PLAY", "queueExtend artistId=$artistId artist=\"${artistName.take(80)}\" count=$queueExtensionCount ${pbInfo()}")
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
        SpyLogger.event("PLAY", "serviceStopped userStop=$userStop ${pbInfo()}")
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
        val t0 = SystemClock.elapsedRealtime()
        SpyLogger.event("LYRICS", "load track=${track.title} artist=${track.artist} id=${track.id} translate=$translate force=$force")
        Repo.lyrics(track, translate, force) { result ->
            // Only the newest request may update the lyrics, even when the key is the same.
            if (request != lyricsRequestSeq || lyricsTrackId != key) return@lyrics
            lyrics = result
            lyricsLoading = false
            val ms = SystemClock.elapsedRealtime() - t0
            SpyLogger.event("LYRICS", "loaded track=${track.title} ms=$ms synced=${result.synced.size} plain=${result.plain.size} source=${result.source} error=${result.error ?: "none"}")
            if (result.error != null) SpyLogger.warn("LYRICS", "error track=${track.title} error=${result.error}")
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
        val picked = ordered.getOrNull(playIndex)
        playReqAtElapsed = SystemClock.elapsedRealtime()
        playReqTrackKey = picked?.id ?: ""
        firstSoundLoggedKey = ""
        SpyLogger.event("PLAY", "request action=play track=\"${(picked?.title ?: "-")}\" artist=\"${(picked?.artist ?: "-")}\" id=${picked?.id ?: "-"} posMs=0 quality=? source=${contextUri ?: label} label=$label count=${ordered.size} start=$playIndex")
        Repo.playContext(ordered, playIndex, label, contextUri) { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 900L)
            }.onFailure {
                SpyLogger.error("PLAY", "FAIL play track=${picked?.title ?: "-"} artist=${picked?.artist ?: "-"} error=${it.message}", it)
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
        if (!pause) {
            // Never resume audio without the media service: no silent playback without controls.
            if (!ensureServiceForResume()) {
                if (visible) error("Couldn't start playback. Open Rustify and try again.")
                return
            }
        }
        if (!pause) { playReqAtElapsed = SystemClock.elapsedRealtime(); firstSoundLoggedKey = "" }
        SpyLogger.event("PLAY", "request action=${if (pause) "pause" else "play"} via=button pause=$pause ${pbInfo()}")
        state = state.copy(isPlaying = !pause)
        notifyPlaybackChanged()
        pushSystemState(force = true)
        updateWidgetSnapshot()
        pushDiscordPlayback()
        if (!pause) startTicker() else stopTicker()
        saveResumeState()
        Repo.playerSetPaused(pause) { res ->
            res.onSuccess { SpyLogger.event("PLAY", "result action=${if (pause) "pause" else "play"} ok=1 ${pbInfo()}"); handler.postDelayed(delayedRefresh, 120L) }
                .onFailure {
                    SpyLogger.error("PLAY", "FAIL ${if (pause) "pause" else "play"} error=${it.message}", it)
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
        // A sleep-timer stop removes the service but keeps the song loaded; restart it before resuming.
        if (!ensureServiceForResume()) return
        playReqAtElapsed = SystemClock.elapsedRealtime(); firstSoundLoggedKey = ""
        SpyLogger.event("PLAY", "request action=play via=media pause=false ${pbInfo()}")
        state = state.copy(isPlaying = true)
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
        SpyLogger.event("PLAY", "request action=skip dir=${if (dir > 0) "next" else "previous"} pending=$pendingSkip via=queue ${pbInfo()}")
        val cb: (Result<Unit>) -> Unit = { res ->
            skipInFlight = false
            res.onSuccess {
                SpyLogger.event("PLAY", "result action=skip dir=${if (dir > 0) "next" else "previous"} ok=1 ${pbInfo()}")
                clearPlaybackError()
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 800L)
            }.onFailure {
                SpyLogger.error("PLAY", "FAIL skip dir=$dir error=${it.message}", it)
                error(it.message ?: if (dir > 0) "Couldn't skip this song." else "Couldn't go back.")
            }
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
        val oldVol = state.volume
        SpyLogger.event("PLAY", "volume old=${"%.2f".format(oldVol)} new=${"%.2f".format(v)} ${pbInfo()}")
        state = state.copy(volume = v)
        notifyPlaybackChanged()
        Repo.playerSetVolume(v) { res ->
            res.onFailure { SpyLogger.error("PLAY", "FAIL volume new=${"%.2f".format(v)} error=${it.message}", it); error(it.message ?: "Couldn't change the volume.") }
        }
    }

    fun seekTo(ms: Long) {
        val duration = state.track?.durationMs ?: 0L
        val target = if (duration > 0) ms.coerceIn(0L, duration) else ms.coerceAtLeast(0L)
        SpyLogger.event("PLAY", "request action=seek fromMs=${positionMs()} toMs=$target ${pbInfo()}")
        state = state.copy(progressMs = target)
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        lastObservedPosition = target
        lastObservedElapsed = fetchedAtElapsed
        notifyProgress()
        pushSystemState(force = true)
        saveResumeState()
        Repo.playerSeek(target) { res ->
            res.onSuccess { SpyLogger.event("PLAY", "result action=seek ok=1 toMs=$target ${pbInfo()}"); handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { SpyLogger.error("PLAY", "FAIL seek toMs=$target error=${it.message}", it); error(it.message ?: "Couldn't seek.") }
        }
    }

    fun toggleShuffle() {
        val nextShuffle = !state.shuffle
        SpyLogger.event("PLAY", "shuffle old=${state.shuffle} new=$nextShuffle ${pbInfo()}")
        Repo.playerSetShuffle(nextShuffle) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { SpyLogger.error("PLAY", "FAIL shuffle error=${it.message}", it); error(it.message ?: "Couldn't change shuffle.") }
        }
    }

    fun cycleRepeat() {
        val next = when (state.repeatMode) {
            "off" -> "context"
            "context" -> "track"
            else -> "off"
        }
        SpyLogger.event("PLAY", "repeat old=${state.repeatMode} new=$next ${pbInfo()}")
        Repo.playerSetRepeat(next) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { SpyLogger.error("PLAY", "FAIL repeat error=${it.message}", it); error(it.message ?: "Couldn't change repeat.") }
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
        SpyLogger.event("PLAY", "sleepTimer minutes=$minutes ${pbInfo()}")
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
        stopTicker()
        handler.removeCallbacks(delayedRefresh)
        WrappedStats.onPlayStopped()
        WrappedStats.resetPlayKey()
        wrappedPlayKey = ""
        app.store.sleepEndWallMs = 0L
        app.store.sleepMinutes = 0
        val saved = app.store.sleepSavedVolume.coerceIn(0.05f, 1f)
        val wasPlaying = state.isPlaying
        SpyLogger.event("PLAY", "stop reason=sleepTimer wasPlaying=$wasPlaying ${pbInfo()}")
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
        SpyLogger.event("PLAY", "reset reason=session ${pbInfo()}")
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
        playReqAtElapsed = 0L
        firstSoundLoggedKey = ""
        lastLoggedLoading = false
        bufferingSinceElapsed = 0L
        lastLoggedGeneration = -1L
        beatMaps.clear()
        SpyLogger.playbackActive = false
        paletteTrackId = null
        paletteWarmedFor = null
        lyrics = null
        lyricsLoading = false
        lyricsTrackId = null
        lyricsRequestSeq++
        queue = emptyList()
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
        const val FADE_MS = 6_000L
        private const val MAX_QUEUE_EXTENSIONS = 6
    }
}
