package io.github.twinighted.rustifymobile.core

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Real Discord Rich Presence through the official Discord Social SDK
 * (`discord_partner_sdk.jar` + `libdiscord_partner_sdk.so`, arm64).
 *
 * Android Rich Presence works without OAuth sign-in (Social SDK 1.10+): the SDK
 * talks to the installed Discord app through its RPC service when Discord is
 * installed and signed in. Rustify passes the Application ID, builds a real
 * "Listening" activity from the user's card settings and the real song, and
 * sends it only when the song, play/pause state or card settings change.
 *
 * Loading rules:
 * - The native SDK library is NEVER loaded at app startup or from Application.onCreate.
 *   It is loaded lazily only when the user turns on Share playing song in Settings.
 *   A load failure (including a Throwable) leaves Rich Presence off and shows a plain
 *   "Discord status isn't available on this device" message.
 *
 * Lifecycle rules:
 * - While playing in front, a short Handler tick pumps `Discord_RunCallbacks` so the
 *   SDK keeps the session alive and delivers result callbacks. When waiting for one
 *   update result it pumps only until that callback arrives.
 * - With Idle text on pause/stop the idle card is pushed once, then the pump stops;
 *   the SDK client stays connected only to keep that idle card visible.
 * - On hide, screen off, pause with no idle text, stop, toggle off or sign out, the
 *   client is disconnected and dropped; no pump, retry, poll or wake lock stays alive.
 * - Status text only says "Sent to Discord" after the SDK's own success
 *   callback confirms it. Nothing is faked.
 */
object DiscordRichPresence {
    data class Snapshot(
        val transportReady: Boolean,
        val status: String,
        val active: Boolean,
        val runtimeOn: Boolean,
        val initFailed: Boolean
    )

    private const val PUMP_MS = 80L
    private const val SDK_SO_LIB = "discord_partner_sdk"

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var transportReady = false
    @Volatile private var runtimeOn = false
    @Volatile private var initFailed = false
    @Volatile private var foreground = false
    @Volatile private var clientStarted = false
    @Volatile private var playingNow = false
    @Volatile private var presenceShown = false
    @Volatile private var lastKey = ""
    @Volatile private var generation = 0
    @Volatile private var pendingGen = 0
    @Volatile private var ackedGen = 0
    @Volatile private var pendingLabel = ""
    @Volatile private var status: String = "Discord status is off. Turn on Share playing song to connect."
    @Volatile private var statusListener: ((String) -> Unit)? = null
    private var activityAttached = false
    private var activityClassOk = false
    private var pumpPosted = false

    private val pumpTick = object : Runnable {
        override fun run() {
            pumpPosted = false
            if (!shouldPump()) return
            val res = Core.discordPump()
            val eventGen = res.optInt("eventGen", 0)
            if (eventGen > 0 && eventGen == pendingGen && eventGen != ackedGen) {
                ackedGen = eventGen
                if (res.optBoolean("eventOk", false)) {
                    presenceShown = true
                    setStatus("Sent to Discord: $pendingLabel")
                } else {
                    val err = res.optString("eventError", "").trim().ifEmpty { "Discord did not accept the update." }
                    setStatus("Discord did not accept the card: $err")
                    // Allow a fresh attempt on the next real change or foreground return; no retry loop.
                    lastKey = ""
                }
            }
            schedulePump()
        }
    }

    /** Pump only while playing in front, or while waiting for one presence result callback. */
    private fun shouldPump(): Boolean =
        clientStarted && foreground && (playingNow || (pendingGen > 0 && pendingGen != ackedGen))

    private fun schedulePump() {
        if (!shouldPump()) {
            stopPump()
            return
        }
        if (!pumpPosted) {
            pumpPosted = true
            main.postDelayed(pumpTick, PUMP_MS)
        }
    }

    private fun stopPump() {
        if (pumpPosted) {
            pumpPosted = false
            main.removeCallbacks(pumpTick)
        }
    }

