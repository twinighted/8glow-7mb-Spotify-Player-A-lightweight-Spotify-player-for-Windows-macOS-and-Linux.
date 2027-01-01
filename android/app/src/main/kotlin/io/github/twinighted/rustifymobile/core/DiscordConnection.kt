package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Real Discord OAuth2 sign-in with the device authorization flow, phone only.
 *
 * The application id is the public client_id. Device flow needs no client secret
 * and no registered redirect URI: Discord shows a short code (and Rustify opens
 * the approval page in the phone browser) and this object asks the Discord token
 * endpoint until the user approves it. Polling runs only while the app is in the
 * foreground; leaving the app, hiding it or turning the screen off stops every
 * timer and network check until the app returns.
 *
 * Access and refresh tokens live only in this app's private SharedPreferences on
 * this phone, are sent only to discord.com API endpoints, and are never logged.
 *
 * Rich Presence sending is NOT done here: Android Rich Presence requires the
 * Discord Social SDK native transport talking to the installed Discord app.
 * This Kotlin-only app does not include it, so no status is invented or sent.
 */
object DiscordConnection {
    private const val API = "https://discord.com/api/v10"
    private const val PREFS = "rustify_discord"
    private const val DEFAULT_VERIFY = "https://discord.com/activate"
    // Discord documents the device flow for the Social SDK app scopes.
    private const val SCOPE = "openid sdk.social_layer_presence"
    private const val REFRESH_COOLDOWN_MS = 30_000L

    data class Snapshot(
        val signedIn: Boolean,
        val expired: Boolean,
        val hasToken: Boolean,
        val refreshing: Boolean,
        val busy: Boolean,
        val waiting: Boolean,
        val userCode: String,
        val verificationUri: String,
        val error: String?
    )

