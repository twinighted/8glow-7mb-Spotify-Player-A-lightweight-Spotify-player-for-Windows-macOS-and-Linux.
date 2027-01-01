package io.github.twinighted.rustifymobile.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Main-process Discord gateway client, written from Discord's public gateway
 * protocol documentation. It is a small RFC 6455 WebSocket client over TLS
 * (no OkHttp, no WebRTC, no native Discord SDK) that connects to
 * `wss://gateway.discord.gg`, handles HELLO, IDENTIFY, READY, heartbeats,
 * reconnects and PRESENCE_UPDATE frames.
 *
 * All network work runs on daemon gateway threads. Public methods only update
 * small synchronized state and schedule work, so they never wait for a socket
 * or a handshake on the caller's thread. When the switch is off or no card
 * should be shown, the socket is closed, timers are cancelled and no heartbeat
 * or reconnect runs.
 */
internal class DiscordGatewayClient(private val listener: Listener) {
    interface Listener {
        fun onSocketState(session: Long, state: String)
        fun onStep(session: Long, step: String)
        fun onSessionReady(session: Long)
        fun onPresenceResult(session: Long, result: String, activity: String)
        fun onPresenceCleared(session: Long, result: String)
        fun onError(session: Long, message: String)
        fun onRestCheck(session: Long, result: String)
        fun onIdentifyInfo(session: Long, info: String)
        fun onAuthFailure(session: Long, closeCode: Int, message: String)
        fun onReconnectScheduled(session: Long, delayMs: Long)
    }

    /** True while `session` is the current connection generation. Never blocks on I/O. */
    fun isSessionCurrent(session: Long): Boolean = synchronized(lock) { session == generation }

    /** Immutable card values built from the real playing track and Settings. */
    data class Card(
        val name: String,
        val details: String,
        val state: String,
        val startMs: Long,
        val endMs: Long,
        val largeImage: String,
        val appId: String
    )

    private data class Config(val token: String, val appId: String)

    private data class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    private class ReconnectRequested(val reason: String) : IOException(reason)

    private class ClosedByServer(val code: Int, val reason: String) : IOException(reason)

    private val lock = Any()
    private val writeLock = Any()
    private val appNames = ConcurrentHashMap<String, String>()
    private val assetPaths = ConcurrentHashMap<String, String>()
    private val assetFailedAt = ConcurrentHashMap<String, Long>()
    private val assetPending = ConcurrentHashMap.newKeySet<String>()
    private val appNamesPending = ConcurrentHashMap.newKeySet<String>()
    private val random = SecureRandom()
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor(daemonFactory("rustify-discord-gateway-timer"))
    private val reader: ExecutorService =
        Executors.newSingleThreadExecutor(daemonFactory("rustify-discord-gateway-reader"))
    private val sender: ExecutorService =
        Executors.newSingleThreadExecutor(daemonFactory("rustify-discord-gateway-sender"))
    private val assets: ExecutorService =
        Executors.newSingleThreadExecutor(daemonFactory("rustify-discord-gateway-assets"))

    private var enabled = false
    private var token = ""
    private var appId = ""
    private var desiredCard: Card? = null
    private var generation = 0L
    private var connecting = false
    private var socket: SSLSocket? = null
    private var output: OutputStream? = null
    private var ready = false
    private var seq: Long? = null
    private var heartbeatFuture: ScheduledFuture<*>? = null
    private var reconnectFuture: ScheduledFuture<*>? = null
    private var lastAck = true
    private var backoffMs = INITIAL_BACKOFF_MS
    private var lastRestCheck = "Not checked yet."
    private var lastIdentifyInfo = "No IDENTIFY sent yet."

    /** Last plain-language REST token check result. Never contains token text. */
    fun restCheckInfo(): String = synchronized(lock) { lastRestCheck }

    /** Last plain-language IDENTIFY summary (op, token length, fields, URL). Never contains token text. */
    fun identifyInfo(): String = synchronized(lock) { lastIdentifyInfo }

    /** Updates only the saved OAuth token for the next connect or send. No network call. */
    fun updateToken(newToken: String) {
        val clean = newToken.trim()
        if (clean.isEmpty()) return
        synchronized(lock) { token = clean }
        SpyLogger.event("DISCORD", "gateway_token_updated len=${clean.length}")
    }

    /** Current token value, used only to detect whether a rejected token was already replaced. */
    fun currentToken(): String = synchronized(lock) { token }

    /** Updates the saved OAuth token and Discord Application ID. No network call. */
    fun configure(newToken: String, newAppId: String) {
        val cleanToken = newToken.trim()
        val cleanAppId = newAppId.trim()
        var restart = false
        synchronized(lock) {
            if (token == cleanToken && appId == cleanAppId) return
            token = cleanToken
            appId = cleanAppId
            restart = socket != null || connecting || reconnectFuture != null
        }
        SpyLogger.event("DISCORD", "gateway_configure tokenLen=${cleanToken.length} appIdCustom=${cleanAppId.isNotBlank()} restart=$restart")
        if (restart) {
            stopConnection(sendClear = true)
            startOrUpdate()
        }
    }

