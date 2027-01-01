package io.github.twinighted.rustifymobile.core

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
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Isolated Rich Presence host. This service runs only in the `:discord` process
 * declared in AndroidManifest.xml. Everything that touches the Discord Social
 * SDK native library, builds the card or updates status lives here and nowhere
 * else in the app:
 * - the SDK native library load, done once by the SDK class in DiscordHostActivity
 * - engine activity context (set in DiscordHostActivity)
 * - DiscordCard payload building from raw track state and saved card settings
 * - Core.discordAvailable / Start / SetToken / Update / Clear / Pump / Shutdown
 * - the 80 ms callback pump while a card is active in front
 * - teardown on deactivate, unbind and destroy
 *
 * The service is bound-only and never started at app startup. If the native
 * SDK aborts in JNI_OnLoad or anywhere else, only this process dies; the main
 * app detects the binder death and keeps running with Rich Presence off.
 *
 * The optional Discord OAuth token is handed over the phone-local Messenger
 * only for the signed-in SDK path. It is never logged or included in status
 * or diagnostics messages.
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
        val positionMs: Long
    )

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
    private var knownSignedIn: Boolean? = null
    private var authToken = ""
    private var lastToken = ""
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
    private var diagnostics = DiscordPresenceProtocol.Diagnostics()
    private var hostStarting = false
    private var strategy = 0
    private var currentStep = ""
    private val hostTimeout = Runnable {
        if (hostStarting && !activated) {
            failActivation("The Discord host activity did not start in time.")
        }
    }

    private val pumpTick = object : Runnable {
        override fun run() {
            pumpPosted = false
            if (!shouldPump()) return
            val res = runCatching { Core.discordPump() }.getOrDefault(JSONObject())
            val newDiag = buildDiagnostics(res)
            var changed = newDiag != diagnostics
            diagnostics = newDiag
            val eventGen = res.optInt("eventGen", 0)
            if (eventGen > 0 && eventGen == pendingGen && eventGen != ackedGen) {
                ackedGen = eventGen
                changed = true
                if (res.optBoolean("eventOk", false)) {
                    val local = res.optString("sendPath", res.optString("path", "")) == "local_rpc"
                    // Local RPC success is unconfirmed, so it does not count as shown.
                    presenceShown = !local
                    status = if (local) {
                        "Local RPC fallback reported success (unconfirmed): $pendingLabel"
                    } else {
                        "Sent to Discord (via signed-in client): $pendingLabel"
                    }
                } else {
                    val err = res.optString("eventError", "").trim().ifEmpty { "Discord did not accept the update." }
                    status = "Discord did not accept the card: $err"
                    // Allow a fresh attempt on the next real change or foreground return; no retry loop.
                    lastKey = ""
                }
            }
            if (changed) sendStatus()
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
        // No SDK load, no native library and no timer here. Only a small step marker.
        markStep("service created")
    }

    /** Saved only on step change; costs nothing while idle. */
    private fun markStep(step: String) {
        if (step == currentStep) return
        currentStep = step
        diagnostics = diagnostics.copy(lastStep = step)
        DiscordPresenceProtocol.writeStepFile(filesDir, step)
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

    private fun putDiagnostics(data: Bundle) {
        data.putString(DiscordPresenceProtocol.KEY_DIAG_INSTALLED, diagnostics.installed)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_CLIENT_STATE, diagnostics.clientState)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_LAST_RESULT, diagnostics.lastResult)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_LAST_ERROR, diagnostics.lastError)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_PATH, diagnostics.path)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_SEND_STATUS, diagnostics.sendStatus)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_ACTIVITY, diagnostics.activity)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_SIGNED_IN, diagnostics.signedInAttempt)
        data.putString(DiscordPresenceProtocol.KEY_DIAG_STEP, diagnostics.lastStep)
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
        if (hostStarting) return
        if (!publicKey.matches(Regex("[0-9a-f]{64}"))) {
            failActivation("Discord public key is not valid.")
            return
        }
        strategy = data.getInt(DiscordPresenceProtocol.KEY_STRATEGY, 0)
        hostStarting = true
        // The SDK needs a real Activity in this process. Start the transparent host first;
        // it loads the SDK class, loads the native library once and calls setEngineActivity
        // on its main thread. Only after it reports ready do we touch the native bridge.
        DiscordHostActivity.onReady = { handler.post { onHostReady() } }
        DiscordHostActivity.onFailed = { err -> handler.post { failActivation(err) } }
        val intent = Intent(this, DiscordHostActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(DiscordPresenceProtocol.KEY_HOST_KEEP, strategy == 1)
        val ok = runCatching { startActivity(intent) }.isSuccess
        if (!ok) {
            failActivation("Could not start the Discord host activity on this phone.")
        } else {
            // One-shot activation guard only, removed on ready/failure/teardown. No idle timer.
            handler.postDelayed(hostTimeout, HOST_READY_TIMEOUT_MS)
        }
    }

    private fun onHostReady() {
        if (!hostStarting || activated) return
        handler.removeCallbacks(hostTimeout)
        hostStarting = false
        try {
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
            diagnostics = DiscordPresenceProtocol.Diagnostics(
                installed = "Unknown (checking…)",
                clientState = "Not connected",
                lastResult = "No update sent yet.",
                lastError = "None.",
                path = "Not sent yet.",
                sendStatus = "No send yet.",
                activity = "No activity sent yet.",
                signedInAttempt = "Not tried.",
                lastStep = DiscordPresenceProtocol.readStepText(filesDir).ifEmpty { "SDK constructed" }
            )
            sendActivateResult(true)
            // Wait for the client's first state message; do not emit an empty-state status here.
            if (pendingState != null) evaluateState()
        } catch (t: Throwable) {
            failActivation(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun failActivation(error: String) {
        handler.removeCallbacks(hostTimeout)
        hostStarting = false
        val target = replyTo
        teardown()
        status = "Discord Social SDK could not start: $error"
        val failedStep = DiscordPresenceProtocol.readStepText(filesDir)
        diagnostics = DiscordPresenceProtocol.Diagnostics(
            clientState = "Not started",
            lastResult = "No update sent yet.",
            lastError = error,
            lastStep = failedStep.ifEmpty { "No step recorded yet." }
        )
        replyTo = target
        if (target != null) {
            sendActivateResult(false)
            sendStatus()
        }
        replyTo = null
        stopSelf()
    }

    private fun onSetSignIn(msg: Message) {
        val next = msg.data.getBoolean(DiscordPresenceProtocol.KEY_SIGNED_IN, false)
        val stateChanged = knownSignedIn != null && knownSignedIn != next
        knownSignedIn = next
        signedIn = next
        val token = if (next) msg.data.getString(DiscordPresenceProtocol.KEY_ACCESS_TOKEN).orEmpty().trim() else ""
        val tokenChanged = token != authToken
        authToken = token
        if (!activated || !clientStarted) return
        if (tokenChanged) {
            lastToken = token
            runCatching { Core.discordSetToken(token) }
        }
        // A real sign-in change or a fresh token re-runs the signed-in primary path.
        if ((stateChanged || (tokenChanged && token.isNotEmpty())) && pendingState != null) {
            if (tokenChanged && token.isNotEmpty()) presenceShown = false
            lastKey = ""
            evaluateState()
        }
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
                artUrl = "",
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
            payload.details, payload.state,
            payload.startSec.toString(), payload.endSec.toString(), payload.idle.toString()
        ).joinToString("|")
        if (key == lastKey && clientStarted && pendingGen > 0) {
            schedulePump()
            sendStatus()
            return
        }
        if (!clientStarted) {
            val token = if (signedIn) authToken else ""
            val markerPath = File(filesDir, DiscordPresenceProtocol.STEP_FILE).absolutePath
            val start = runCatching { Core.discordStart(appId, token, markerPath) }.getOrDefault(JSONObject())
            if (!start.optBoolean("ok", false)) {
                val err = start.optString("error", "could not start the Discord SDK client")
                status = "Discord Social SDK could not start: $err"
                diagnostics = diagnostics.copy(clientState = "Not started", lastError = err)
                sendStatus()
                return
            }
            clientStarted = true
            lastToken = token
            presenceShown = false
        }
        generation = (generation + 1).coerceAtMost(1_000_000)
        val gen = generation
        pendingGen = gen
        ackedGen = 0
        pendingLabel = payload.label
        val res = runCatching {
            Core.discordUpdate(
                DiscordCard.appNameFor(appId.toString()),
                payload.details,
                payload.state,
                payload.startSec,
                payload.endSec,
                gen
            )
        }.getOrDefault(JSONObject())
        if (!res.optBoolean("ok", false)) {
            val err = res.optString("error", "update failed")
            lastKey = ""
            status = "Discord update could not be sent: $err"
            diagnostics = diagnostics.copy(lastError = err)
            sendStatus()
            return
        }
        lastKey = key
        status = if (payload.idle) "Sending idle card to Discord…" else "Sending to Discord: ${payload.label}"
        sendStatus()
        schedulePump()
    }

    private fun buildDiagnostics(res: JSONObject): DiscordPresenceProtocol.Diagnostics {
        val installed = when (res.optInt("installed", -1)) {
            1 -> "Yes"
            0 -> "No"
            else -> "Unknown (checking…)"
        }
        val statusName = res.optString("statusName", "Disconnected")
        val statusError = res.optInt("statusError", 0)
        val statusErrorName = res.optString("statusErrorName", "None")
        val statusDetail = res.optInt("statusDetail", 0)
        val path = res.optString("path", "none")
        val authState = res.optInt("authState", 0)
        val sendPathRaw = res.optString("sendPath", "")
        val sendPathLabel = when (sendPathRaw) {
            "signed_in" -> "Signed-in SDK client"
            "local_rpc" -> "Local RPC fallback"
            else -> "Not sent yet"
        }
        val sendTime = res.optLong("sendTime", 0L)
        val sendTrail = res.optString("sendTrail", "").trim()
        val sendStatusLabel = if (sendTime <= 0L) {
            "No send yet."
        } else {
            val at = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(sendTime * 1000L))
            val sendError = res.optInt("sendStatusError", 0)
            val sendDetail = res.optInt("sendStatusDetail", 0)
            val sendErrorName = res.optString("sendStatusErrorName", "None")
            "At send: ${res.optString("sendStatusName", "Disconnected")} (error $sendErrorName ($sendError), detail $sendDetail) at $at" +
                if (sendTrail.isNotEmpty()) "; sends: $sendTrail" else ""
        }
        val activityFields = res.optString("activityFields", "").trim().ifEmpty { "No activity sent yet." }
        val signedInFailure = res.optString("signedInFailure", "").trim()
        val signedInAttempt = when {
            signedInFailure.isNotEmpty() -> signedInFailure
            sendPathRaw == "signed_in" && res.optBoolean("resultOk", false) -> "Ready and used for the last send."
            else -> "Not tried."
        }
        val errPart = if (statusError != 0) {
            " — error $statusErrorName ($statusError), detail $statusDetail"
        } else ""
        val trail = res.optString("statusTrail", "").trim()
        val trailPart = if (trail.isNotEmpty() && trail != statusName) " (states: $trail)" else ""
        val clientState = when {
            path == "local_rpc" -> "Local RPC mode — SDK WebSocket $statusName (no Connect needed)$errPart"
            path == "signed_in" && authState == 1 -> "Disconnected — checking saved sign-in token$trailPart"
            path == "signed_in" && authState == 2 && statusName == "Disconnected" -> "Connecting…$trailPart"
            path == "signed_in" -> statusName + errPart + trailPart
            statusName == "Disconnected" -> "Not connected" + errPart
            else -> statusName + errPart + trailPart
        }
        val time = res.optLong("resultTime", 0L)
        val lastResult = if (time <= 0L) {
            "No update sent yet."
        } else {
            val at = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(time * 1000L))
            if (res.optBoolean("resultOk", false)) {
                val unconfirmed = if (sendPathRaw == "local_rpc") " (unconfirmed)" else ""
                "Success (error code 0)$unconfirmed at $at via $sendPathLabel"
            } else {
                val typeName = res.optString("resultTypeName", "Error")
                val code = res.optInt("errorCode", 0)
                val http = res.optInt("httpStatus", 0)
                "Failed — $typeName, error code $code" + (if (http > 0) ", HTTP $http" else "") + " at $at via $sendPathLabel"
            }
        }
        val lastError = res.optString("lastError", "").trim().ifEmpty { "None." }.take(300)
        val lastStep = res.optString("lastStep", "").trim().take(80).ifEmpty { diagnostics.lastStep }
        return DiscordPresenceProtocol.Diagnostics(
            installed, clientState, lastResult, lastError,
            sendPathLabel, sendStatusLabel, activityFields.take(500), signedInAttempt.take(300),
            lastStep
        )
    }

    private fun shutdownClient(newStatus: String?) {
        stopPump()
        val hadClient = clientStarted
        if (clientStarted) {
            runCatching { Core.discordShutdown() }
            clientStarted = false
        }
        if (hadClient) {
            diagnostics = diagnostics.copy(clientState = "Disconnected — client stopped")
        }
        lastToken = ""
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
        handler.removeCallbacks(hostTimeout)
        hostStarting = false
        DiscordHostActivity.onReady = null
        DiscordHostActivity.onFailed = null
        DiscordHostActivity.finishIfAlive()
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
        knownSignedIn = null
        authToken = ""
        lastToken = ""
        replyTo = null
        diagnostics = DiscordPresenceProtocol.Diagnostics()
    }

    private fun sendActivateResult(ok: Boolean) {
        val target = replyTo ?: return
        val data = Bundle().apply {
            putInt(DiscordPresenceProtocol.KEY_ATTEMPT_ID, attemptId)
            putBoolean(DiscordPresenceProtocol.KEY_OK, ok)
            putString(DiscordPresenceProtocol.KEY_STATUS, status)
            putDiagnostics(this)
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
            putDiagnostics(this)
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
        private const val HOST_READY_TIMEOUT_MS = 5000L
    }
}
