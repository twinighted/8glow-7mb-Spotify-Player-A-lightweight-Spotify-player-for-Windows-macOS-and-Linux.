package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * Main-process Discord Rich Presence over Discord's gateway WebSocket.
 *
 * Sign-in with Discord is optional for the app but the gateway needs the saved
 * OAuth token. Without a token the switch turns off and Settings says plainly
 * that Discord sign-in is needed. With a token the gateway client connects in
 * the background, identifies with the token, and sends PRESENCE_UPDATE frames.
 * Presence stays on the Discord profile while Rustify is in the background or
 * the screen is off because the gateway holds it for the session.
 *
 * No native Discord SDK class, no `:discord` service or host Activity and no
 * local RPC is touched on this path. The old SDK files remain in the build for
 * phone comparison, but this object never starts them.
 */
object DiscordGatewayPresence {
    data class Snapshot(
        val transportReady: Boolean,
        val status: String,
        val runtimeOn: Boolean,
        val initFailed: Boolean
    )

    const val STATUS_OFF = "Discord sharing is off. Turn on Share playing song to connect to the Discord gateway."
    const val STATUS_SHARING_OFF = "Sharing is off. Turn on Share playing song to show your music on Discord."
    const val STATUS_NEEDS_SIGN_IN = "Sign in with Discord first. Sharing now uses Discord's gateway and needs your saved Discord sign-in token."
    const val STATUS_STARTING = "Sharing is on. Start a song to show it on Discord."
    const val STATUS_CONNECTING = "Connecting to the Discord gateway…"
    const val STATUS_CONNECTED = "Connected to the Discord gateway."
    const val STATUS_STOPPED = "Discord gateway stopped on this device."
    const val STATUS_FAILED = "Discord gateway connection failed."

    private val main = Handler(Looper.getMainLooper())
    private val diagLock = Any()

    @Volatile private var runtimeOn = false
    @Volatile private var ready = false
    @Volatile private var initFailed = false
    @Volatile private var status = STATUS_OFF
    @Volatile private var appContext: Context? = null
    @Volatile private var lastCardIdle = false

    @Volatile private var statusListener: ((String) -> Unit)? = null
    @Volatile private var diagnosticsListener: ((DiscordGatewayDiagnostics.Diagnostics) -> Unit)? = null

    private val client = DiscordGatewayClient(object : DiscordGatewayClient.Listener {
        override fun onSocketState(session: Long, state: String) {
            if (!isCurrentSession(session)) return
            handleSocketState(state)
        }

        override fun onStep(session: Long, step: String) {
            if (!isCurrentSession(session)) return
            recordStep(step)
        }

        override fun onSessionReady(session: Long) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                ready = true
                initFailed = false
                AppState.discordInitFailed = false
                AppState.discordStopped = false
                setStatus(STATUS_CONNECTED)
                updateDiagnostics {
                    it.copy(
                        sessionState = "READY (session active)",
                        lastError = "None."
                    )
                }
            }
        }