    /** Turns the gateway on or off. Turning it off clears and closes the socket. */
    fun setEnabled(value: Boolean) {
        SpyLogger.event("DISCORD", "gateway_enabled=$value")
        if (value) {
            synchronized(lock) {
                if (enabled) return
                enabled = true
            }
            startOrUpdate()
        } else {
            synchronized(lock) { enabled = false }
            stopConnection(sendClear = true)
        }
    }

    /**
     * Sets the card to show. `null` clears presence and disconnects so there is
     * no heartbeat or socket cost while music is stopped or paused without
     * Playing card. A new card updates in place without clearing first.
     */
    fun setCard(card: Card?) {
        val stop: Boolean
        synchronized(lock) {
            desiredCard = card
            stop = card == null
        }
        SpyLogger.event("DISCORD", "gateway_set_card action=${if (stop) "clear" else "set"} details=\"${card?.details?.take(80) ?: ""}\"")
        if (stop) {
            stopConnection(sendClear = true)
        } else {
            startOrUpdate()
        }
    }

    /** Stops all work. If `sendClear` is true and a session is ready, clears the card first. */
    fun shutdown(sendClear: Boolean) {
        SpyLogger.event("DISCORD", "gateway_shutdown sendClear=$sendClear")
        synchronized(lock) {
            enabled = false
            desiredCard = null
        }
        stopConnection(sendClear)
    }

    private fun startOrUpdate() {
        var connectNow = false
        var sendNow = false
        synchronized(lock) {
            if (!enabled || desiredCard == null || token.isEmpty()) return
            when {
                socket != null && ready -> sendNow = true
                socket == null && !connecting && reconnectFuture == null -> connectNow = true
                // Connecting or waiting for reconnect: READY sends the latest desired card.
            }
        }
        if (connectNow) scheduleConnectNow()
        if (sendNow) schedulePresenceSend()
    }

    private fun scheduleConnectNow() {
        val gen: Long
        synchronized(lock) {
            if (!enabled || desiredCard == null || token.isEmpty()) return
            if (socket != null || connecting) return
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            connecting = true
            gen = generation
        }
        SpyLogger.event("DISCORD", "gateway_connect_now gen=$gen")
        reader.execute { runConnection(gen) }
    }

    private fun onReconnectTimer(gen: Long) {
        synchronized(lock) {
            if (gen != generation) return
            reconnectFuture = null
            if (!enabled || desiredCard == null || token.isEmpty()) return
        }
        scheduleConnectNow()
    }

    private fun stopConnection(sendClear: Boolean) {
        val oldSocket: SSLSocket?
        val oldOutput: OutputStream?
        val shouldClear: Boolean
        val session: Long
        synchronized(lock) {
            generation++
            session = generation
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            heartbeatFuture?.cancel(false)
            heartbeatFuture = null
            val s = socket
            val out = output
            shouldClear = sendClear && ready && out != null
            oldSocket = s
            oldOutput = out
            socket = null
            output = null
            ready = false
            connecting = false
            seq = null
            lastAck = true
            backoffMs = INITIAL_BACKOFF_MS
        }
        SpyLogger.event("DISCORD", "gateway_stop sendClear=$sendClear shouldClear=$shouldClear session=$session")
        if (shouldClear && oldOutput != null) {
            listener.onSocketState(session, "Clearing presence…")
            val s = oldSocket
            sender.execute {
                try {
                    synchronized(writeLock) {
                        writeTextFrame(oldOutput, clearPresenceJson().toString())
                    }
                    listener.onPresenceCleared(session, "Presence cleared at ${clockTime()}")
                } catch (t: Throwable) {
                    SpyLogger.error("DISCORD", "gateway_clear_failed session=$session", t)
                    listener.onError(session, "Could not clear Discord presence: ${safeMessage(t)}")
                } finally {
                    closeQuietly(s)
                }
            }
        } else {
            // Close off the UI thread so a slow socket close can never block the switch.
            if (oldSocket != null) sender.execute { closeQuietly(oldSocket) }
            listener.onSocketState(session, "Off")
        }
    }

