package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Main-process Discord Rich Presence over Discord's gateway WebSocket.
 *
 * Sign-in with Discord is optional for the app but the gateway needs the saved
 * OAuth access token. Without a token the switch turns off and Settings says
 * plainly that Discord sign-in is needed. With a token the gateway client
 * connects in the background, identifies with the token, and sends
 * PRESENCE_UPDATE frames. Presence stays on the Discord profile while Rustify
 * is in the background or the screen is off because the gateway holds it for
 * the session.
 *
 * On gateway close codes 4004, 4009 or 4014 the facade refreshes the token once
 * and retries once. A second failure stops with a plain sign-in-again message.
 * No native Discord SDK, no `:discord` process or local RPC exists in this app.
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
    const val STATUS_NEEDS_SIGN_IN = "Sign in with Discord first. Sharing uses Discord's gateway and needs your saved Discord sign-in token."
    const val STATUS_STARTING = "Sharing is on. Start a song to show it on Discord."
    const val STATUS_CONNECTING = "Connecting to the Discord gateway…"
    const val STATUS_CONNECTED = "Connected to the Discord gateway."
    const val STATUS_FAILED = "Discord gateway connection failed."

    private val main = Handler(Looper.getMainLooper())
    private val diagLock = Any()
    private val tokenRefreshRunnable = Runnable {
        if (!runtimeOn || !ready) return@Runnable
        runCatching { DiscordConnection.refreshIfNeeded() }
        scheduleTokenRefresh()
    }

    @Volatile private var runtimeOn = false
    @Volatile private var ready = false
    @Volatile private var initFailed = false
    @Volatile private var status = STATUS_OFF
    @Volatile private var appContext: Context? = null
    @Volatile private var lastState: PlaybackState? = null
    @Volatile private var authRetryUsed = false

    @Volatile private var statusListener: ((String) -> Unit)? = null
    @Volatile private var diagnosticsListener: ((DiscordGatewayDiagnostics.Diagnostics) -> Unit)? = null

    private val client = DiscordGatewayClient(object : DiscordGatewayClient.Listener {
        override fun onSocketState(session: Long, state: String) {
            if (!isCurrentSession(session)) return
            SpyLogger.event("DISCORD", "socket session=$session state=${state.replace("…", "").take(160)}")
            handleSocketState(state)
        }

        override fun onStep(session: Long, step: String) {
            if (!isCurrentSession(session)) return
            SpyLogger.event("DISCORD", "step session=$session text=${step.take(240)}")
            recordStep(step)
        }

        override fun onSessionReady(session: Long) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                ready = true
                initFailed = false
                authRetryUsed = false
                SpyLogger.event("DISCORD", "session_ready session=$session")
                AppState.discordInitFailed = false
                scheduleTokenRefresh()
                setStatus(STATUS_CONNECTED)
                updateDiagnostics {
                    it.withToken().copy(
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
                    it.withToken().copy(
                        lastPresenceResult = result,
                        lastActivity = activity
                    )
                }
                SpyLogger.event("DISCORD", "card_update result=\"${result.take(200)}\" activity=${activity.take(400)}")
                if (result.startsWith("Presence update written")) {
                    setStatus("Sharing your playing song on Discord.")
                }
            }
        }

        override fun onPresenceCleared(session: Long, result: String) {
            main.post {
                if (!isCurrentSession(session)) return@post
                SpyLogger.event("DISCORD", "card_cleared result=\"${result.take(200)}\"")
                updateDiagnostics {
                    it.withToken().copy(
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
                SpyLogger.error("DISCORD", "gateway_error session=$session message=${message.take(300)}")
                updateDiagnostics { it.withToken().copy(lastError = message) }
            }
        }

        override fun onRestCheck(session: Long, result: String) {
            main.post {
                if (!isCurrentSession(session)) return@post
                SpyLogger.event("DISCORD", "rest_check session=$session result=\"${result.take(240)}\"")
                updateDiagnostics { it.withToken().copy(restCheck = result) }
            }
        }

        override fun onIdentifyInfo(session: Long, info: String) {
            main.post {
                if (!isCurrentSession(session)) return@post
                SpyLogger.event("DISCORD", "identify session=$session info=\"${info.take(240)}\"")
                updateDiagnostics { it.withToken().copy(identifyInfo = info) }
            }
        }

        override fun onAuthFailure(session: Long, closeCode: Int, message: String) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                SpyLogger.error("DISCORD", "auth_failure session=$session closeCode=$closeCode message=${message.take(300)}")
                handleAuthFailure(session, closeCode, message)
            }
        }

        override fun onReconnectScheduled(session: Long, delayMs: Long) {
            main.post {
                if (!runtimeOn || !isCurrentSession(session)) return@post
                ready = false
                SpyLogger.event("DISCORD", "reconnect_scheduled session=$session delayMs=$delayMs")
                val seconds = (delayMs / 1000L).coerceAtLeast(1L)
                setStatus("Reconnecting to the Discord gateway in ${seconds}s…")
                updateDiagnostics {
                    it.withToken().copy(sessionState = "Disconnected; waiting to reconnect")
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
        SpyLogger.event("DISCORD", "activate runtimeOn=$runtimeOn initFailed=$initFailed")
        if (runtimeOn && !initFailed) return snapshot()

        cancelTokenRefresh()
        client.shutdown(false)
        runtimeOn = false
        ready = false
        initFailed = false
        lastState = null
        authRetryUsed = false

        val previousStep = DiscordGatewayDiagnostics.readStepText(ctx.filesDir)
            .ifEmpty { DiscordGatewayDiagnostics.snapshot().lastStep }
            .ifEmpty { "No step recorded yet." }
        val appId = AppState.settings.discordAppId
        // Read the token first: a near-expiry check may start a refresh, and the snapshot must see it.
        val token = runCatching { DiscordConnection.currentAccessToken() }.onFailure { SpyLogger.error("DISCORD", "token_read_failed", it) }.getOrDefault("")
        val snap = runCatching { DiscordConnection.snapshot() }.onFailure { SpyLogger.error("DISCORD", "token_snapshot_failed", it) }.getOrNull()

        if (token.isBlank()) {
            val refreshing = snap?.refreshing == true
            val message = if (refreshing) "Refreshing Discord sign-in. Tap the switch again in a moment." else STATUS_NEEDS_SIGN_IN
            SpyLogger.warn("DISCORD", "activate_no_token refreshing=$refreshing")
            setStatus(message)
            updateDiagnostics {
                DiscordGatewayDiagnostics.Diagnostics(
                    tokenState = if (refreshing) "Refreshing the saved Discord token…" else "Not signed in or token expired.",
                    socketState = "Off",
                    sessionState = "Not connected",
                    lastPresenceResult = "No presence sent yet.",
                    lastActivity = "No activity sent yet.",
                    lastError = message,
                    lastStep = previousStep
                ).withToken()
            }
            return snapshot()
        }

        client.configure(token, appId)
        client.setEnabled(true)
        runtimeOn = true
        ready = false
        initFailed = false
        SpyLogger.event("DISCORD", "activate_ok tokenLen=${token.length} appIdCustom=${appId.isNotBlank()}")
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
            ).withToken()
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
        lastState = state
        val settings = AppState.settings
        val appId = settings.discordAppId
        val options = DiscordCard.Options(
            lineTemplate = settings.discordLineTemplate,
            order = settings.discordOrder,
            joinWords = settings.discordJoinWords,
            showAlbum = settings.discordShowAlbum,
            showProgress = settings.discordShowProgress,
            showCoverArt = settings.discordCoverArt
        )
        // The card shows only while a song is actually playing. A pause, stop or empty
        // player clears it, so an old card never stays behind when nothing plays.
        val payload = if (state.isPlaying && state.track != null) {
            DiscordCard.build(
                options,
                state.track,
                true,
                state.progressMs,
                appId = appId
            )
        } else null
        // Read the token first: a near-expiry check may start a refresh, and the snapshot must see it.
        val token = runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("")
        val snap = runCatching { DiscordConnection.snapshot() }.getOrNull()

        if (token.isNotBlank()) {
            client.updateToken(token)
            client.configure(token, appId)
            client.setEnabled(true)
            updateDiagnostics {
                it.withToken().copy(tokenState = "Saved Discord token available on this phone.")
            }
        } else if (snap?.hasToken == true && snap.refreshing) {
            updateDiagnostics {
                it.withToken().copy(tokenState = "Refreshing the saved Discord token…")
            }
            if (payload == null) {
                // Clear before returning: pause/stop during a token refresh must not leave an old card.
                SpyLogger.event("DISCORD", "card_clear_token_refresh")
                client.setCard(null)
                setStatus("Sharing is on. The card shows only while a song is playing.")
                return
            }
            if (!ready) setStatus("Refreshing Discord sign-in to connect to the gateway…")
            return
        } else if (!ready) {
            turnOffForMissingToken(
                message = STATUS_NEEDS_SIGN_IN,
                tokenStateText = "No valid Discord token. Sign in with Discord.",
                sendClear = false
            )
            return
        } else {
            // The socket already authenticated; keep it until a refresh or sign-in completes.
            updateDiagnostics {
                it.withToken().copy(tokenState = "Discord token expired; existing gateway session stays active.")
            }
        }

        if (payload == null) {
            SpyLogger.event("DISCORD", "card_clear no_track_or_paused member_list=cleared")
            SpyLogger.event("DISCORD", "member_list display=off cleared=1")
            client.setCard(null)
            setStatus("Sharing is on. The card shows only while a song is playing.")
            return
        }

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
        SpyLogger.event("DISCORD", "card_set name=${card.name.take(60)} details=\"${card.details.take(120)}\" state=\"${card.state.take(120)}\" startMs=${card.startMs} endMs=${card.endMs} largeImage=${if (card.largeImage.isNotBlank()) "yes" else "no"} ready=$ready")
        SpyLogger.event("DISCORD", "member_list display=STATE status_display_type=1 state=\"${card.state.take(120)}\" details=\"${card.details.take(120)}\"")
        client.setCard(card)
        if (!ready) {
            setStatus("Connecting to the Discord gateway to share ${payload.label}…")
        } else {
            setStatus("Updating Discord status…")
        }
    }

    /** MainActivity calls this on resume and when Discord sign-in changes. */
    fun setSignInState(signedIn: Boolean) {
        SpyLogger.event("DISCORD", "signin_state signedIn=$signedIn runtimeOn=$runtimeOn")
        val snap = runCatching { DiscordConnection.snapshot() }.getOrNull()
        if (!signedIn) {
            if (runtimeOn && snap?.hasToken == false) {
                turnOffForMissingToken(
                    message = STATUS_NEEDS_SIGN_IN,
                    tokenStateText = "Not signed in. Sign in with Discord first.",
                    sendClear = true
                )
            } else if (runtimeOn) {
                updateDiagnostics {
                    it.withToken().copy(tokenState = "Discord token expired. Waiting for refresh or sign in again.")
                }
            }
            return
        }
        val token = runCatching { DiscordConnection.currentAccessToken() }.getOrDefault("")
        if (token.isBlank()) {
            refreshTokenDiagnostics()
            return
        }
        val appId = AppState.settings.discordAppId
        client.updateToken(token)
        client.configure(token, appId)
        if (runtimeOn) client.setEnabled(true)
        updateDiagnostics {
            it.withToken().copy(tokenState = "Saved Discord token available on this phone.")
        }
    }

    /**
     * Called on the main thread by DiscordConnection after token sign-in,
     * sign-out or an automatic refresh. Keeps the gateway session on the new
     * token without closing it when a refresh succeeds.
     */
    fun onTokenUpdated(token: String) {
        SpyLogger.event("DISCORD", "token_updated runtimeOn=$runtimeOn blank=${token.isBlank()} len=${token.length}")
        if (!runtimeOn) {
            refreshTokenDiagnostics()
            return
        }
        if (token.isBlank()) {
            turnOffForMissingToken(
                message = STATUS_NEEDS_SIGN_IN,
                tokenStateText = "Not signed in or token expired. Sign in with Discord again.",
                sendClear = true
            )
            return
        }
        client.updateToken(token)
        updateDiagnostics {
            it.withToken().copy(tokenState = "Saved Discord token available on this phone.")
        }
        val state = lastState
        if (state != null) {
            onPlaybackChanged(state, AppState.signedIn)
        } else {
            client.setEnabled(true)
        }
        scheduleTokenRefresh()
    }

    /** One-shot timer that refreshes the access token shortly before it expires while connected. */
    private fun scheduleTokenRefresh() {
        main.removeCallbacks(tokenRefreshRunnable)
        if (!runtimeOn || !ready) return
        val snap = runCatching { DiscordConnection.snapshot() }.getOrNull() ?: return
        val expiresAt = snap.expiresAtMs
        if (!snap.hasToken || expiresAt <= 0L) return
        val delay = (expiresAt - System.currentTimeMillis() - 5 * 60_000L).coerceAtLeast(60_000L)
        SpyLogger.event("DISCORD", "token_refresh_scheduled delayMs=$delay")
        main.postDelayed(tokenRefreshRunnable, delay)
    }

    private fun cancelTokenRefresh() {
        main.removeCallbacks(tokenRefreshRunnable)
        SpyLogger.event("DISCORD", "token_refresh_cancelled")
    }

    /** Turns Rich Presence off with a plain sign-in message when no usable token remains. */
    private fun turnOffForMissingToken(message: String, tokenStateText: String, sendClear: Boolean) {
        SpyLogger.warn("DISCORD", "turn_off_missing_token sendClear=$sendClear message=${message.take(200)}")
        cancelTokenRefresh()
        client.shutdown(sendClear)
        runtimeOn = false
        ready = false
        initFailed = false
        lastState = null
        authRetryUsed = false
        setStatus(message)
        updateDiagnostics {
            it.withToken().copy(
                tokenState = tokenStateText,
                socketState = "Off",
                sessionState = "Not connected",
                lastError = message
            )
        }
        AppState.discordRuntimeOn = false
        AppState.discordInitFailed = false
        AppState.update(JSONObject().put("discord_presence", false))
        AppState.notifyChanged()
    }

    /** Refreshes the token-only diagnostics lines from the latest saved token state. */
    fun refreshTokenDiagnostics() {
        updateDiagnostics { it.withToken() }
    }

    /** Switch off, sign out or session reset: clears the card and closes the socket. */
    fun clear() {
        SpyLogger.event("DISCORD", "clear runtimeOn=$runtimeOn")
        cancelTokenRefresh()
        client.shutdown(true)
        runtimeOn = false
        ready = false
        initFailed = false
        lastState = null
        authRetryUsed = false
        setStatus(STATUS_SHARING_OFF)
        // Do not call currentAccessToken here: clear can run right before sign-out and must not start a refresh.
        val hasToken = runCatching { DiscordConnection.snapshot().hasToken }.getOrDefault(false)
        updateDiagnostics {
            it.withToken().copy(
                tokenState = if (hasToken) "Saved Discord token available on this phone." else "Not signed in.",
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
            it.withToken().copy(socketState = state, sessionState = session)
        }
        if (runtimeOn && state == "Connecting…") {
            setStatus(STATUS_CONNECTING)
        }
    }

    private fun handleAuthFailure(session: Long, closeCode: Int, message: String) {
        val retryable = closeCode == 4004 || closeCode == 4009 || closeCode == 4014
        if (retryable && !authRetryUsed) {
            authRetryUsed = true
            SpyLogger.warn("DISCORD", "auth_retry closeCode=$closeCode message=${message.take(200)}")
            val rejectedToken = client.currentToken()
            setStatus("Discord rejected the token. Refreshing Discord sign-in and retrying once…")
            updateDiagnostics {
                it.withToken().copy(
                    socketState = "Stopped (close code $closeCode)",
                    sessionState = "Token rejected; refreshing and retrying once",
                    lastPresenceResult = "Retrying once after token refresh.",
                    lastError = message
                )
            }
            recordStep("Gateway close $closeCode; refreshing token and retrying once")
            DiscordConnection.refreshAfterUnauthorized(rejectedToken) { newToken ->
                if (!runtimeOn || !isCurrentSession(session)) return@refreshAfterUnauthorized
                if (newToken.isBlank()) {
                    finalAuthFailure(
                        "Discord rejected the saved token and the refresh failed (close code $closeCode). Tap Sign out, then Sign in again."
                    )
                } else {
                    recordStep("Token refreshed; retrying gateway once")
                    SpyLogger.event("DISCORD", "auth_retry_token_refreshed closeCode=$closeCode")
                    client.updateToken(newToken)
                    updateDiagnostics {
                        it.withToken().copy(
                            tokenState = "Token refreshed; reconnecting to the gateway…",
                            socketState = "Connecting…",
                            sessionState = "Retrying gateway with refreshed token",
                            lastError = "None."
                        )
                    }
                    val state = lastState
                    client.setEnabled(true)
                    if (state != null) onPlaybackChanged(state, AppState.signedIn)
                }
            }
            return
        }
        val finalMessage = if (retryable) {
            "Discord rejected the saved token again after one refresh (close code $closeCode). Tap Sign out, then Sign in again."
        } else {
            message
        }
        finalAuthFailure(finalMessage, tokenRejected = retryable)
    }

    private fun finalAuthFailure(message: String, tokenRejected: Boolean = true) {
        SpyLogger.error("DISCORD", "final_auth_failure tokenRejected=$tokenRejected message=${message.take(300)}")
        cancelTokenRefresh()
        client.shutdown(false)
        runtimeOn = false
        ready = false
        initFailed = true
        lastState = null
        setStatus(message)
        updateDiagnostics {
            it.withToken().copy(
                tokenState = if (tokenRejected) {
                    "Discord rejected the saved token. Tap Sign out, then Sign in again."
                } else {
                    "Gateway closed with a non-retryable close code; the saved token was not refreshed."
                },
                socketState = if (tokenRejected) "Stopped (authentication failed)" else "Stopped (gateway closed)",
                sessionState = "Not connected",
                restCheck = client.restCheckInfo(),
                identifyInfo = client.identifyInfo(),
                lastError = message
            )
        }
        AppState.discordRuntimeOn = false
        AppState.discordInitFailed = true
        AppState.update(JSONObject().put("discord_presence", false))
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
        updateDiagnostics { it.withToken().copy(lastStep = clean) }
    }

    private data class TokenDiagnostics(
        val stored: String,
        val scopes: String,
        val refreshedAt: String,
        val attempt: String
    )

    private fun tokenDiagnostics(): TokenDiagnostics {
        val snap = runCatching { DiscordConnection.snapshot() }.getOrNull()
        val stored = if (snap?.hasToken == true) "Yes" else "No"
        val scopes = when {
            snap == null -> "Unknown"
            snap.scopes.isNotBlank() -> snap.scopes
            snap.hasToken -> "openid sdk.social_layer_presence (not recorded)"
            else -> "None recorded."
        }
        val refreshed = when {
            snap == null -> "Unknown"
            snap.lastRefreshedAtMs > 0L -> formatTime(snap.lastRefreshedAtMs)
            snap.hasToken && snap.signedInAtMs > 0L ->
                "Not refreshed yet (signed in ${formatTime(snap.signedInAtMs)})"
            else -> "Never"
        }
        val attempt = snap?.signInAttempt?.takeIf { it.isNotBlank() }
            ?: "No sign-in attempt recorded yet."
        return TokenDiagnostics(stored, scopes, refreshed, attempt)
    }

    private fun DiscordGatewayDiagnostics.Diagnostics.withToken(): DiscordGatewayDiagnostics.Diagnostics {
        val t = tokenDiagnostics()
        val fixedTokenState = if (t.stored == "No" && (
                tokenState.startsWith("Saved Discord token") ||
                    tokenState.startsWith("Discord token expired") ||
                    tokenState == "Not checked yet."
                )
        ) {
            "Not signed in. Sign in with Discord first."
        } else {
            tokenState
        }
        return copy(
            tokenState = fixedTokenState,
            tokenStored = t.stored,
            tokenScopes = t.scopes,
            tokenRefreshedAt = t.refreshedAt,
            signInAttempt = t.attempt
        )
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

    private fun setStatus(text: String) {
        if (status == text) return
        status = text
        SpyLogger.event("DISCORD", "status=${text.take(300)}")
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