    private data class Reply(val code: Int, val body: String)

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rustify-discord").apply { isDaemon = true }
    }
    private val revokeWorker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rustify-discord-revoke").apply { isDaemon = true }
    }
    private var appContext: Context? = null
    private lateinit var prefs: SharedPreferences

    private var poller: ScheduledExecutorService? = null
    private var pollFuture: ScheduledFuture<*>? = null

    @Volatile private var busy = false
    @Volatile private var waiting = false
    @Volatile private var userCode = ""
    @Volatile private var verificationUri = ""
    @Volatile private var lastError: String? = null
    @Volatile private var epoch = 0
    @Volatile private var refreshing = false
    @Volatile private var foreground = false
    @Volatile private var notifyPending = false
    private var lastRefreshAttemptMs = 0L

    // Pending device flow, kept so polling can resume when the app returns to the front.
    private var pendingClientId = ""
    private var pendingDeviceCode = ""
    private var pendingDeadlineMs = 0L
    private var pendingIntervalMs = 5000L
    private var pendingEpoch = -1

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            val ctx = context.applicationContext
            appContext = ctx
            prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    /**
     * In-process access token for a real Social SDK transport adapter only.
     * The value stays in this app's private prefs; never log, copy or send it anywhere.
     */
    internal fun transportAccessToken(): String {
        if (!::prefs.isInitialized) return ""
        val token = prefs.getString("access_token", "").orEmpty()
        val expiresAt = prefs.getLong("expires_at_ms", 0L)
        if (token.isEmpty() || (expiresAt > 0L && System.currentTimeMillis() >= expiresAt)) return ""
        return token
    }

    fun snapshot(): Snapshot {
        if (!::prefs.isInitialized) {
            return Snapshot(false, false, false, false, false, false, "", "", lastError)
        }
        val token = prefs.getString("access_token", "").orEmpty()
        val expiresAt = prefs.getLong("expires_at_ms", 0L)
        val hasToken = token.isNotEmpty()
        val expired = hasToken && expiresAt > 0L && System.currentTimeMillis() >= expiresAt
        return Snapshot(
            signedIn = hasToken && !expired,
            expired = expired,
            hasToken = hasToken,
            refreshing = refreshing,
            busy = busy,
            waiting = waiting,
            userCode = userCode,
            verificationUri = verificationUri,
            error = lastError
        )
    }

    /** MainActivity calls this so device-flow polling never runs hidden or with the screen off. */
    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        var expiredCodeEpoch = -1
        synchronized(lock) {
            if (!value) {
                stopPollerLocked()
            } else if (waiting && pendingDeviceCode.isNotEmpty() && pendingEpoch == epoch) {
                if (System.currentTimeMillis() >= pendingDeadlineMs) {
                    expiredCodeEpoch = epoch
                } else {
                    launchPollerLocked()
                }
            }
        }
        if (expiredCodeEpoch >= 0) {
            fail(expiredCodeEpoch, "The Discord sign-in code expired. Tap Sign in again.")
        }
        // A device-code reply or error that arrived while hidden repaints Settings now.
        if (value && notifyPending) {
            notifyPending = false
            main.post { if (foreground) AppState.notifyChanged() else notifyPending = true }
        }
    }

    /** Starts the device flow and opens the Discord approval page in the phone browser. */
    fun signIn(appId: String) {
        val clientId = appId.trim()
        if (!clientId.matches(Regex("\\d{17,20}"))) {
            lastError = "Enter a 17 to 20 digit Discord Application ID first."
            notifyChanged()
            return
        }
        val myEpoch: Int
        synchronized(lock) {
            stopPollerLocked()
            clearPendingLocked()
            epoch++
            myEpoch = epoch
            busy = true
            waiting = false
            userCode = ""
            verificationUri = ""
            lastError = null
            refreshing = false
        }
        notifyChanged()

        worker.execute {
            try {
                val reply = postForm("/oauth2/device/authorize", mapOf("client_id" to clientId, "scope" to SCOPE))
                val json = runCatching { JSONObject(reply.body) }.getOrNull()
                if (reply.code != 200) {
                    fail(myEpoch, authError(reply, json))
                    return@execute
                }
                val deviceCode = json?.optString("device_code", "").orEmpty()
                val code = json?.optString("user_code", "").orEmpty()
                val verify = json?.optString("verification_uri_complete", "")
                    .orEmpty().ifEmpty { json?.optString("verification_uri", "").orEmpty() }
                    .ifEmpty { DEFAULT_VERIFY }
                    .let { if (it.startsWith("https://")) it else DEFAULT_VERIFY }
                if (deviceCode.isEmpty() || code.isEmpty()) {
                    fail(myEpoch, "Discord did not return a sign-in code. Check the Application ID and try again.")
                    return@execute
                }
                val expiresSecs = (json?.optLong("expires_in", 300L) ?: 300L).coerceIn(30L, 900L)
                val intervalMs = ((json?.optLong("interval", 5L) ?: 5L).coerceIn(1L, 60L)) * 1000L
                synchronized(lock) {
                    if (myEpoch != epoch) return@execute
                    pendingClientId = clientId
                    pendingDeviceCode = deviceCode
                    pendingDeadlineMs = System.currentTimeMillis() + expiresSecs * 1000L
                    pendingIntervalMs = intervalMs
                    pendingEpoch = myEpoch
                    waiting = true
                    userCode = code
                    verificationUri = verify
                    lastError = null
                    if (foreground) launchPollerLocked()
                }
                notifyChanged()
                main.post { if (myEpoch == epoch && foreground) openBrowser(verify, myEpoch) }
            } catch (t: Throwable) {
                fail(myEpoch, "Could not reach Discord. Check your connection and try again.")
            }
        }
    }

    fun cancelSignIn() {
        synchronized(lock) {
            stopPollerLocked()
            clearPendingLocked()
            epoch++
            busy = false
            waiting = false
            userCode = ""
            verificationUri = ""
            lastError = "Sign in cancelled."
        }
        notifyChanged()
    }

    /**
     * Clears the saved token on this phone synchronously, then revokes it at
     * Discord on a separate worker so a slow sign-in request never delays it.
     */
    fun signOut(): Boolean {
        if (!::prefs.isInitialized) return true
        val access: String
        val refresh: String
        val clientId: String
        val cleared: Boolean
        synchronized(lock) {
            access = prefs.getString("access_token", "").orEmpty()
            refresh = prefs.getString("refresh_token", "").orEmpty()
            clientId = prefs.getString("client_id", "").orEmpty()
            stopPollerLocked()
            clearPendingLocked()
            epoch++
            cleared = prefs.edit().clear().commit()
            if (!cleared) prefs.edit().clear().apply()
            busy = false
            waiting = false
            userCode = ""
            verificationUri = ""
            lastError = if (cleared) null else "Could not remove the Discord token from this phone."
            refreshing = false
        }
        notifyChanged()
        val token = refresh.ifEmpty { access }
        if (token.isNotEmpty()) {
            val hint = if (refresh.isNotEmpty()) "refresh_token" else "access_token"
            revokeWorker.execute {
                runCatching {
                    postForm(
                        "/oauth2/token/revoke",
                        mapOf(
                            "token" to token,
                            "token_type_hint" to hint,
                            "client_id" to clientId
                        )
                    )
                }
            }
        }
        return cleared
    }

    /**
     * Renews an expired access token with the saved refresh token, only at
     * discord.com and only when Settings asks for it while visible. Public
     * clients need Public Client enabled on the Discord application.
     */
    fun refreshIfNeeded() {
        if (!::prefs.isInitialized || !foreground) return
        val now = System.currentTimeMillis()
        val refresh = prefs.getString("refresh_token", "").orEmpty()
        val expiresAt = prefs.getLong("expires_at_ms", 0L)
        if (refresh.isEmpty() || expiresAt <= 0L || now < expiresAt) return
        val myEpoch: Int
        val clientId: String
        synchronized(lock) {
            if (refreshing || now - lastRefreshAttemptMs < REFRESH_COOLDOWN_MS) return
            lastRefreshAttemptMs = now
            refreshing = true
            myEpoch = epoch
            clientId = prefs.getString("client_id", "").orEmpty().ifEmpty { DISCORD_DEFAULT_APP_ID }
        }
        notifyChanged()
        worker.execute {
            try {
                val reply = postForm(
                    "/oauth2/token",
                    mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to clientId)
                )
                if (!foreground) {
                    // The app went hidden during the call: drop this reply and renew on return.
                    synchronized(lock) {
                        if (myEpoch == epoch) {
                            refreshing = false
                            lastRefreshAttemptMs = 0L
                        }
                    }
                    return@execute
                }
                val json = runCatching { JSONObject(reply.body) }.getOrNull()
                val access = json?.optString("access_token", "").orEmpty()
                if (reply.code == 200 && access.isNotEmpty()) {
                    val newRefresh = json?.optString("refresh_token", "").orEmpty().ifEmpty { refresh }
                    val expiresIn = (json?.optLong("expires_in", 604800L) ?: 604800L).coerceAtLeast(0L)
                    synchronized(lock) {
                        val saved: Boolean? = if (myEpoch != epoch || !foreground || prefs.getString("refresh_token", "").orEmpty() != refresh) {
                            null
                        } else {
                            prefs.edit()
                                .putString("access_token", access)
                                .putString("refresh_token", newRefresh)
                                .putLong("expires_at_ms", if (expiresIn > 0L) System.currentTimeMillis() + expiresIn * 1000L else 0L)
                                .commit()
                        }
                        if (myEpoch == epoch) {
                            refreshing = false
                            if (saved == true) lastError = null
                            if (saved == false) lastError = "Could not save the refreshed Discord token on this phone."
                            if (saved == null && !foreground) lastRefreshAttemptMs = 0L
                        }
                    }
                } else {
                    val err = json?.optString("error", "").orEmpty()
                    synchronized(lock) {
                        if (myEpoch == epoch) {
                            refreshing = false
                            if (!foreground) {
                                lastRefreshAttemptMs = 0L
                            } else {
                                lastError = if (err == "invalid_grant") {
                                    "Discord sign-in expired. Tap Sign out to remove the token, then Sign in again."
                                } else {
                                    authError(reply, json)
                                }
                            }
                        }
                    }
                }
                notifyChanged()
            } catch (t: Throwable) {
                synchronized(lock) {
                    if (myEpoch == epoch) {
                        refreshing = false
                        if (foreground) {
                            lastError = "Could not reach Discord to refresh sign in. Try again later."
                        } else {
                            lastRefreshAttemptMs = 0L
                        }
                    }
                }
                if (foreground) notifyChanged()
            }
        }
    }

    fun openVerification() {
        val uri = verificationUri.ifEmpty { DEFAULT_VERIFY }
        val ctx = appContext
        if (ctx == null) {
            lastError = "No browser is available. Open discord.com/activate and enter code $userCode."
            notifyChanged()
            return
        }
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            lastError = "No browser is available. Open discord.com/activate and enter code $userCode."
            notifyChanged()
        }
    }

    private fun openBrowser(uri: String, myEpoch: Int) {
        if (myEpoch != epoch) return
        val ctx = appContext ?: return
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            synchronized(lock) {
                if (myEpoch == epoch) {
                    lastError = "No browser is available. Open discord.com/activate on another device and enter code $userCode."
                }
            }
            notifyChanged()
        }
    }

    /** Creates the polling scheduler from the pending device flow. Caller holds lock. */
    private fun launchPollerLocked() {
        stopPollerLocked()
        if (!foreground || !waiting || pendingEpoch != epoch || pendingDeviceCode.isEmpty()) return
        val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "rustify-discord-poll").apply { isDaemon = true }
        }
        poller = scheduler
        scheduleNext(pendingEpoch, scheduler, pendingClientId, pendingDeviceCode, pendingDeadlineMs, pendingIntervalMs)
    }

    private fun scheduleNext(myEpoch: Int, scheduler: ScheduledExecutorService, clientId: String, deviceCode: String, deadline: Long, intervalMs: Long) {
        if (myEpoch != epoch || !foreground) return
        pollFuture = scheduler.schedule({
            if (myEpoch == epoch && foreground) pollOnce(myEpoch, scheduler, clientId, deviceCode, deadline, intervalMs)
        }, intervalMs, TimeUnit.MILLISECONDS)
    }

    private fun pollOnce(myEpoch: Int, scheduler: ScheduledExecutorService, clientId: String, deviceCode: String, deadline: Long, intervalMs: Long) {
        if (myEpoch != epoch) return
        if (System.currentTimeMillis() >= deadline) {
            fail(myEpoch, "The Discord sign-in code expired. Tap Sign in again.")
            return
        }
        try {
            val reply = postForm(
                "/oauth2/token",
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to deviceCode,
                    "client_id" to clientId
                )
            )
            val json = runCatching { JSONObject(reply.body) }.getOrNull()
            val access = json?.optString("access_token", "").orEmpty()
            if (!foreground) return
            if (reply.code == 200 && access.isNotEmpty()) {
                val refresh = json?.optString("refresh_token", "").orEmpty()
                val expiresIn = (json?.optLong("expires_in", 604800L) ?: 604800L).coerceAtLeast(0L)
                val handled = synchronized(lock) {
                    if (myEpoch != epoch || !foreground) {
                        false
                    } else {
                        val ok = prefs.edit()
                            .putString("access_token", access)
                            .putString("refresh_token", refresh)
                            .putLong("expires_at_ms", if (expiresIn > 0L) System.currentTimeMillis() + expiresIn * 1000L else 0L)
                            .putString("client_id", clientId)
                            .commit()
                        stopPollerLocked()
                        clearPendingLocked()
                        epoch++
                        busy = false
                        waiting = false
                        userCode = ""
                        verificationUri = ""
                        lastError = if (ok) null else "Could not save the Discord token on this phone."
                        true
                    }
                }
                if (handled) notifyChanged()
                return
            }
            val err = json?.optString("error", "").orEmpty()
            when (err) {
                "authorization_pending" -> scheduleNext(myEpoch, scheduler, clientId, deviceCode, deadline, intervalMs)
                "slow_down" -> scheduleNext(myEpoch, scheduler, clientId, deviceCode, deadline, intervalMs + 5000L)
                "access_denied" -> fail(myEpoch, "Sign in was cancelled in Discord.")
                "expired_token" -> fail(myEpoch, "The Discord sign-in code expired. Tap Sign in again.")
                else -> fail(myEpoch, authError(reply, json))
            }
        } catch (t: Throwable) {
            // A short network drop does not end the sign-in; try again until the code expires.
            if (myEpoch == epoch && foreground) scheduleNext(myEpoch, scheduler, clientId, deviceCode, deadline, intervalMs)
        }
    }

    private fun fail(myEpoch: Int, message: String) {
        var applied = false
        synchronized(lock) {
            if (myEpoch == epoch) {
                stopPollerLocked()
                clearPendingLocked()
                epoch++
                busy = false
                waiting = false
                userCode = ""
                verificationUri = ""
                lastError = message
                applied = true
            }
        }
        if (applied) notifyChanged()
    }

    private fun stopPollerLocked() {
        runCatching { pollFuture?.cancel(false) }
        pollFuture = null
        runCatching { poller?.shutdownNow() }
        poller = null
    }

    private fun clearPendingLocked() {
        pendingClientId = ""
        pendingDeviceCode = ""
        pendingDeadlineMs = 0L
        pendingIntervalMs = 5000L
        pendingEpoch = -1
    }

    private fun notifyChanged() {
        // Hidden/screen-off state changes never repaint a background UI; the next resume does.
        if (!foreground) {
            notifyPending = true
            return
        }
        main.post {
            if (foreground) AppState.notifyChanged() else notifyPending = true
        }
    }

    /** Turns a Discord error reply into a clear message without ever including a token. */
    private fun authError(reply: Reply, json: JSONObject?): String {
        val err = json?.optString("error", "").orEmpty()
        val desc = json?.optString("error_description", "").orEmpty()
        val msg = json?.optString("message", "").orEmpty()
        val code = json?.optInt("code", 0) ?: 0
        return when {
            reply.code == 401 || err == "invalid_client" || code == 50023 || msg.contains("Invalid client id", ignoreCase = true) ->
                "Discord rejected this Application ID (Invalid client id). In the Discord Developer Portal open your app, then: 1) OAuth2 → turn on Public Client. 2) Discord Social SDK → Getting Started → submit the form and wait until it is enabled. 3) General Information → copy the Application ID into the box above."
            err == "invalid_scope" ->
                "Discord rejected the sign-in scopes. In the Discord Developer Portal open your app, then: 1) Discord Social SDK → Getting Started → submit the form and wait until it is enabled. 2) OAuth2 → turn on Public Client. Then tap Sign in again."
            desc.isNotEmpty() -> "Discord sign-in failed: $desc"
            msg.isNotEmpty() -> "Discord sign-in failed: $msg"
            else -> "Discord sign-in failed (HTTP ${reply.code}). In the Discord Developer Portal check: Discord Social SDK → Getting Started form submitted, OAuth2 → Public Client on, and the Application ID copied from General Information."
        }
    }

    private fun postForm(path: String, fields: Map<String, String>): Reply {
        val body = fields.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val conn = (URL(API + path).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(body.size)
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val text = readBody(if (code in 200..299) conn.inputStream else conn.errorStream)
            Reply(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun readBody(stream: InputStream?): String {
        if (stream == null) return ""
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                val keep = minOf(n, 65536 - total)
                if (keep > 0) out.write(buf, 0, keep)
                total += n
                if (total >= 65536) break
            }
            out.toString("UTF-8")
        }
    }
}