    private fun runConnection(gen: Long) {
        var s: SSLSocket? = null
        try {
            val cfg: Config
            synchronized(lock) {
                if (gen != generation || !enabled || desiredCard == null || token.isEmpty()) {
                    if (gen == generation) connecting = false
                    return
                }
                cfg = Config(token, appId)
            }
            SpyLogger.event("DISCORD", "gateway_tls_start gen=$gen host=$HOST port=$PORT")
            listener.onSocketState(gen, "Connecting…")
            listener.onStep(gen, "Opening TLS connection to $HOST:$PORT")

            // Check the token against REST first so Diagnostics separates a token problem
            // from an IDENTIFY or WebSocket problem. Runs on the reader thread; never blocks UI.
            val restResult = checkTokenRest(cfg.token)
            if (!isCurrent(gen)) {
                closeQuietly(s)
                return
            }
            synchronized(lock) {
                if (gen == generation) lastRestCheck = restResult
            }
            SpyLogger.event("DISCORD", "gateway_rest_result gen=$gen result=\"${restResult.take(200)}\"")
            listener.onRestCheck(gen, restResult)

            val context = SSLContext.getInstance("TLS")
            context.init(null, null, null)
            s = context.socketFactory.createSocket() as SSLSocket
            s.soTimeout = HANDSHAKE_TIMEOUT_MS
            val params = s.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            params.serverNames = listOf(SNIHostName(HOST))
            s.sslParameters = params

            val usable = synchronized(lock) {
                if (gen == generation && connecting && enabled && desiredCard != null) {
                    socket = s
                    true
                } else {
                    false
                }
            }
            if (!usable) {
                closeQuietly(s)
                return
            }

            s.connect(InetSocketAddress(HOST, PORT), HANDSHAKE_TIMEOUT_MS)
            if (!isCurrent(gen)) {
                closeQuietly(s)
                return
            }
            s.startHandshake()
            if (!isCurrent(gen)) {
                closeQuietly(s)
                return
            }

            SpyLogger.event("DISCORD", "gateway_tls_connected gen=$gen")
            listener.onSocketState(gen, "Connected (WebSocket handshake)")
            listener.onStep(gen, "TLS connected; sending WebSocket upgrade")
            val out = s.outputStream
            val buffered = BufferedInputStream(s.inputStream, 8192)
            val key = webSocketKey()
            out.write(upgradeRequest(key).toByteArray(StandardCharsets.US_ASCII))
            out.flush()

            val response = readHttpHeaders(buffered)
            validateUpgrade(response, key)
            synchronized(lock) {
                if (gen != generation || socket !== s) {
                    closeQuietly(s)
                    return
                }
                output = out
            }
            s.soTimeout = HELLO_TIMEOUT_MS
            SpyLogger.event("DISCORD", "gateway_upgrade_ok gen=$gen")
            listener.onSocketState(gen, "Connected (waiting for HELLO)")
            listener.onStep(gen, "WebSocket upgrade accepted (HTTP 101)")

            var closeCode: Int? = null
            var closeReason: String? = null
            try {
                readLoop(gen, s, buffered, out)
            } catch (closed: ClosedByServer) {
                closeCode = closed.code
                closeReason = closed.reason
                SpyLogger.warn("DISCORD", "gateway_close_frame gen=$gen closeCode=${closed.code} reason=${closed.reason.take(200)}")
            }
            closeQuietly(s)
            connectionEnded(gen, s, null, closeCode, closeReason)
        } catch (reconnect: ReconnectRequested) {
            SpyLogger.warn("DISCORD", "gateway_reconnect_requested gen=$gen reason=${reconnect.reason.take(200)}")
            closeQuietly(s)
            connectionEnded(gen, s, null, null, reconnect.reason)
        } catch (t: Throwable) {
            closeQuietly(s)
            val message = if (isCurrent(gen)) safeMessage(t) else null
            if (message != null) SpyLogger.error("DISCORD", "gateway_connection_error gen=$gen message=${message.take(200)}", t)
            connectionEnded(gen, s, message, null, null)
        }
    }

    private fun readLoop(gen: Long, s: SSLSocket, inp: BufferedInputStream, out: OutputStream) {
        val fragments = ByteArrayOutputStream()
        var fragmentedOpcode = -1
        while (true) {
            if (!isCurrent(gen)) return
            val frame = readFrame(inp)
            when (frame.opcode) {
                OP_CONTINUATION -> {
                    if (fragmentedOpcode == -1) continue
                    fragments.write(frame.payload)
                    if (fragments.size() > MAX_MESSAGE_BYTES) {
                        throw IOException("Gateway message is too large")
                    }
                    if (frame.fin) {
                        if (fragmentedOpcode == OP_TEXT) {
                            handleText(gen, out, String(fragments.toByteArray(), StandardCharsets.UTF_8))
                        }
                        fragments.reset()
                        fragmentedOpcode = -1
                    }
                }
                OP_TEXT -> {
                    if (frame.fin) {
                        handleText(gen, out, String(frame.payload, StandardCharsets.UTF_8))
                    } else {
                        fragments.reset()
                        fragments.write(frame.payload)
                        fragmentedOpcode = OP_TEXT
                    }
                }
                OP_BINARY -> {
                    // Discord sends only text JSON on this gateway. Ignore binary frames.
                }
                OP_CLOSE -> {
                    val code = if (frame.payload.size >= 2) {
                        ((frame.payload[0].toInt() and 0xff) shl 8) or (frame.payload[1].toInt() and 0xff)
                    } else {
                        1005
                    }
                    val reason = if (frame.payload.size > 2) {
                        String(frame.payload, 2, frame.payload.size - 2, StandardCharsets.UTF_8)
                    } else {
                        ""
                    }
                    SpyLogger.warn("DISCORD", "gateway_server_close gen=$gen closeCode=$code reason=${reason.take(200)}")
                    runCatching {
                        synchronized(writeLock) { writeFrame(out, OP_CLOSE, frame.payload) }
                    }
                    throw ClosedByServer(code, reason)
                }
                OP_PING -> {
                    runCatching {
                        synchronized(writeLock) { writeFrame(out, OP_PONG, frame.payload) }
                    }
                }
                OP_PONG -> Unit
            }
        }
    }

