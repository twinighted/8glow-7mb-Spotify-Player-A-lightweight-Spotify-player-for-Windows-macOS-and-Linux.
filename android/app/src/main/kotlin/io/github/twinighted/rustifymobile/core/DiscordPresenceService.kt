package io.github.twinighted.rustifymobile.core

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import com.discord.socialsdk.DiscordSocialSdkInit
import org.json.JSONObject
import java.io.File

/**
 * Isolated Rich Presence host. This service runs only in the `:discord` process
 * declared in AndroidManifest.xml. Everything that touches the Discord Social
 * SDK native library, builds the card or updates status lives here and nowhere
 * else in the app:
 * - System.loadLibrary("discord_partner_sdk")
 * - DiscordSocialSdkInit engine context
 * - DiscordCard payload building from raw track state and saved card settings
 * - Core.discordAvailable / Start / Update / Clear / Pump / Shutdown
 * - the 80 ms callback pump while a card is active in front
 * - teardown on deactivate, unbind and destroy
 *
 * The service is bound-only and never started at app startup. If the native
 * SDK aborts in JNI_OnLoad or anywhere else, only this process dies; the main
 * app detects the binder death and keeps running with Rich Presence off.
 */
class DiscordPresenceService : Service() {
    private data class PendingState(
        val visible: Boolean,
        val hasTrack: Boolean,
        val playing: Boolean,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val artUrl: String,
        val positionMs: Long
    )