    private fun setStatus(text: String) {
        if (status == text) return
        status = text
        val l = statusListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) l(text) else main.post { l(text) }
    }

    /** Settings registers this while visible so status text updates without rebuilding the page. */
    fun setStatusListener(listener: ((String) -> Unit)?) {
        statusListener = listener
    }

    /**
     * Loads the Discord Social SDK on demand. Called ONLY from the Settings switch when the
     * user turns on Share playing song (never from Application, Activity startup or any
     * background component). Any load error is caught so a failed init keeps the app alive
     * and leaves Rich Presence off with an honest message.
     */
    @Synchronized
    fun activate(context: Context): Snapshot {
        if (runtimeOn && transportReady && activityAttached) return snapshot()
        if (initFailed) return snapshot()
        try {
            // With extractNativeLibs=false the .so stays inside the APK (not in nativeLibraryDir).
            // Load it through the app class loader first, then let the Rust bridge resolve the
            // already-loaded library by soname. Class.forName also initialises the wrapper jar
            // and its bundled WebRTC helper classes (libwebrtc.jar).
            System.loadLibrary(SDK_SO_LIB)
            val hasClass = runCatching { Class.forName("com.discord.socialsdk.DiscordSocialSdkInit") }.isSuccess
            activityClassOk = hasClass
            transportReady = hasClass && Core.discordAvailable()
            if (!transportReady) {
                initFailed = true
                runtimeOn = false
                status = "Discord status isn't available on this device."
                return snapshot()
            }
            attachActivity(context)
            if (!activityAttached) {
                initFailed = true
                transportReady = false
                runtimeOn = false
                status = "Discord status isn't available on this device."
                return snapshot()
            }
            runtimeOn = true
            foreground = true
            initFailed = false
            status = "Discord Social SDK is ready. Turn on Share playing song to show your music on Discord."
        } catch (t: Throwable) {
            // Includes LinkageError, UnsatisfiedLinkError and any exception from the wrapper.
            transportReady = false
            runtimeOn = false
            activityAttached = false
            initFailed = true
            status = "Discord status isn't available on this device."
        }
        return snapshot()
    }

    /** Gives the SDK the real Activity for its RPC service binding after lazy activation. */
    private fun attachActivity(context: Context) {
        if (!activityClassOk) return
        val current = context as? Activity ?: return
        try {
            com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity(current)
            activityAttached = true
        } catch (t: Throwable) {
            activityAttached = false
        }
    }

    /** MainActivity calls this on resume/pause/stop so no work runs hidden or with the screen off. */
    fun setForeground(on: Boolean) {
        if (foreground == on) return
        foreground = on
        if (!on) {
            shutdownClient("Not sent: app is in the background.")
        }
    }

    private fun shutdownClient(newStatus: String?) {
        stopPump()
        if (clientStarted) {
            runCatching { Core.discordShutdown() }
            clientStarted = false
        }
        presenceShown = false
        lastKey = ""
        playingNow = false
        generation = 0
        pendingGen = 0
        ackedGen = 0
        if (newStatus != null) setStatus(newStatus)
    }

    /**
     * Called by PlayerController on real song or play/pause changes, and by
     * MainActivity on resume and after Discord card settings change. No timer
     * lives here except the SDK callback pump while a client is actually active.
     */
    fun onPlaybackChanged(state: PlaybackState, spotifySignedIn: Boolean) {
        val settings = AppState.settings
        // Never load or touch the SDK before the user switches it on in Settings.
        if (!runtimeOn) return
        if (!transportReady) {
            if (settings.discordPresence) setStatus("Discord status isn't available on this device.")
            return
        }
        if (!settings.discordPresence) {
            if (clientStarted || presenceShown) shutdownClient(null)
            setStatus("Sharing is off. Turn on Share playing song to show your music on Discord.")
            return
        }
        if (!foreground) {
            shutdownClient("Not sent: app is in the background.")
            return
        }
        val payload = DiscordCard.build(DiscordCard.optionsFrom(settings), state.track, state.isPlaying, state.progressMs)
        playingNow = payload != null && !payload.idle
        if (payload == null) {
            if (clientStarted || presenceShown) {
                if (clientStarted) {
                    Core.discordClear()
                    Core.discordPump()
                }
                shutdownClient(null)
            }
            setStatus(if (state.track == null) "Not sent: nothing is playing." else "Cleared on Discord: paused.")
            return
        }
        val key = listOf(
            payload.name, payload.details, payload.state, payload.largeImage, payload.largeText,
            payload.startSec.toString(), payload.endSec.toString(), payload.idle.toString()
        ).joinToString("|")
        if (key == lastKey && clientStarted && pendingGen > 0) {
            schedulePump()
            return
        }
        if (!clientStarted) {
            if (!activityAttached) {
                setStatus("Not sent: the Discord Social SDK Activity is not registered yet.")
                return
            }
            val appId = settings.discordAppId.toLongOrNull()
            if (appId == null) {
                setStatus("Not sent: enter a 17 to 20 digit Discord Application ID first.")
                return
            }
            val start = Core.discordStart(appId)
            if (!start.optBoolean("ok", false)) {
                val err = start.optString("error", "could not start the Discord SDK client")
                setStatus("Discord Social SDK could not start: $err")
                return
            }
            clientStarted = true
            presenceShown = false
        }
        generation = (generation + 1).coerceAtMost(1_000_000)
        val gen = generation
        pendingGen = gen
        ackedGen = 0
        pendingLabel = payload.label
        val res = Core.discordUpdate(
            payload.name,
            payload.details,
            payload.state,
            payload.largeImage,
            payload.largeText,
            payload.startSec,
            payload.endSec,
            gen
        )
        if (!res.optBoolean("ok", false)) {
            val err = res.optString("error", "update failed")
            lastKey = ""
            setStatus("Discord update could not be sent: $err")
            return
        }
        lastKey = key
        setStatus(if (payload.idle) "Sending idle card to Discord…" else "Sending to Discord: ${payload.label}")
        schedulePump()
    }

    /**
     * Clears any presence, disconnects the native client and resets runtime state so a
     * later toggle-on re-attaches the current Activity. Safe when never activated.
     */
    fun clear() {
        shutdownClient(null)
        runtimeOn = false
        foreground = false
        activityAttached = false
        val message = if (initFailed) "Discord status isn't available on this device."
        else "Sharing is off. Turn on Share playing song to show your music on Discord."
        setStatus(message)
    }

    /** MainActivity onDestroy: stops everything and drops the native SDK client. */
    fun shutdown() {
        statusListener = null
        shutdownClient(null)
        runtimeOn = false
        foreground = false
        activityAttached = false
    }

    fun snapshot(): Snapshot = Snapshot(
        transportReady = transportReady,
        status = status,
        active = clientStarted && presenceShown,
        runtimeOn = runtimeOn,
        initFailed = initFailed
    )
}