    private fun handleText(gen: Long, out: OutputStream, text: String) {
        val json = try {
            JSONObject(text)
        } catch (t: Throwable) {
            SpyLogger.error("DISCORD", "gateway_bad_json gen=$gen len=${text.length}", t)
            listener.onError(gen, "Gateway sent invalid JSON: ${safeMessage(t)}")
            return
        }
        if (!isCurrent(gen)) return
        if (json.has("s") && !json.isNull("s")) {
            val nextSeq = json.optLong("s", -1L)
            if (nextSeq >= 0L) synchronized(lock) { seq = nextSeq }
        }
        when (json.optInt("op", -1)) {
            OP_HELLO -> {
                val d = json.optJSONObject("d") ?: return
                val interval = d.optLong("heartbeat_interval", DEFAULT_HEARTBEAT_MS)
                    .coerceIn(5_000L, 120_000L)
                synchronized(lock) {
                    if (gen != generation) return
                    lastAck = true
                }
                SpyLogger.event("DISCORD", "gateway_hello gen=$gen heartbeatMs=$interval")
                listener.onStep(gen, "HELLO received (heartbeat interval ${interval}ms)")
                listener.onSocketState(gen, "Connected (identifying)")
                sendIdentify(gen, out)
                startHeartbeat(gen, interval)
                runCatching {
                    val readTimeout = (interval * 2L + 5_000L).coerceIn(20_000L, 180_000L).toInt()
                    synchronized(lock) {
                        if (gen == generation) socket?.soTimeout = readTimeout
                    }
                }
            }
            OP_HEARTBEAT_ACK -> {
                synchronized(lock) { lastAck = true }
                listener.onStep(gen, "Heartbeat ACK received")
            }
            OP_HEARTBEAT -> {
                sendHeartbeat(gen, out)
            }
            OP_RECONNECT -> {
                listener.onStep(gen, "Gateway requested reconnect")
                throw ReconnectRequested("Gateway requested reconnect")
            }
            OP_INVALID_SESSION -> {
                synchronized(lock) { if (gen == generation) seq = null }
                listener.onStep(gen, "Invalid session; starting a new identify")
                throw ReconnectRequested("Invalid session")
            }
            OP_DISPATCH -> {
                val type = json.optString("t", "")
                SpyLogger.event("DISCORD", "gateway_dispatch gen=$gen type=${type.take(60)}")
                if (type == "READY") {
                    synchronized(lock) {
                        if (gen == generation) {
                            ready = true
                            connecting = false
                            backoffMs = INITIAL_BACKOFF_MS
                            lastAck = true
                        }
                    }
                    listener.onSocketState(gen, "Connected (READY)")
                    listener.onStep(gen, "READY received; gateway session ready")
                    listener.onSessionReady(gen)
                    schedulePresenceSend()
                } else if (type == "RESUMED") {
                    synchronized(lock) { if (gen == generation) ready = true }
                    listener.onSocketState(gen, "Connected (READY)")
                    listener.onStep(gen, "Gateway session resumed")
                    schedulePresenceSend()
                }
            }
        }
    }

    private fun sendIdentify(gen: Long, out: OutputStream) {
        val cfg: Config
        synchronized(lock) {
            if (gen != generation) throw IOException("Connection stopped")
            cfg = Config(token, appId)
        }
        // Discord accepts an OAuth2 user token on the gateway only as a Bearer token,
        // and Rich Presence needs no intents or capabilities, so send explicit zeros.
        val tokenField = if (cfg.token.startsWith("Bearer ", ignoreCase = true)) {
            cfg.token
        } else {
            "Bearer ${cfg.token}"
        }
        val properties = JSONObject()
            .put("os", "Android")
            .put("browser", "Rustify Mobile")
            .put("device", "Rustify Mobile")
            .put("browser_user_agent", "Rustify Mobile")
            .put("browser_version", CLIENT_VERSION)
            .put("client_version", CLIENT_VERSION)
            .put("client_build_number", 20900)
            .put("native_build_number", 20900)
            .put("release_channel", "unknown")
        val data = JSONObject()
            .put("token", tokenField)
            .put("intents", 0)
            .put("capabilities", 0)
            .put("properties", properties)
        val msg = JSONObject().put("op", OP_IDENTIFY).put("d", data)
        writeJson(gen, out, msg)
        val info = "op 2, token length ${cfg.token.length}, Bearer prefix yes, " +
            "capabilities 0, intents 0, url wss://$HOST$PATH"
        synchronized(lock) {
            if (gen == generation) lastIdentifyInfo = info
        }
        SpyLogger.event("DISCORD", "gateway_identify_sent gen=$gen tokenLen=${cfg.token.length} intents=0 capabilities=0")
        listener.onIdentifyInfo(gen, info)
        listener.onStep(gen, "IDENTIFY sent with Bearer token (length ${cfg.token.length})")
    }

