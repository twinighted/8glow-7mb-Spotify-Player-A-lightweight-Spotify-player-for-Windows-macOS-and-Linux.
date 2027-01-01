package io.github.twinighted.rustifymobile.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import org.json.JSONObject

/**
 * Main-process client for Discord Rich Presence.
 *
 * This object contains NO Discord SDK classes, no native library load and no
 * card building. It binds the isolated Rich Presence service in the `:discord`
 * process only when the user turns on Share playing song in Settings, sends
 * the small Messenger protocol (activate, raw track state, sign-in state,
 * deactivate) and shows the status and plain-English diagnostics the service
 * reports.
 *
 * If the :discord process dies (native abort in JNI_OnLoad, OOM, anything),
 * Android delivers binder death here. The main app stays alive and retries
 * exactly once with a different host strategy, so a single native death gets
 * one second chance. If the retry also dies, Rich Presence stays off, the
 * saved switch is turned off and Settings shows "Discord status stopped on
 * this device." with the last recorded Discord step. There is no loop; only a
 * later tap on the switch starts a fresh attempt. Each bind gets an attempt
 * id so stale replies and old death callbacks cannot affect a new attempt.
 */
object DiscordRichPresence {
    data class Snapshot(
        val transportReady: Boolean,
        val status: String,
        val runtimeOn: Boolean,
        val initFailed: Boolean
    )

    private data class OutgoingState(
        val hasTrack: Boolean,
        val playing: Boolean,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val positionMs: Long
    )