        override fun onPresenceResult(session: Long, result: String, activity: String) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                updateDiagnostics {
                    it.copy(
                        lastPresenceResult = result,
                        lastActivity = activity
                    )
                }
                if (result.startsWith("Presence update written")) {
                    val what = if (lastCardIdle) "idle card" else "playing song"
                    setStatus("Sharing your $what on Discord.")
                }
            }
        }

        override fun onPresenceCleared(session: Long, result: String) {
            main.post {
                if (!isCurrentSession(session)) return@post
                updateDiagnostics {
                    it.copy(
                        lastPresenceResult = result,
                        lastActivity = "Cleared (activities empty).",
                        socketState = "Off",
                        sessionState = "Not connected"
                    )
                }
            }
        }

        override fun onError(session: Long, message: String) {
            main.post {
                if (!isCurrentSession(session)) return@post
                updateDiagnostics { it.copy(lastError = message) }
            }
        }

        override fun onFatalAuth(session: Long, message: String) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                handleFatalAuth(message)
            }
        }

        override fun onReconnectScheduled(session: Long, delayMs: Long) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                ready = false
                val seconds = (delayMs / 1000L).coerceAtLeast(1L)
                setStatus("Reconnecting to the Discord gateway in ${seconds}s…")
                updateDiagnostics {
                    it.copy(sessionState = "Disconnected; waiting to reconnect")
                }
            }
        }
    })

    private fun isCurrentSession(session: Long): Boolean = client.isSessionCurrent(session)

    /** Settings and MainActivity register these while visible; updates arrive on the main thread. */
    fun setStatusListener(listener: ((String) -> Unit)?) {
        statusListener = listener
    }

    fun setDiagnosticsListener(listener: ((DiscordGatewayDiagnostics.Diagnostics) -> Unit)?) {
        diagnosticsListener = listener
    }

    /**
     * Turns sharing on from the Settings switch. Returns at once: no socket,
     * DNS lookup or handshake runs on the UI thread. Without a valid Discord
     * token it stays off and returns a plain explanation.
     */
    fun activate(context: Context): Snapshot {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        if (runtimeOn && !initFailed) return snapshot()

        client.shutdown(false)
        runtimeOn = false
        ready = false
        initFailed = false
        lastCardIdle = false

        val previousStep = DiscordGatewayDiagnostics.readStepText(ctx.filesDir)
            .ifEmpty { DiscordGatewayDiagnostics.snapshot().lastStep }
            .ifEmpty { "No step recorded yet." }
        val appId = AppState.settings.discordAppId
        val token = runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("")

        if (token.isBlank()) {
            val message = STATUS_NEEDS_SIGN_IN
            setStatus(message)
            updateDiagnostics {
                DiscordGatewayDiagnostics.Diagnostics(
                    tokenState = "Not signed in or token expired.",
                    socketState = "Off",
                    sessionState = "Not connected",
                    lastPresenceResult = "No presence sent yet.",
                    lastActivity = "No activity sent yet.",
                    lastError = message,
                    lastStep = previousStep
                )
            }
            return snapshot()
        }

        client.configure(token, appId)
        client.setEnabled(true)
        runtimeOn = true
        ready = false
        initFailed = false
        setStatus(STATUS_STARTING)
        updateDiagnostics {
            DiscordGatewayDiagnostics.Diagnostics(
                tokenState = "Saved Discord token available on this phone.",
                socketState = "Idle (no song playing)",
                sessionState = "Not connected",
                lastPresenceResult = "No presence sent yet.",
                lastActivity = "No activity sent yet.",
                lastError = "None.",
                lastStep = previousStep
            )
        }
        return snapshot()
    }

    /**
     * Called by PlayerController on real song or play/pause changes, and by
     * MainActivity on resume or a Settings change. Never blocks: card building
     * is small and pure, and all socket work runs on gateway threads.
     */
    @Suppress("UNUSED_PARAMETER")
    fun onPlaybackChanged(state: PlaybackState, spotifySignedIn: Boolean) {
        if (!runtimeOn) return
        val settings = AppState.settings
        val appId = settings.discordAppId
        val options = DiscordCard.Options(
            lineTemplate = settings.discordLineTemplate,
            order = settings.discordOrder,
            joinWords = settings.discordJoinWords,
            showAlbum = settings.discordShowAlbum,
            showProgress = settings.discordShowProgress,
            showCoverArt = settings.discordCoverArt,
            idleText = settings.discordIdleText
        )
        val payload = DiscordCard.build(
            options,
            state.track,
            state.isPlaying,
            state.progressMs,
            appId = appId
        )
        val token = runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("")

        if (token.isNotBlank()) {
            client.configure(token, appId)
            client.setEnabled(true)
            updateDiagnostics {
                it.copy(tokenState = "Saved Discord token available on this phone.")
            }
        } else if (!ready) {
            client.shutdown(false)
            setStatus(STATUS_NEEDS_SIGN_IN)
            updateDiagnostics {
                it.copy(
                    tokenState = "No valid Discord token. Sign in with Discord.",
                    socketState = "Off",
                    sessionState = "Not connected",
                    lastError = STATUS_NEEDS_SIGN_IN
                )
            }
            return
        } else {
            // The socket already authenticated; keep it until the token refresh completes.
            updateDiagnostics {
                it.copy(tokenState = "Discord token expired; existing gateway session stays active.")
            }
        }

        if (payload == null) {
            lastCardIdle = false
            client.setCard(null)
            if (state.track == null) {
                setStatus("Sharing is on. Nothing is shown while music is stopped.")
            } else {
                setStatus("Sharing is on. Nothing is shown while paused (Idle text is empty).")
            }
            return
        }

        lastCardIdle = payload.idle
        // Built-in app id shows "Spotify"; a custom app id resolves its own registered app name.
        val name = DiscordCard.appNameFor(appId)
        val card = DiscordGatewayClient.Card(
            name = name,
            details = payload.details,
            state = payload.state,
            startMs = if (payload.startSec > 0L) payload.startSec * 1000L else 0L,
            endMs = if (payload.endSec > 0L) payload.endSec * 1000L else 0L,
            largeImage = payload.largeImage,
            appId = appId
        )
        client.setCard(card)
        if (!ready) {
            setStatus("Connecting to the Discord gateway to share ${payload.label}…")
        } else {
            setStatus("Updating Discord status…")
        }
    }

    /** MainActivity calls this on resume and when Discord sign-in changes. */
    fun setSignInState(signedIn: Boolean) {
        val snap = runCatching { DiscordConnection.snapshot() }.getOrNull()
        if (!signedIn) {
            if (runtimeOn && snap?.hasToken == false) {
                client.shutdown(true)
                runtimeOn = false
                ready = false
                initFailed = false
                setStatus(STATUS_NEEDS_SIGN_IN)
                updateDiagnostics {
                    it.copy(
                        tokenState = "Not signed in. Sign in with Discord first.",
                        socketState = "Off",
                        sessionState = "Not connected",
                        lastError = STATUS_NEEDS_SIGN_IN
                    )
                }
            } else if (runtimeOn) {
                updateDiagnostics {
                    it.copy(tokenState = "Discord token expired. Waiting for refresh or sign in again.")
                }
            }
            return
        }
        val token = runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("")
        if (token.isBlank()) return
        val appId = AppState.settings.discordAppId
        client.configure(token, appId)
        if (runtimeOn) client.setEnabled(true)
        updateDiagnostics {
            it.copy(tokenState = "Saved Discord token available on this phone.")
        }
    }

    /** Switch off, sign out or session reset: clears the card and closes the socket. */
    fun clear() {
        client.shutdown(true)
        runtimeOn = false
        ready = false
        initFailed = false
        lastCardIdle = false
        setStatus(STATUS_SHARING_OFF)
        val tokenState = if (runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("").isNotBlank()) {
            "Saved Discord token available on this phone."
        } else {
            "Not signed in."
        }
        updateDiagnostics {
            it.copy(
                tokenState = tokenState,
                socketState = "Off",
                sessionState = "Not connected",
                lastError = "None."
            )
        }
    }

    /** Activity destroy: detach only UI listeners; an active gateway session keeps running. */
    fun detachUi() {
        statusListener = null
        diagnosticsListener = null
    }

    fun snapshot(): Snapshot = Snapshot(
        transportReady = ready,
        status = status,
        runtimeOn = runtimeOn,
        initFailed = initFailed
    )

    private fun handleSocketState(state: String) {
        if (state.startsWith("Off") || state.startsWith("Stopped") || state.startsWith("Reconnecting") || state.startsWith("Clearing")) {
            ready = false
        }
        updateDiagnostics {
            val session = when {
                state.startsWith("Off") -> "Not connected"
                state.startsWith("Clearing") -> "Closing after clear"
                state.startsWith("Stopped") -> "Not connected"
                state.startsWith("Reconnecting") -> "Disconnected; waiting to reconnect"
                else -> it.sessionState
            }
            it.copy(socketState = state, sessionState = session)
        }
        if (runtimeOn && state == "Connecting…") {
            setStatus(STATUS_CONNECTING)
        }
    }

    private fun handleFatalAuth(message: String) {
        client.shutdown(false)
        runtimeOn = false
        ready = false
        initFailed = true
        setStatus(message)
        updateDiagnostics {
            it.copy(
                tokenState = "Discord rejected the saved token. Sign out and sign in again.",
                socketState = "Stopped (authentication failed)",
                sessionState = "Not connected",
                lastError = message
            )
        }
        AppState.discordRuntimeOn = false
        AppState.discordInitFailed = true
        AppState.discordStopped = false
        AppState.update(JSONObject().put("discord_presence", false)) { ok ->
            if (ok && runtimeOn && AppState.discordRuntimeOn) {
                AppState.update(JSONObject().put("discord_presence", true))
            }
        }
        AppState.notifyChanged()
    }

    private fun recordStep(step: String) {
        val clean = step.trim().take(120)
        if (clean.isEmpty()) return
        val current = DiscordGatewayDiagnostics.snapshot().lastStep
        if (current == clean) return
        val ctx = appContext
        if (ctx != null) {
            runCatching { DiscordGatewayDiagnostics.writeStepFile(ctx.filesDir, clean) }
        }
        updateDiagnostics { it.copy(lastStep = clean) }
    }

    private fun setStatus(text: String) {
        if (status == text) return
        status = text
        val listener = statusListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener(text)
        } else {
            // Read the latest status on the main thread so stale queued callbacks cannot win.
            main.post { statusListener?.invoke(status) }
        }
    }

    private fun updateDiagnostics(transform: (DiscordGatewayDiagnostics.Diagnostics) -> DiscordGatewayDiagnostics.Diagnostics) {
        val next: DiscordGatewayDiagnostics.Diagnostics
        synchronized(diagLock) {
            val cur = DiscordGatewayDiagnostics.snapshot()
            next = transform(cur)
            if (next == cur) return
            DiscordGatewayDiagnostics.store(next)
        }
        val listener = diagnosticsListener ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener(next)
        } else {
            // Always show the latest snapshot on the main thread, not a stale captured value.
            main.post { diagnosticsListener?.invoke(DiscordGatewayDiagnostics.snapshot()) }
        }
    }
}