    /** Plain-language result of GET /users/@me with the same Bearer token. Never logs the token. */
    private fun checkTokenRest(rawToken: String): String =
        runCatching {
            val conn = URL("https://discord.com/api/v10/users/@me").openConnection() as HttpsURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4_000
            conn.readTimeout = 5_000
            conn.setRequestProperty("Authorization", "Bearer $rawToken")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "RustifyMobile/$CLIENT_VERSION")
            try {
                val code = conn.responseCode
                if (code == 200) {
                    "users/@me HTTP 200 (token accepted by REST)"
                } else {
                    "users/@me HTTP $code (token rejected by REST)"
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { t ->
            SpyLogger.warn("DISCORD", "gateway_rest_check_failed error=${safeMessage(t)}")
            "users/@me check failed: ${safeMessage(t)}"
        }

    private fun startHeartbeat(gen: Long, intervalMs: Long) {
        synchronized(lock) {
            if (gen != generation) return
            heartbeatFuture?.cancel(false)
            val firstDelay = ThreadLocalRandom.current().nextLong(
                1L,
                intervalMs.coerceAtLeast(2L)
            )
            SpyLogger.event("DISCORD", "gateway_heartbeat_start gen=$gen intervalMs=$intervalMs firstDelayMs=$firstDelay")
            heartbeatFuture = scheduler.scheduleAtFixedRate(
                { heartbeatTick(gen) },
                firstDelay,
                intervalMs,
                TimeUnit.MILLISECONDS
            )
        }
    }

    private fun heartbeatTick(gen: Long) {
        var out: OutputStream? = null
        var currentSeq: Long? = null
        var missed = false
        var socketToClose: SSLSocket? = null
        synchronized(lock) {
            if (gen != generation || !enabled || socket == null || output == null) return
            if (!lastAck) {
                missed = true
                socketToClose = socket
            } else {
                lastAck = false
                out = output
                currentSeq = seq
            }
        }
        if (missed) {
            SpyLogger.warn("DISCORD", "gateway_heartbeat_ack_missed gen=$gen")
            // Close outside the lock: TLS close can wait on network I/O and would block the UI.
            closeQuietly(socketToClose)
            listener.onError(gen, "Heartbeat ACK not received; reconnecting")
            listener.onStep(gen, "Heartbeat ACK missed; closing socket")
            return
        }
        if (out == null) return
        try {
            val msg = JSONObject()
                .put("op", OP_HEARTBEAT)
                .put("d", if (currentSeq != null) currentSeq else JSONObject.NULL)
            writeJson(gen, out, msg)
        } catch (t: Throwable) {
            listener.onError(gen, "Heartbeat send failed: ${safeMessage(t)}")
            closeCurrentSocket(gen)
        }
    }

    private fun sendHeartbeat(gen: Long, out: OutputStream) {
        val currentSeq: Long?
        synchronized(lock) {
            if (gen != generation) return
            currentSeq = seq
        }
        val msg = JSONObject()
            .put("op", OP_HEARTBEAT)
            .put("d", if (currentSeq != null) currentSeq else JSONObject.NULL)
        try {
            writeJson(gen, out, msg)
        } catch (t: Throwable) {
            listener.onError(gen, "Heartbeat send failed: ${safeMessage(t)}")
            closeCurrentSocket(gen)
        }
    }

    private fun schedulePresenceSend() {
        sender.execute { sendDesiredPresence() }
    }

    private fun sendDesiredPresence() {
        val gen: Long
        val card: Card
        val out: OutputStream
        val accessToken: String
        synchronized(lock) {
            if (!enabled || !ready || socket == null || output == null) return
            val current = desiredCard ?: return
            gen = generation
            card = current
            out = output ?: return
            accessToken = token
        }
        val resolvedCard = resolveLargeImage(card, accessToken)
        val summary = activitySummary(resolvedCard)
        try {
            val msg = JSONObject()
                .put("op", OP_PRESENCE_UPDATE)
                .put("d", presencePayload(resolvedCard))
            synchronized(writeLock) {
                synchronized(lock) {
                    if (gen != generation || !ready || output == null) return
                }
                writeTextFrame(out, msg.toString())
            }
            SpyLogger.event("DISCORD", "gateway_presence_written gen=$gen summary=\"${summary.take(400)}\"")
            listener.onPresenceResult(
                gen,
                "Presence update written to Discord gateway at ${clockTime()}",
                summary
            )
        } catch (t: Throwable) {
            val message = "Presence update failed: ${safeMessage(t)}"
            SpyLogger.error("DISCORD", "gateway_presence_failed gen=$gen summary=\"${summary.take(300)}\" message=${message.take(200)}", t)
            listener.onPresenceResult(gen, message, summary)
            listener.onError(gen, message)
            closeCurrentSocket(gen)
        }
    }

    /**
     * Turns an HTTPS cover URL into a Discord external-asset reference so the
     * cover displays reliably. Never blocks the sender thread: the first send
     * uses the raw URL while the asset is registered on a separate daemon
     * executor, and a successful registration schedules one updated presence
     * with the mp: reference. Failed registrations fall back to the raw URL and
     * are retried only after a cooldown.
     */
    private fun resolveLargeImage(card: Card, accessToken: String): Card {
        val url = card.largeImage.trim()
        if (url.isEmpty() || !url.startsWith("https://")) return card
        val appId = card.appId.trim()
        if (!appId.matches(Regex("\\d{17,20}")) || accessToken.isEmpty()) return card
        val key = "$appId|$url"
        assetPaths[key]?.let { return card.copy(largeImage = it) }
        val failedAt = assetFailedAt[key]
        val now = System.currentTimeMillis()
        if ((failedAt == null || now - failedAt >= ASSET_RETRY_MS) && assetPending.add(key)) {
            val tokenForAsset = accessToken
            assets.execute {
                val resolved = registerExternalAsset(appId, url, tokenForAsset)
                assetPending.remove(key)
                if (resolved.isNotEmpty()) {
                    SpyLogger.event("DISCORD", "asset_resolved ok=true path=$resolved")
                    assetFailedAt.remove(key)
                    if (assetPaths.size > 128) assetPaths.clear()
                    assetPaths[key] = resolved
                    sender.execute { sendDesiredPresence() }
                } else {
                    SpyLogger.warn("DISCORD", "asset_resolved ok=false url=${url.take(140)}")
                    if (assetFailedAt.size > 128) assetFailedAt.clear()
                    assetFailedAt[key] = System.currentTimeMillis()
                }
            }
        }
        return card
    }

    /** Network registration only; runs on the dedicated asset daemon thread. */
    private fun registerExternalAsset(appId: String, url: String, accessToken: String): String =
        runCatching {
            val body = JSONObject().put("urls", JSONArray().put(url)).toString()
                .toByteArray(StandardCharsets.UTF_8)
            val conn = URL("https://discord.com/api/v10/applications/$appId/external-assets")
                .openConnection() as HttpsURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 4_000
            conn.readTimeout = 6_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $accessToken")
            conn.setRequestProperty("User-Agent", "RustifyMobile/$CLIENT_VERSION")
            conn.setFixedLengthStreamingMode(body.size)
            try {
                conn.outputStream.use { it.write(body) }
                if (conn.responseCode in 200..299) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use {
                        it.readText().take(16_384)
                    }
                    val arr = JSONArray(text)
                    if (arr.length() > 0) {
                        val path = arr.getJSONObject(0).optString("external_asset_path", "").trim()
                        if (path.isNotEmpty()) "mp:$path" else ""
                    } else {
                        ""
                    }
                } else {
                    ""
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")

    private fun presencePayload(card: Card): JSONObject {
        val activity = JSONObject()
        activity.put("name", activityName(card))
        // Type 2 is Listening. With name Spotify, Discord writes "Listening to Spotify".
        activity.put("type", 2)
        activity.put("details", card.details)
        if (card.state.isNotBlank()) activity.put("state", card.state)
        val numericAppId = card.appId.toLongOrNull()
        if (numericAppId != null && numericAppId > 0L) {
            activity.put("application_id", numericAppId)
        }
        if (card.startMs > 0L || card.endMs > 0L) {
            val timestamps = JSONObject()
            if (card.startMs > 0L) timestamps.put("start", card.startMs)
            if (card.endMs > 0L) timestamps.put("end", card.endMs)
            activity.put("timestamps", timestamps)
        }
        if (card.largeImage.isNotBlank()) {
            val assets = JSONObject()
            assets.put("large_image", card.largeImage)
            activity.put("assets", assets)
        }
        activity.put("platform", "android")
        // STATE (1): the member list reads "Listening to <artist>" from the
        // state field (artists joined with ", "). This field belongs on the
        // activity object, beside name, type, details and state. The card heading
        // still says "Listening to Spotify" because name is Spotify and type is 2.
        activity.put("status_display_type", 1)

        val activities = JSONArray()
        activities.put(activity)
        return JSONObject()
            .put("activities", activities)
            .put("afk", false)
            .put("since", JSONObject.NULL)
            .put("status", "online")
    }

    private fun clearPresenceJson(): JSONObject =
        JSONObject()
            .put("activities", JSONArray())
            .put("afk", false)
            .put("since", JSONObject.NULL)
            .put("status", "online")

    private fun activitySummary(card: Card): String {
        val parts = ArrayList<String>()
        parts.add("name=\"${activityName(card)}\"")
        parts.add("type=Listening")
        parts.add("details=\"${card.details}\"")
        if (card.state.isNotBlank()) parts.add("state=\"${card.state}\"")
        if (card.startMs > 0L || card.endMs > 0L) {
            parts.add("timestamps(${card.startMs}..${card.endMs})")
        }
        if (card.largeImage.isNotBlank()) {
            parts.add("large_image=\"${card.largeImage}\"")
        } else {
            parts.add("large_image=omitted")
        }
        parts.add("platform=android")
        parts.add("status_display_type=STATE")
        parts.add("status=online")
        return parts.joinToString(", ")
    }

    private fun connectionEnded(
        gen: Long,
        endedSocket: SSLSocket?,
        errorMessage: String?,
        closeCode: Int?,
        closeReason: String?
    ) {
        var schedule = false
        var delay = 0L
        var fatal = false
        var fatalMessage = ""
        synchronized(lock) {
            if (endedSocket != null && socket === endedSocket) {
                socket = null
                output = null
            } else if (gen != generation) {
                return
            }
            if (gen != generation) return
            heartbeatFuture?.cancel(false)
            heartbeatFuture = null
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            ready = false
            connecting = false
            seq = null
            lastAck = true
            if (closeCode != null && closeCode in FATAL_CLOSE_CODES) {
                fatal = true
                enabled = false
                desiredCard = null
                fatalMessage = "Discord closed this gateway session (close code $closeCode" +
                    (if (!closeReason.isNullOrBlank()) ": $closeReason" else "") + ")."
            } else if (enabled && desiredCard != null && token.isNotEmpty()) {
                schedule = true
                delay = backoffMs
                backoffMs = (backoffMs * 2L).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
        SpyLogger.event("DISCORD", "gateway_ended gen=$gen fatal=$fatal schedule=$schedule delay=$delay closeCode=${closeCode ?: -1} closeReason=${(closeReason ?: "").take(160)} error=${(errorMessage ?: "").take(200)}")
        if (fatal) {
            listener.onSocketState(gen, "Stopped (gateway closed with code $closeCode)")
            listener.onStep(gen, "Gateway closed with fatal code $closeCode")
            listener.onError(gen, fatalMessage)
            listener.onAuthFailure(gen, closeCode ?: 0, fatalMessage)
            return
        }
        if (!errorMessage.isNullOrBlank()) {
            listener.onError(gen, errorMessage)
            listener.onStep(gen, "Gateway connection lost: $errorMessage")
        } else {
            val detail = when {
                closeCode != null && closeReason != null -> "code $closeCode, $closeReason"
                closeCode != null -> "code $closeCode"
                !closeReason.isNullOrBlank() -> closeReason
                else -> "connection lost"
            }
            listener.onStep(gen, "Gateway connection closed: $detail")
        }
        if (schedule) {
            SpyLogger.event("DISCORD", "gateway_reconnect_scheduled gen=$gen delayMs=$delay")
            val seconds = (delay / 1000L).coerceAtLeast(1L)
            listener.onSocketState(gen, "Reconnecting in ${seconds}s…")
            listener.onReconnectScheduled(gen, delay)
            synchronized(lock) {
                if (gen == generation && enabled && desiredCard != null && token.isNotEmpty()) {
                    reconnectFuture?.cancel(false)
                    reconnectFuture = scheduler.schedule(
                        { onReconnectTimer(gen) },
                        delay,
                        TimeUnit.MILLISECONDS
                    )
                }
            }
        } else if (gen == generation) {
            listener.onSocketState(gen, "Off")
        }
    }

    private fun writeJson(gen: Long, out: OutputStream, msg: JSONObject) {
        synchronized(writeLock) {
            synchronized(lock) {
                if (gen != generation) throw IOException("Connection stopped")
            }
            writeTextFrame(out, msg.toString())
        }
    }

    private fun closeCurrentSocket(gen: Long) {
        val s = synchronized(lock) { if (gen == generation) socket else null }
        closeQuietly(s)
    }

    private fun isCurrent(gen: Long): Boolean = synchronized(lock) {
        gen == generation && enabled && desiredCard != null && token.isNotEmpty()
    }

    private fun readFrame(inp: InputStream): Frame {
        val first = inp.read()
        if (first < 0) throw EOFException("Gateway closed the connection")
        val second = inp.read()
        if (second < 0) throw EOFException("Gateway closed the connection")
        val fin = (first and 0x80) != 0
        val opcode = first and 0x0f
        val masked = (second and 0x80) != 0
        var length = (second and 0x7f).toLong()
        if (length == 126L) {
            val hi = inp.read()
            val lo = inp.read()
            if (hi < 0 || lo < 0) throw EOFException("Gateway closed the connection")
            length = ((hi shl 8) or lo).toLong()
        } else if (length == 127L) {
            var value = 0L
            for (i in 0 until 8) {
                val b = inp.read()
                if (b < 0) throw EOFException("Gateway closed the connection")
                value = (value shl 8) or b.toLong()
            }
            if (value < 0L) throw IOException("Invalid WebSocket frame length")
            length = value
        }
        if (length < 0L || length > MAX_MESSAGE_BYTES) {
            throw IOException("WebSocket frame is too large")
        }
        val mask = if (masked) readExact(inp, 4) else null
        val payload = readExact(inp, length.toInt())
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        if ((opcode and 0x8) != 0) {
            if (!fin || length > 125L) throw IOException("Invalid WebSocket control frame")
        }
        return Frame(fin, opcode, payload)
    }

    private fun readExact(inp: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = inp.read(buf, offset, count - offset)
            if (n < 0) throw EOFException("Gateway closed the connection")
            offset += n
        }
        return buf
    }

    private fun writeTextFrame(out: OutputStream, text: String) {
        writeFrame(out, OP_TEXT, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val first = (0x80 or (opcode and 0x0f)).toByte()
        val length = payload.size
        out.write(first.toInt())
        when {
            length < 126 -> out.write(0x80 or length)
            length <= 0xFFFF -> {
                out.write(0x80 or 126)
                out.write((length ushr 8) and 0xff)
                out.write(length and 0xff)
            }
            else -> {
                out.write(0x80 or 127)
                val longLength = length.toLong()
                for (shift in 7 downTo 0) {
                    out.write(((longLength ushr (shift * 8)) and 0xffL).toInt())
                }
            }
        }
        val mask = ByteArray(4)
        random.nextBytes(mask)
        out.write(mask)
        val masked = ByteArray(length)
        for (i in 0 until length) {
            masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        out.write(masked)
        out.flush()
    }

    private fun webSocketKey(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun upgradeRequest(key: String): String =
        "GET $PATH HTTP/1.1\r\n" +
            "Host: $HOST\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\n" +
            "User-Agent: RustifyMobile/$CLIENT_VERSION\r\n" +
            "\r\n"

    private fun readHttpHeaders(inp: InputStream): String {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < MAX_HTTP_HEADER_BYTES) {
            val b = inp.read()
            if (b < 0) throw EOFException("Gateway closed during WebSocket upgrade")
            out.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> return out.toString("US-ASCII")
                else -> if (b == '\r'.code) 1 else 0
            }
        }
        throw IOException("WebSocket upgrade response headers are too large")
    }

    private fun validateUpgrade(response: String, key: String) {
        val lines = response.split("\r\n")
        val status = lines.firstOrNull().orEmpty()
        if (!status.startsWith("HTTP/1.1 101") && !status.startsWith("HTTP/1.0 101")) {
            throw IOException("WebSocket upgrade rejected: ${status.take(120)}")
        }
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                    line.substring(idx + 1).trim()
            }
        }
        val upgrade = headers["upgrade"]?.lowercase(Locale.US)
        if (upgrade != null && upgrade != "websocket") {
            throw IOException("Unexpected WebSocket upgrade header")
        }
        val expected = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((key + WS_GUID).toByteArray(StandardCharsets.US_ASCII))
        )
        val actual = headers["sec-websocket-accept"]
        if (actual != expected) {
            throw IOException("WebSocket handshake accept key did not match")
        }
    }

    private fun closeQuietly(s: SSLSocket?) {
        runCatching { s?.close() }
    }

    /**
     * Built-in app id keeps "Spotify"; custom app ids use their registered
     * Discord app name. The name lookup runs on the asset daemon executor and
     * never blocks the gateway sender: the first update uses the default name
     * and a successful lookup schedules one updated presence.
     */
    private fun activityName(card: Card): String {
        if (card.name.isNotBlank()) return card.name
        val id = card.appId.trim()
        if (!id.matches(Regex("\\d{17,20}"))) return DISCORD_APP_NAME
        appNames[id]?.let { return it }
        if (appNamesPending.add(id)) {
            assets.execute {
                val name = fetchAppName(id).ifEmpty { DISCORD_APP_NAME }
                appNames[id] = name
                appNamesPending.remove(id)
                sender.execute { sendDesiredPresence() }
            }
        }
        return DISCORD_APP_NAME
    }

    /** Network lookup only; runs on the dedicated asset daemon thread. */
    private fun fetchAppName(id: String): String =
        runCatching {
            val conn = URL("https://discord.com/api/v10/applications/$id/rpc").openConnection() as HttpsURLConnection
            conn.connectTimeout = 4_000
            conn.readTimeout = 4_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "RustifyMobile/$CLIENT_VERSION")
            try {
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(16_384) }
                    JSONObject(body).optString("name", "").trim().take(80)
                } else {
                    SpyLogger.warn("DISCORD", "app_name_lookup http=${conn.responseCode} id=$id")
                    ""
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")

    private fun clockTime(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    private fun safeMessage(t: Throwable): String =
        t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName

    private companion object {
        const val HOST = "gateway.discord.gg"
        const val PORT = 443
        const val PATH = "/?v=10&encoding=json"
        const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val CLIENT_VERSION = "0.2.9"

        const val OP_DISPATCH = 0
        const val OP_HEARTBEAT = 1
        const val OP_IDENTIFY = 2
        const val OP_PRESENCE_UPDATE = 3
        const val OP_RECONNECT = 7
        const val OP_INVALID_SESSION = 9
        const val OP_HELLO = 10
        const val OP_HEARTBEAT_ACK = 11

        const val OP_CONTINUATION = 0
        const val OP_TEXT = 1
        const val OP_BINARY = 2
        const val OP_CLOSE = 8
        const val OP_PING = 9
        const val OP_PONG = 10

        // 4004, 4009 and 4014 can follow a stale token: one refresh and retry is allowed in the facade.
        val FATAL_CLOSE_CODES = setOf(4004, 4009, 4010, 4011, 4012, 4013, 4014)

        const val DEFAULT_HEARTBEAT_MS = 41_250L
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 60_000L
        const val HANDSHAKE_TIMEOUT_MS = 15_000
        const val HELLO_TIMEOUT_MS = 20_000
        const val MAX_HTTP_HEADER_BYTES = 16 * 1024
        const val MAX_MESSAGE_BYTES = 4 * 1024 * 1024

        const val ASSET_RETRY_MS = 5 * 60_000L

        fun daemonFactory(name: String): ThreadFactory = ThreadFactory { runnable ->
            Thread(runnable, name).apply { isDaemon = true }
        }
    }
}
