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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One source of truth for playback.
 *
 * Real mode: the on-device Rust playback engine (snapshot polled only while
 * the UI is visible AND playing, then stopped). Demo mode: a local preview
 * clock that runs only while visible and playing. Nothing ticks while paused
 * or hidden.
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

    var visible: Boolean = false
        private set

    /** Demo preview is only possible while signed out. */
    val isDemo: Boolean get() = Repo.isDemo

    private val handler = Handler(Looper.getMainLooper())
    private var ticking = false
    private var fetchedAtElapsed = 0L
    private var lastPollElapsed = 0L
    private var lyricsTrackId: String? = null
    private var lyricsRequestSeq = 0L
    private var sessionEpoch = 0
    private var lastErrorSerial = 0L
    private var lastEndSerial = 0L
    private var lastOrder: List<Track> = emptyList()
    private var lastIndex: Int = 0
    private var lastLabel: String = "Queue"
    private var lastContextUri: String? = null
    private var canvasTrackId: String? = null
    private var canvasResolvedUrl: String? = null
    private var serviceRunning = false

    // Demo preview state (no audio; clearly labelled in the UI).
    private var demoQueue: List<Track> = emptyList()
    private var demoIndex: Int = 0
    private var demoPlaying: Boolean = false
    private var demoPosBase: Long = 0L
    private var demoBaseElapsed: Long = 0L
    private var demoShuffle: Boolean = false
    private var demoRepeat: String = "off"
    private var demoContextUri: String? = null

    private val delayedRefresh = Runnable { refreshNow() }

    private val tick = object : Runnable {
        override fun run() {
            if (!visible || !state.isPlaying) {
                ticking = false
                return
            }
            if (isDemo) {
                val track = demoQueue.getOrNull(demoIndex)
                if (track != null && demoPosition() >= track.durationMs) {
                    onDemoTrackEnded()
                    return
                }
                notifyProgress()
            } else {
                if (!AppState.signedIn) {
                    ticking = false
                    stopTicker()
                    return
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastPollElapsed >= POLL_INTERVAL_MS) {
                    lastPollElapsed = now
                    pollNow()
                }
                notifyProgress()
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    init {
        DemoCatalog.playerProvider = { demoState() }
        DemoCatalog.queueProvider = { demoQueue.drop(demoIndex + 1) }
    }

    fun addListener(l: Listener) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    private fun notifyTrackChanged() { for (l in listeners) l.onTrackChanged() }
    private fun notifyPlaybackChanged() { for (l in listeners) l.onPlaybackChanged() }
    private fun notifyProgress() { for (l in listeners) l.onProgress() }
    private fun notifyLyrics() { for (l in listeners) l.onLyricsChanged() }
    private fun notifyQueue() { for (l in listeners) l.onQueueChanged() }
    private fun notifyPlaybackError() { for (l in listeners) l.onPlaybackErrorChanged() }
    private fun notifyNotice() { for (l in listeners) l.onNotice() }

    private fun error(message: String) {
        for (l in listeners) l.onError(message)
    }

    /** Shares a short one-off message with the UI (shown in the player, not over lyrics). */
    fun postNotice(message: String) {
        if (message.isEmpty()) return
        notice = message
        notifyNotice()
    }

    private fun clearPlaybackError() {
        if (playbackError == null) return
        playbackError = null
        notifyPlaybackError()
    }

    private fun failPlayback(message: String) {
        playbackError = message.ifBlank { "Couldn't play this song. Tap Retry." }
        notifyPlaybackError()
    }

    // ---- Position ----

    fun positionMs(): Long {
        if (isDemo) return demoPosition()
        val s = state
        if (!s.isPlaying) return s.progressMs
        val delta = SystemClock.elapsedRealtime() - fetchedAtElapsed
        val max = s.track?.durationMs ?: Long.MAX_VALUE
        return (s.progressMs + delta).coerceIn(0L, if (max > 0) max else Long.MAX_VALUE)
    }

    private fun demoPosition(): Long {
        val track = demoQueue.getOrNull(demoIndex) ?: return 0L
        if (!demoPlaying) return demoPosBase.coerceIn(0L, track.durationMs)
        val pos = demoPosBase + (SystemClock.elapsedRealtime() - demoBaseElapsed)
        return pos.coerceIn(0L, track.durationMs)
    }

    private fun demoState(): PlaybackState {
        val track = demoQueue.getOrNull(demoIndex)
        return PlaybackState(
            isPlaying = demoPlaying && track != null,
            track = track,
            deviceId = "demo_device",
            deviceName = "Demo preview",
            progressMs = demoPosition(),
            volume = 0.8f,
            bpm = 0f,
            shuffle = demoShuffle,
            repeatMode = demoRepeat,
            contextUri = demoContextUri,
            demo = true
        )
    }

    // ---- Visibility and ticker ----

    fun setVisible(visibleNow: Boolean) {
        if (visible == visibleNow) return
        visible = visibleNow
        if (visibleNow) {
            if (isDemo) {
                // Resume the demo clock from the frozen position: hidden time never counts.
                demoBaseElapsed = SystemClock.elapsedRealtime()
                applyState(demoState())
            } else {
                refreshNow()
            }
            if (state.isPlaying) startTicker()
        } else {
            stopTicker()
            handler.removeCallbacks(delayedRefresh)
            if (isDemo) {
                demoPosBase = demoPosition()
                demoBaseElapsed = SystemClock.elapsedRealtime()
            }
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
        if (isDemo) {
            applyState(demoState())
            return
        }
        if (!AppState.signedIn || !visible) return
        val epoch = sessionEpoch
        Repo.playerSnapshot { result ->
            if (epoch != sessionEpoch) return@playerSnapshot
            result.onSuccess { applySnapshot(it) }
                .onFailure { error(it.message ?: "Couldn't read the player.") }
        }
    }

    private fun pollNow() {
        if (isDemo || !visible || !AppState.signedIn) return
        val epoch = sessionEpoch
        Repo.playerSnapshot { result ->
            if (epoch != sessionEpoch) return@playerSnapshot
            result.onSuccess { applySnapshot(it) }
        }
    }

    private fun applySnapshot(snap: PlayerSnapshot) {
        val prevTrackId = state.track?.id
        val prevPlaying = state.isPlaying
        val prevBpm = state.bpm
        val wasDemo = state.demo
        val queueChanged = queue != snap.queue
        var next = snap.state
        val snapTrack = next.track
        if (canvasResolvedUrl != null && snapTrack != null && snapTrack.id == canvasTrackId && snapTrack.canvasUrl == null) {
            next = next.copy(track = snapTrack.copy(canvasUrl = canvasResolvedUrl))
        }
        state = next
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        queue = snap.queue
        val newTrackId = next.track?.id
        if (newTrackId != prevTrackId || isDemo != wasDemo) {
            loadLyrics(next.track)
            resolveCanvas(next.track)
            notifyTrackChanged()
        }
        if (queueChanged) notifyQueue()
        syncService(next.isPlaying && !isDemo)
        val bpmChanged = Math.abs(next.bpm - prevBpm) > 0.05f
        if (next.isPlaying != prevPlaying || bpmChanged) {
            notifyPlaybackChanged()
            if (next.isPlaying != prevPlaying) {
                if (next.isPlaying) startTicker() else stopTicker()
            }
        }
        if (next.isPlaying && visible && !ticking) startTicker()
        val snapError = snap.error
        if (snapError != null) {
            if (snap.errorSerial != lastErrorSerial) {
                lastErrorSerial = snap.errorSerial
                playbackError = snapError
                notifyPlaybackError()
            }
        } else if (next.isPlaying && playbackError != null) {
            playbackError = null
            notifyPlaybackError()
        }
        if (snap.endSerial != lastEndSerial) {
            val grew = snap.endSerial > lastEndSerial
            lastEndSerial = snap.endSerial
            if (grew && snap.endSerial > 0L) postNotice("End of queue.")
        }
        notifyProgress()
    }

    private fun resolveCanvas(track: Track?) {
        canvasTrackId = track?.id
        canvasResolvedUrl = null
        val t = track ?: return
        if (isDemo || t.demo) return
        if (!t.canvasUrl.isNullOrEmpty()) {
            canvasResolvedUrl = t.canvasUrl
            return
        }
        if (!AppState.settings.canvas) return
        Repo.canvasUrl(t) { url ->
            if (url != null && canvasTrackId == t.id) {
                canvasResolvedUrl = url
                val current = state.track
                if (current != null && current.id == t.id && current.canvasUrl == null) {
                    state = state.copy(track = current.copy(canvasUrl = url))
                    notifyTrackChanged()
                }
            }
        }
    }

    private fun applyState(next: PlaybackState) {
        val prevTrackId = state.track?.id
        val prevPlaying = state.isPlaying
        val prevBpm = state.bpm
        val wasDemo = state.demo
        state = next
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        val newTrackId = next.track?.id
        if (newTrackId != prevTrackId || (isDemo != wasDemo)) {
            loadLyrics(next.track)
            queue = if (isDemo) demoQueue.drop(demoIndex + 1) else queue
            notifyTrackChanged()
        }
        syncService(next.isPlaying && !isDemo)
        val bpmChanged = Math.abs(next.bpm - prevBpm) > 0.05f
        if (next.isPlaying != prevPlaying || bpmChanged) {
            notifyPlaybackChanged()
            if (next.isPlaying != prevPlaying) {
                if (next.isPlaying) startTicker() else stopTicker()
            }
        }
        if (next.isPlaying && visible && !ticking) startTicker()
        notifyProgress()
    }

    /** Foreground service keeps real on-device audio alive in the background; demo never starts it. */
    private fun syncService(playing: Boolean) {
        if (playing) {
            // Never start from a stale poll callback while hidden: Android would refuse it.
            if (!visible) return
            // Retry if the service was refused or destroyed and is no longer active.
            if (serviceRunning && PlaybackService.active) return
            if (PlaybackService.start(app)) serviceRunning = true
        } else {
            if (!serviceRunning && !PlaybackService.active) return
            serviceRunning = false
            PlaybackService.stop(app)
        }
    }

    /** Same rule as the Rust engine: only spotify:track:<id> items can be played. */
    private fun isPlayableTrack(t: Track): Boolean {
        if (t.demo || t.title.isBlank()) return false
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
        Repo.lyrics(track, translate, force) { result ->
            // Only the newest request may update the lyrics, even when the key is the same.
            if (request != lyricsRequestSeq || lyricsTrackId != key) return@lyrics
            lyrics = result
            lyricsLoading = false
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
        if (isDemo) {
            queue = demoQueue.drop(demoIndex + 1)
            notifyQueue()
            return
        }
        notifyQueue()
        refreshNow()
    }

    // ---- Playback commands ----

    fun playTracks(tracks: List<Track>, startIndex: Int = 0, contextUri: String? = null) {
        if (tracks.isEmpty()) {
            error("No playable tracks here.")
            return
        }
        val demoMode = isDemo
        val accepts: (Track) -> Boolean = if (demoMode) { t -> t.uri.isNotEmpty() } else { t -> isPlayableTrack(t) }
        val pickedUri = tracks.getOrNull(startIndex.coerceIn(0, tracks.size - 1))?.takeIf(accepts)?.uri
        val valid = tracks.filter(accepts)
        if (valid.isEmpty()) {
            error("No playable tracks here.")
            return
        }
        // Resolve the tapped song after filtering so the index matches the native queue.
        val start = if (pickedUri != null) {
            valid.indexOfFirst { it.uri == pickedUri }.coerceAtLeast(0)
        } else {
            startIndex.coerceIn(0, valid.size - 1)
        }
        clearPlaybackError()
        if (demoMode) {
            val ordered = if (AppState.settings.smartShuffle && valid.size > 1) {
                val picked = valid[start]
                listOf(picked) + Repo.smartShuffleOrder(valid.filter { it.id != picked.id })
            } else valid
            demoQueue = ordered
            demoIndex = ordered.indexOfFirst { it.uri == valid[start].uri }.coerceAtLeast(0)
            demoContextUri = contextUri
            demoPlaying = true
            demoPosBase = 0L
            demoBaseElapsed = SystemClock.elapsedRealtime()
            demoShuffle = AppState.settings.smartShuffle
            applyState(demoState())
            startTicker()
            return
        }
        val ordered: List<Track>
        val playIndex: Int
        if (AppState.settings.smartShuffle && valid.size > 2) {
            val picked = valid[start]
            ordered = listOf(picked) + Repo.smartShuffleOrder(valid.filter { it.id != picked.id })
            playIndex = 0
        } else {
            ordered = valid
            playIndex = start
        }
        val label = if (ordered.size == 1) "Single" else "Queue"
        startPlayback(ordered, playIndex, label, contextUri)
    }

    /** Sends a real play request to the Rust engine and remembers it for Retry. */
    private fun startPlayback(ordered: List<Track>, playIndex: Int, label: String, contextUri: String?) {
        lastOrder = ordered
        lastIndex = playIndex.coerceIn(0, (ordered.size - 1).coerceAtLeast(0))
        lastLabel = label
        lastContextUri = contextUri
        clearPlaybackError()
        // Start the foreground service right away while the screen is still in front;
        // if the user leaves before the network call returns, audio still has a service.
        syncService(true)
        Repo.playContext(ordered, playIndex, label, contextUri) { res ->
            res.onSuccess {
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 900L)
            }.onFailure {
                if (!state.isPlaying) syncService(false)
                failPlayback(it.message ?: "Couldn't start playback. Tap Retry.")
            }
        }
    }

    /** Retries the failed song, or the queue around the current song. */
    fun retryPlayback() {
        if (isDemo) return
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

    fun togglePlay() {
        val track = state.track
        if (track == null) {
            error("Choose a song to begin.")
            return
        }
        if (isDemo) {
            if (demoPlaying) {
                demoPosBase = demoPosition()
                demoBaseElapsed = SystemClock.elapsedRealtime()
                demoPlaying = false
            } else {
                if (demoPosBase >= track.durationMs) demoPosBase = 0L
                demoBaseElapsed = SystemClock.elapsedRealtime()
                demoPlaying = true
            }
            applyState(demoState())
            return
        }
        if (!state.isPlaying && playbackError != null) {
            // Pressing play after a failure retries the song instead of sending a pause toggle to a dead queue.
            retryPlayback()
            return
        }
        val pause = state.isPlaying
        // Optimistic service update while visible; the failure path restores it.
        if (pause) syncService(false) else syncService(true)
        Repo.playerSetPaused(pause) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 120L) }
                .onFailure {
                    if (visible) syncService(state.isPlaying)
                    error(it.message ?: if (pause) "Couldn't pause." else "Couldn't play.")
                }
        }
    }

    fun next() {
        if (isDemo) {
            if (demoQueue.isEmpty()) return
            if (demoIndex + 1 < demoQueue.size) {
                demoIndex++
            } else if (demoRepeat == "context") {
                demoIndex = 0
            } else {
                postNotice("End of queue.")
                return
            }
            demoPosBase = 0L
            demoBaseElapsed = SystemClock.elapsedRealtime()
            demoPlaying = true
            applyState(demoState())
            return
        }
        Repo.playerNext { res ->
            res.onSuccess {
                clearPlaybackError()
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 800L)
            }.onFailure { error(it.message ?: "Couldn't skip this song.") }
        }
    }

    fun previous() {
        if (isDemo) {
            if (demoQueue.isEmpty()) return
            if (demoPosition() > 3000L) {
                demoPosBase = 0L
            } else if (demoIndex > 0) {
                demoIndex--
            } else if (demoRepeat == "context") {
                demoIndex = demoQueue.lastIndex
            }
            demoBaseElapsed = SystemClock.elapsedRealtime()
            applyState(demoState())
            return
        }
        Repo.playerPrevious { res ->
            res.onSuccess {
                clearPlaybackError()
                handler.postDelayed(delayedRefresh, 150L)
                handler.postDelayed(delayedRefresh, 800L)
            }.onFailure { error(it.message ?: "Couldn't go back.") }
        }
    }

    /** Volume slider 0..1. Changes are sent to the native engine; no polling timer is added. */
    fun setVolume(value: Float) {
        val v = if (value.isFinite()) value.coerceIn(0f, 1f) else 0.8f
        if (isDemo) return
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
        if (isDemo) {
            demoPosBase = target
            demoBaseElapsed = SystemClock.elapsedRealtime()
            applyState(demoState())
            return
        }
        state = state.copy(progressMs = target)
        fetchedAtElapsed = SystemClock.elapsedRealtime()
        notifyProgress()
        Repo.playerSeek(target) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { error(it.message ?: "Couldn't seek.") }
        }
    }

    fun toggleShuffle() {
        if (isDemo) {
            demoShuffle = !demoShuffle
            applyState(demoState())
            return
        }
        Repo.playerSetShuffle(!state.shuffle) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { error(it.message ?: "Couldn't change shuffle.") }
        }
    }

    fun cycleRepeat() {
        val next = when (state.repeatMode) {
            "off" -> "context"
            "context" -> "track"
            else -> "off"
        }
        if (isDemo) {
            demoRepeat = next
            applyState(demoState())
            return
        }
        Repo.playerSetRepeat(next) { res ->
            res.onSuccess { handler.postDelayed(delayedRefresh, 200L) }
                .onFailure { error(it.message ?: "Couldn't change repeat.") }
        }
    }

    private fun onDemoTrackEnded() {
        val track = demoQueue.getOrNull(demoIndex) ?: return
        if (demoRepeat == "track") {
            demoPosBase = 0L
            demoBaseElapsed = SystemClock.elapsedRealtime()
            applyState(demoState())
            return
        }
        if (AppState.settings.autoAdvance && demoIndex + 1 < demoQueue.size) {
            demoIndex++
            demoPosBase = 0L
            demoBaseElapsed = SystemClock.elapsedRealtime()
            applyState(demoState())
            return
        }
        if (AppState.settings.autoAdvance && demoRepeat == "context") {
            demoIndex = 0
            demoPosBase = 0L
            demoBaseElapsed = SystemClock.elapsedRealtime()
            applyState(demoState())
            return
        }
        demoPosBase = track.durationMs
        demoPlaying = false
        applyState(demoState())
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

    // ---- Sleep timer (single system alarm; no polling timer) ----

    fun setSleepTimer(minutes: Int) {
        val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            app, 0, Intent(app, SleepTimerReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (minutes <= 0) {
            am.cancel(pi)
            app.store.sleepEndWallMs = 0L
            app.store.sleepMinutes = 0
        } else {
            app.store.sleepMinutes = minutes
            val triggerAt = System.currentTimeMillis() + minutes * 60_000L
            app.store.sleepEndWallMs = triggerAt
            am.setWindow(AlarmManager.RTC_WAKEUP, triggerAt, 15_000L, pi)
        }
        notifyPlaybackChanged()
    }

    fun sleepTimerRemainingMinutes(): Int {
        val end = app.store.sleepEndWallMs
        val left = end - System.currentTimeMillis()
        if (left <= 0) return 0
        return ((left + 59_999L) / 60_000L).toInt()
    }

    fun onSleepTimerFired() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { onSleepTimerFired() }
            return
        }
        stopTicker()
        if (isDemo) {
            if (visible) {
                demoPosBase = demoPosition()
            } else {
                // Hidden: keep the frozen position so the hidden time never counts.
                val track = demoQueue.getOrNull(demoIndex)
                demoPosBase = demoPosBase.coerceIn(0L, track?.durationMs ?: demoPosBase)
            }
            demoBaseElapsed = SystemClock.elapsedRealtime()
            demoPlaying = false
            applyState(demoState())
        } else {
            syncService(false)
            if (state.isPlaying) {
                state = state.copy(isPlaying = false)
                notifyPlaybackChanged()
                notifyProgress()
            }
            // Pause the native player even if no snapshot arrived yet (for example
            // playback started just before the app was hidden).
            if (AppState.signedIn) Repo.playerSetPaused(true)
        }
        if (isDemo) syncService(false)
    }

    fun resetForSession() {
        sessionEpoch++
        stopTicker()
        syncService(false)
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
        canvasTrackId = null
        canvasResolvedUrl = null
        lyrics = null
        lyricsLoading = false
        lyricsTrackId = null
        lyricsRequestSeq++
        queue = emptyList()
        demoQueue = emptyList()
        demoIndex = 0
        demoPlaying = false
        demoPosBase = 0L
        demoBaseElapsed = 0L
        demoShuffle = false
        demoRepeat = "off"
        demoContextUri = null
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
    }
}