    private val main = Handler(Looper.getMainLooper())
    private val incoming = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            handleServiceMessage(msg)
        }
    })

    private var appContext: Context? = null
    private var activeConnection: ServiceConnection? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null
    private var serviceBinder: IBinder? = null
    private var service: Messenger? = null
    private var binding = false
    private var bound = false
    private var nextAttempt = 0
    private var currentAttempt = 0
    private var runtimeOn = false
    private var transportReady = false
    private var initFailed = false
    private var foreground = false
    private var status = DiscordPresenceProtocol.STATUS_OFF
    private var statusListener: ((String) -> Unit)? = null
    private var diagnosticsListener: ((DiscordPresenceProtocol.Diagnostics) -> Unit)? = null
    private var currentState: OutgoingState? = null
    private var lastSignIn = false
    private var lastToken = ""
    private var strategy = 0
    private var autoRetryUsed = false

    private fun newConnection(attempt: Int): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (attempt != currentAttempt || !runtimeOn) {
                appContext?.let { ctx -> runCatching { ctx.unbindService(this) } }
                return
            }
            binding = false
            if (binder == null) {
                postServiceDied(attempt, null)
                return
            }
            val messenger = Messenger(binder)
            serviceBinder = binder
            service = messenger
            bound = true
            val recipient = IBinder.DeathRecipient { postServiceDied(attempt, binder) }
            activeDeathRecipient = recipient
            try {
                binder.linkToDeath(recipient, 0)
            } catch (e: RemoteException) {
                activeDeathRecipient = null
                postServiceDied(attempt, binder)
                return
            }
            sendActivate(messenger, attempt)
            if (attempt != currentAttempt || !runtimeOn) return
            sendSignIn(messenger, attempt)
            pushStateTo(messenger, attempt)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            postServiceDied(attempt, null)
        }

        override fun onBindingDied(name: ComponentName?) {
            postServiceDied(attempt, null)
        }

        override fun onNullBinding(name: ComponentName?) {
            main.post { if (attempt == currentAttempt) onActivationFailed(attempt, DiscordPresenceProtocol.STATUS_FAILED) }
        }
    }

    /** Settings registers this while the page is visible so the status text updates live. */
    fun setStatusListener(listener: ((String) -> Unit)?) {
        statusListener = listener
    }

    /** Settings registers this while the page is visible so the diagnostics block updates live. */
    fun setDiagnosticsListener(listener: ((DiscordPresenceProtocol.Diagnostics) -> Unit)?) {
        diagnosticsListener = listener
    }

    /**
     * Binds the isolated :discord service and asks it to activate the SDK.
     * Called ONLY from the Settings switch. Returns immediately; the switch is
     * optimistic while the service loads, and turns back off with an honest
     * message if the service reports failure or dies.
     */
    fun activate(context: Context): Snapshot {
        if (runtimeOn && (bound || binding)) return snapshot()
        if (initFailed) return snapshot()
        autoRetryUsed = false
        return startRuntime(context, 0)
    }

    /** strategy 0: real host Activity that finishes at once. strategy 1: one-time retry keeps it alive. */
    private fun startRuntime(context: Context, nextStrategy: Int): Snapshot {
        if (runtimeOn && (bound || binding)) return snapshot()
        if (initFailed) return snapshot()
        cleanupConnection()
        val attempt = ++nextAttempt
        currentAttempt = attempt
        val ctx = context.applicationContext ?: context
        appContext = ctx
        strategy = nextStrategy
        val previousStep = DiscordPresenceProtocol.readLastStep(ctx).ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().lastStep }
        val connection = newConnection(attempt)
        activeConnection = connection
        binding = true
        runtimeOn = true
        transportReady = false
        initFailed = false
        foreground = true
        lastSignIn = runCatching { DiscordConnection.snapshot().signedIn }.getOrDefault(lastSignIn)
        lastToken = if (lastSignIn) runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("") else ""
        setStatus(DiscordPresenceProtocol.STATUS_STARTING)
        applyDiagnostics(
            DiscordPresenceProtocol.Diagnostics(
                installed = "Unknown (checking…)",
                clientState = if (nextStrategy == 1) "Retrying once after :discord stop…" else "Starting…",
                lastResult = "No update sent yet.",
                lastError = "None.",
                lastStep = previousStep.ifEmpty { "No step recorded yet." }
            )
        )
        val intent = Intent().setClassName(ctx.packageName, DiscordPresenceProtocol.SERVICE_CLASS)
        val ok = runCatching { ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!ok && attempt == currentAttempt) {
            currentAttempt = 0
            cleanupConnection()
            runtimeOn = false
            transportReady = false
            initFailed = true
            setStatus(DiscordPresenceProtocol.STATUS_FAILED)
            applyDiagnostics(
                DiscordPresenceProtocol.Diagnostics(
                    installed = "Unknown",
                    clientState = "Not available",
                    lastResult = "No update sent yet.",
                    lastError = DiscordPresenceProtocol.STATUS_FAILED,
                    lastStep = previousStep.ifEmpty { "No step recorded yet." }
                )
            )
            AppState.discordRuntimeOn = false
            AppState.discordInitFailed = true
            AppState.discordStopped = false
        }
        return snapshot()
    }

    /** MainActivity calls this on resume/pause/stop so no work runs hidden or with the screen off. */
    fun setForeground(on: Boolean) {
        if (foreground == on) return
        foreground = on
        if (!runtimeOn) return
        pushCurrentState()
    }

    /** Called by PlayerController on real song or play/pause changes, and by MainActivity on resume/settings change. */
    fun onPlaybackChanged(state: PlaybackState, spotifySignedIn: Boolean) {
        if (!runtimeOn) return
        val track = state.track
        currentState = OutgoingState(
            hasTrack = track != null,
            playing = state.isPlaying,
            title = track?.title.orEmpty(),
            artist = track?.artist.orEmpty(),
            album = track?.album.orEmpty(),
            durationMs = track?.durationMs ?: 0L,
            positionMs = state.progressMs
        )
        pushCurrentState()
    }

    /** Sends the Discord OAuth sign-in state and phone-local token only when either changes. */
    fun setSignInState(signedIn: Boolean) {
        val token = if (signedIn) runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("") else ""
        if (signedIn == lastSignIn && token == lastToken) return
        lastSignIn = signedIn
        lastToken = token
        val messenger = service ?: return
        if (runtimeOn) sendSignInMessage(messenger, signedIn, token, currentAttempt)
    }

    /** Clears any presence, asks the service to stop, unbinds it and resets runtime state. */
    fun clear() {
        autoRetryUsed = false
        strategy = 0
        sendDeactivate()
        currentAttempt = 0
        cleanupConnection()
        runtimeOn = false
        transportReady = false
        foreground = false
        initFailed = false
        currentState = null
        setStatus(DiscordPresenceProtocol.STATUS_SHARING_OFF)
        applyDiagnostics(DiscordPresenceProtocol.Diagnostics())
    }

    /** MainActivity onDestroy: stops everything and unbinds the isolated service. */
    fun shutdown() {
        autoRetryUsed = false
        strategy = 0
        statusListener = null
        diagnosticsListener = null
        sendDeactivate()
        currentAttempt = 0
        cleanupConnection()
        runtimeOn = false
        transportReady = false
        foreground = false
        initFailed = false
        currentState = null
        DiscordPresenceProtocol.storeDiagnostics(DiscordPresenceProtocol.Diagnostics())
    }

    fun snapshot(): Snapshot = Snapshot(
        transportReady = transportReady,
        status = status,
        runtimeOn = runtimeOn,
        initFailed = initFailed
    )

    private fun setStatus(text: String) {
        if (status == text) return
        status = text
        val l = statusListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) l(text) else main.post { l(text) }
    }

    private fun applyDiagnostics(next: DiscordPresenceProtocol.Diagnostics) {
        if (DiscordPresenceProtocol.diagnosticsSnapshot() == next) return
        DiscordPresenceProtocol.storeDiagnostics(next)
        val l = diagnosticsListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) l(next) else main.post { l(next) }
    }

    private fun diagnosticsFromBundle(data: Bundle): DiscordPresenceProtocol.Diagnostics? {
        if (!data.containsKey(DiscordPresenceProtocol.KEY_DIAG_INSTALLED)) return null
        return DiscordPresenceProtocol.Diagnostics(
            installed = data.getString(DiscordPresenceProtocol.KEY_DIAG_INSTALLED).orEmpty().ifEmpty { "Unknown" },
            clientState = data.getString(DiscordPresenceProtocol.KEY_DIAG_CLIENT_STATE).orEmpty().ifEmpty { "Unknown" },
            lastResult = data.getString(DiscordPresenceProtocol.KEY_DIAG_LAST_RESULT).orEmpty().ifEmpty { "No update sent yet." },
            lastError = data.getString(DiscordPresenceProtocol.KEY_DIAG_LAST_ERROR).orEmpty().ifEmpty { "None." },
            path = data.getString(DiscordPresenceProtocol.KEY_DIAG_PATH).orEmpty().ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().path },
            sendStatus = data.getString(DiscordPresenceProtocol.KEY_DIAG_SEND_STATUS).orEmpty().ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().sendStatus },
            activity = data.getString(DiscordPresenceProtocol.KEY_DIAG_ACTIVITY).orEmpty().ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().activity },
            signedInAttempt = data.getString(DiscordPresenceProtocol.KEY_DIAG_SIGNED_IN).orEmpty().ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().signedInAttempt },
            lastStep = data.getString(DiscordPresenceProtocol.KEY_DIAG_STEP).orEmpty().ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().lastStep }
        )
    }

    private fun sendActivate(messenger: Messenger, attempt: Int) {
        val settings = AppState.settings
        val data = Bundle().apply {
            putInt(DiscordPresenceProtocol.KEY_ATTEMPT_ID, attempt)
            putLong(DiscordPresenceProtocol.KEY_APP_ID, settings.discordAppId.toLongOrNull() ?: 0L)
            putString(DiscordPresenceProtocol.KEY_PUBLIC_KEY, settings.discordPublicKey)
            putInt(DiscordPresenceProtocol.KEY_STRATEGY, strategy)
        }
        val msg = Message.obtain(null, DiscordPresenceProtocol.MSG_ACTIVATE).apply {
            this.data = data
            replyTo = incoming
        }
        sendMessage(messenger, msg, attempt)
    }

    private fun sendSignIn(messenger: Messenger, attempt: Int) {
        sendSignInMessage(messenger, lastSignIn, lastToken, attempt)
    }

    private fun sendSignInMessage(messenger: Messenger, signedIn: Boolean, token: String, attempt: Int): Boolean =
        sendMessage(
            messenger,
            Message.obtain(null, DiscordPresenceProtocol.MSG_SET_SIGN_IN).apply {
                data = Bundle().apply {
                    putBoolean(DiscordPresenceProtocol.KEY_SIGNED_IN, signedIn)
                    putString(DiscordPresenceProtocol.KEY_ACCESS_TOKEN, token)
                }
            },
            attempt
        )

    private fun sendDeactivate() {
        val messenger = service ?: return
        runCatching { messenger.send(Message.obtain(null, DiscordPresenceProtocol.MSG_DEACTIVATE)) }
    }

    private fun pushCurrentState() {
        val messenger = service ?: return
        if (!runtimeOn || !bound) return
        pushStateTo(messenger, currentAttempt)
    }

    private fun pushStateTo(messenger: Messenger, attempt: Int) {
        // Do not send a synthetic empty state before MainActivity reports the real
        // playback snapshot; otherwise the service briefly says nothing is playing.
        val st = currentState ?: return
        val data = Bundle().apply {
            putBoolean(DiscordPresenceProtocol.KEY_VISIBLE, foreground)
            putBoolean(DiscordPresenceProtocol.KEY_HAS_TRACK, st.hasTrack)
            putBoolean(DiscordPresenceProtocol.KEY_PLAYING, st.playing)
            putString(DiscordPresenceProtocol.KEY_TITLE, st.title.take(300))
            putString(DiscordPresenceProtocol.KEY_ARTIST, st.artist.take(300))
            putString(DiscordPresenceProtocol.KEY_ALBUM, st.album.take(300))
            putLong(DiscordPresenceProtocol.KEY_DURATION_MS, st.durationMs.coerceAtLeast(0L))
            putLong(DiscordPresenceProtocol.KEY_POSITION_MS, st.positionMs.coerceAtLeast(0L))
        }
        sendMessage(
            messenger,
            Message.obtain(null, DiscordPresenceProtocol.MSG_SET_STATE).apply { this.data = data },
            attempt
        )
    }

    private fun sendMessage(messenger: Messenger, msg: Message, attempt: Int): Boolean {
        return try {
            messenger.send(msg)
            true
        } catch (e: RemoteException) {
            postServiceDied(attempt, serviceBinder)
            false
        } catch (t: Throwable) {
            postServiceDied(attempt, serviceBinder)
            false
        }
    }

    private fun handleServiceMessage(msg: Message) {
        val attempt = msg.data.getInt(DiscordPresenceProtocol.KEY_ATTEMPT_ID, 0)
        if (attempt == 0 || attempt != currentAttempt) return
        when (msg.what) {
            DiscordPresenceProtocol.MSG_ACTIVATE_RESULT -> {
                diagnosticsFromBundle(msg.data)?.let { applyDiagnostics(it) }
                val ok = msg.data.getBoolean(DiscordPresenceProtocol.KEY_OK, false)
                val text = msg.data.getString(DiscordPresenceProtocol.KEY_STATUS).orEmpty()
                if (ok) {
                    if (!runtimeOn) return
                    var changed = false
                    if (!transportReady) {
                        transportReady = true
                        changed = true
                    }
                    initFailed = false
                    if (text.isNotEmpty()) setStatus(text)
                    AppState.discordInitFailed = false
                    AppState.discordStopped = false
                    if (!AppState.discordRuntimeOn) {
                        AppState.discordRuntimeOn = true
                        changed = true
                    }
                    if (changed) AppState.notifyChanged()
                } else {
                    onActivationFailed(attempt, text.ifEmpty { DiscordPresenceProtocol.STATUS_FAILED })
                }
            }
            DiscordPresenceProtocol.MSG_STATUS -> {
                if (!runtimeOn) return
                diagnosticsFromBundle(msg.data)?.let { applyDiagnostics(it) }
                val text = msg.data.getString(DiscordPresenceProtocol.KEY_STATUS).orEmpty()
                val newReady = msg.data.getBoolean(DiscordPresenceProtocol.KEY_TRANSPORT_READY, transportReady)
                val readyChanged = newReady && !transportReady
                if (newReady) transportReady = true
                lastSignIn = msg.data.getBoolean(DiscordPresenceProtocol.KEY_SIGNED_IN, lastSignIn)
                if (msg.data.containsKey(DiscordPresenceProtocol.KEY_ACCESS_TOKEN)) {
                    lastToken = msg.data.getString(DiscordPresenceProtocol.KEY_ACCESS_TOKEN).orEmpty()
                }
                if (text.isNotEmpty()) setStatus(text)
                if (readyChanged) AppState.notifyChanged()
            }
        }
    }

    private fun postServiceDied(attempt: Int, binder: IBinder?) {
        main.post { handleServiceDied(attempt, binder) }
    }

    private fun handleServiceDied(attempt: Int, binder: IBinder?) {
        if (attempt == 0 || attempt != currentAttempt) return
        if (binder != null && serviceBinder != null && binder !== serviceBinder) return
        val ctx = appContext
        val wasRuntimeOn = runtimeOn
        val lastStep = ctx?.let { DiscordPresenceProtocol.readLastStep(it) }.orEmpty()
            .ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().lastStep }
        val canRetry = wasRuntimeOn && !autoRetryUsed
        currentAttempt = 0
        runtimeOn = false
        transportReady = false
        foreground = false
        initFailed = false
        cleanupConnection()
        if (canRetry && ctx != null) {
            autoRetryUsed = true
            setStatus("Discord status stopped once. Retrying once…")
            applyDiagnostics(
                DiscordPresenceProtocol.diagnosticsSnapshot().copy(
                    clientState = "Stopped once — retrying once in a fresh :discord process",
                    lastError = "Discord status stopped once. Retrying once…",
                    lastStep = lastStep
                )
            )
            AppState.discordRuntimeOn = true
            AppState.discordInitFailed = false
            AppState.discordStopped = false
            AppState.notifyChanged()
            // One automatic retry only, with a different host strategy (keep host Activity alive).
            startRuntime(ctx, 1)
            return
        }
        setStatus(DiscordPresenceProtocol.STATUS_STOPPED)
        applyDiagnostics(
            DiscordPresenceProtocol.diagnosticsSnapshot().copy(
                clientState = "Stopped — the :discord process died",
                lastError = DiscordPresenceProtocol.STATUS_STOPPED,
                lastStep = lastStep
            )
        )
        AppState.discordRuntimeOn = false
        AppState.discordInitFailed = false
        AppState.discordStopped = true
        AppState.update(JSONObject().put("discord_presence", false)) { ok ->
            // If the user already tapped retry before this save finished, restore the
            // saved toggle to on; the fresh attempt owns Rich Presence now.
            if (ok && runtimeOn) AppState.update(JSONObject().put("discord_presence", true))
        }
        AppState.notifyChanged()
    }

    private fun onActivationFailed(attempt: Int, text: String) {
        if (attempt != currentAttempt) return
        currentAttempt = 0
        runtimeOn = false
        transportReady = false
        foreground = false
        initFailed = true
        cleanupConnection()
        setStatus(text)
        val failedStep = appContext?.let { DiscordPresenceProtocol.readLastStep(it) }.orEmpty()
            .ifEmpty { DiscordPresenceProtocol.diagnosticsSnapshot().lastStep }
        applyDiagnostics(
            DiscordPresenceProtocol.diagnosticsSnapshot().copy(
                clientState = "Not available",
                lastError = text,
                lastStep = failedStep
            )
        )
        AppState.discordRuntimeOn = false
        AppState.discordInitFailed = true
        AppState.discordStopped = false
        AppState.update(JSONObject().put("discord_presence", false))
        AppState.notifyChanged()
    }

    private fun cleanupConnection() {
        val connection = activeConnection
        val recipient = activeDeathRecipient
        val binder = serviceBinder
        activeConnection = null
        activeDeathRecipient = null
        serviceBinder = null
        service = null
        binding = false
        bound = false
        if (binder != null && recipient != null) runCatching { binder.unlinkToDeath(recipient, 0) }
        val ctx = appContext
        appContext = null
        if (ctx != null && connection != null) runCatching { ctx.unbindService(connection) }
    }
}