    /** Context shell for DiscordSocialSdkInit.setEngineActivity (no UI is shown). */
    private class EngineHostActivity : Activity() {
        fun attachEngine(context: Context) {
            attachBaseContext(context)
        }
    }

    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                DiscordPresenceProtocol.MSG_ACTIVATE -> onActivate(msg)
                DiscordPresenceProtocol.MSG_SET_STATE -> onSetState(msg)
                DiscordPresenceProtocol.MSG_SET_SIGN_IN -> onSetSignIn(msg)
                DiscordPresenceProtocol.MSG_DEACTIVATE -> {
                    teardown()
                    stopSelf()
                }
            }
        }
    }
    private val messenger = Messenger(handler)

    private var replyTo: Messenger? = null
    private var attemptId = 0
    private var activated = false
    private var appId = 0L
    private var signedIn = false
    private var foreground = true
    private var pendingState: PendingState? = null

    private var clientStarted = false
    private var playingNow = false
    private var presenceShown = false
    private var lastKey = ""
    private var generation = 0
    private var pendingGen = 0
    private var ackedGen = 0
    private var pendingLabel = ""
    private var status = DiscordPresenceProtocol.STATUS_OFF
    private var pumpPosted = false

    private val pumpTick = object : Runnable {
        override fun run() {
            pumpPosted = false
            if (!shouldPump()) return
            val res = runCatching { Core.discordPump() }.getOrDefault(JSONObject())
            val eventGen = res.optInt("eventGen", 0)
            if (eventGen > 0 && eventGen == pendingGen && eventGen != ackedGen) {
                ackedGen = eventGen
                if (res.optBoolean("eventOk", false)) {
                    presenceShown = true
                    status = "Sent to Discord: $pendingLabel"
                } else {
                    val err = res.optString("eventError", "").trim().ifEmpty { "Discord did not accept the update." }
                    status = "Discord did not accept the card: $err"
                    // Allow a fresh attempt on the next real change or foreground return; no retry loop.
                    lastKey = ""
                }
                sendStatus()
            }
            schedulePump()
        }
    }

    private fun shouldPump(): Boolean =
        activated && clientStarted && foreground &&
            (playingNow || (pendingGen > 0 && pendingGen != ackedGen))

    private fun schedulePump() {
        if (!shouldPump()) {
            stopPump()
            return
        }
        if (!pumpPosted) {
            pumpPosted = true
            handler.postDelayed(pumpTick, PUMP_MS)
        }
    }

    private fun stopPump() {
        if (pumpPosted) {
            pumpPosted = false
            handler.removeCallbacks(pumpTick)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Deliberately empty: no SDK load, no native library, no timer.
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        stopSelf()
        // Bound-only service: after deactivate/unbind, exit the :discord process now so
        // it cannot linger as an empty cached process while Rich Presence is off.
        Process.killProcess(Process.myPid())
        return false
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun onActivate(msg: Message) {
        replyTo = msg.replyTo
        val data = msg.data
        attemptId = data.getInt(DiscordPresenceProtocol.KEY_ATTEMPT_ID, 0)
        appId = data.getLong(DiscordPresenceProtocol.KEY_APP_ID, 0L)
        val publicKey = data.getString(DiscordPresenceProtocol.KEY_PUBLIC_KEY).orEmpty()
        if (activated) {
            if (pendingState == null) status = "Discord Social SDK is ready."
            sendActivateResult(true)
            if (pendingState != null) evaluateState()
            return
        }
        try {
            if (!publicKey.matches(Regex("[0-9a-f]{64}"))) {
                throw IllegalArgumentException("Discord public key is not valid")
            }
            // The only native SDK load in the whole app. Runs in the :discord process.
            System.loadLibrary("discord_partner_sdk")
            val host = EngineHostActivity()
            host.attachEngine(applicationContext)
            DiscordSocialSdkInit.setEngineActivity(host)
            if (!Core.discordAvailable()) {
                throw IllegalStateException("Discord Social SDK bridge is not available")
            }
            activated = true
            clientStarted = false
            playingNow = false
            presenceShown = false
            lastKey = ""
            generation = 0
            pendingGen = 0
            ackedGen = 0
            status = "Discord Social SDK is ready."
            sendActivateResult(true)
            // Wait for the client's first state message; do not emit an empty-state status here.
            if (pendingState != null) evaluateState()
        } catch (t: Throwable) {
            val target = replyTo
            teardown()
            status = DiscordPresenceProtocol.STATUS_FAILED
            replyTo = target
            sendActivateResult(false)
            sendStatus()
            replyTo = null
            stopSelf()
        }
    }

    private fun onSetSignIn(msg: Message) {
        signedIn = msg.data.getBoolean(DiscordPresenceProtocol.KEY_SIGNED_IN, false)
    }

    private fun onSetState(msg: Message) {
        val d = msg.data
        pendingState = PendingState(
            visible = d.getBoolean(DiscordPresenceProtocol.KEY_VISIBLE, true),
            hasTrack = d.getBoolean(DiscordPresenceProtocol.KEY_HAS_TRACK, false),
            playing = d.getBoolean(DiscordPresenceProtocol.KEY_PLAYING, false),
            title = d.getString(DiscordPresenceProtocol.KEY_TITLE).orEmpty(),
            artist = d.getString(DiscordPresenceProtocol.KEY_ARTIST).orEmpty(),
            album = d.getString(DiscordPresenceProtocol.KEY_ALBUM).orEmpty(),
            durationMs = d.getLong(DiscordPresenceProtocol.KEY_DURATION_MS, 0L),
            artUrl = d.getString(DiscordPresenceProtocol.KEY_ART_URL).orEmpty(),
            positionMs = d.getLong(DiscordPresenceProtocol.KEY_POSITION_MS, 0L)
        )
        foreground = pendingState?.visible ?: true
        evaluateState()
    }

    private fun readCardOptions(): DiscordCard.Options {
        val file = File(filesDir, "settings.json")
        val json = runCatching {
            if (file.exists() && file.length() in 1L..500_000L) JSONObject(file.readText()) else null
        }.getOrNull()
        return DiscordCard.optionsFromJson(json)
    }

    private fun evaluateState() {
        if (!activated) return
        val st = pendingState
        if (!foreground) {
            shutdownClient("Not sent: app is in the background.")
            sendStatus()
            return
        }
        val track = if (st != null && st.hasTrack) {
            Track(
                id = "",
                uri = "",
                title = st.title,
                artist = st.artist,
                artistId = "",
                album = st.album,
                albumId = "",
                artUrl = st.artUrl,
                durationMs = st.durationMs
            )
        } else null
        val payload = if (st != null) {
            DiscordCard.build(readCardOptions(), track, st.playing, st.positionMs)
        } else null
        playingNow = payload != null && !payload.idle
        if (payload == null) {
            if (clientStarted || presenceShown) {
                if (clientStarted) {
                    runCatching { Core.discordClear() }
                    runCatching { Core.discordPump() }
                }
                shutdownClient(null)
            }
            status = when {
                st == null || !st.hasTrack || st.title.isEmpty() -> "Not sent: nothing is playing."
                !st.playing -> "Cleared on Discord: paused."
                else -> "Not sent: nothing to show."
            }
            sendStatus()
            return
        }
        val key = listOf(
            payload.name, payload.details, payload.state, payload.largeImage, payload.largeText,
            payload.startSec.toString(), payload.endSec.toString(), payload.idle.toString()
        ).joinToString("|")
        if (key == lastKey && clientStarted && pendingGen > 0) {
            schedulePump()
            sendStatus()
            return
        }
        if (!clientStarted) {
            val start = runCatching { Core.discordStart(appId) }.getOrDefault(JSONObject())
            if (!start.optBoolean("ok", false)) {
                val err = start.optString("error", "could not start the Discord SDK client")
                status = "Discord Social SDK could not start: $err"
                sendStatus()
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
        val res = runCatching {
            Core.discordUpdate(
                payload.name, payload.details, payload.state, payload.largeImage, payload.largeText,
                payload.startSec, payload.endSec, gen
            )
        }.getOrDefault(JSONObject())
        if (!res.optBoolean("ok", false)) {
            val err = res.optString("error", "update failed")
            lastKey = ""
            status = "Discord update could not be sent: $err"
            sendStatus()
            return
        }
        lastKey = key
        status = if (payload.idle) "Sending idle card to Discord…" else "Sending to Discord: ${payload.label}"
        sendStatus()
        schedulePump()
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
        if (newStatus != null) status = newStatus
    }

    private fun teardown() {
        stopPump()
        if (clientStarted) {
            runCatching { Core.discordClear() }
            runCatching { Core.discordPump() }
            runCatching { Core.discordShutdown() }
        }
        clientStarted = false
        presenceShown = false
        playingNow = false
        lastKey = ""
        generation = 0
        pendingGen = 0
        ackedGen = 0
        pendingState = null
        activated = false
        replyTo = null
    }

    private fun sendActivateResult(ok: Boolean) {
        val target = replyTo ?: return
        val data = Bundle().apply {
            putInt(DiscordPresenceProtocol.KEY_ATTEMPT_ID, attemptId)
            putBoolean(DiscordPresenceProtocol.KEY_OK, ok)
            putString(DiscordPresenceProtocol.KEY_STATUS, status)
        }
        runCatching {
            target.send(Message.obtain(null, DiscordPresenceProtocol.MSG_ACTIVATE_RESULT).apply { this.data = data })
        }.onFailure { /* main may have unbound */ }
    }

    private fun sendStatus() {
        val target = replyTo ?: return
        val data = Bundle().apply {
            putInt(DiscordPresenceProtocol.KEY_ATTEMPT_ID, attemptId)
            putString(DiscordPresenceProtocol.KEY_STATUS, status)
            putBoolean(DiscordPresenceProtocol.KEY_TRANSPORT_READY, activated)
            putBoolean(DiscordPresenceProtocol.KEY_SIGNED_IN, signedIn)
        }
        try {
            target.send(Message.obtain(null, DiscordPresenceProtocol.MSG_STATUS).apply { this.data = data })
        } catch (e: RemoteException) {
            // Main process is gone; it will unbind, and onUnbind tears this service down.
        } catch (t: Throwable) {
            // Same: never retry.
        }
    }

    companion object {
        private const val PUMP_MS = 80L
    }
}
