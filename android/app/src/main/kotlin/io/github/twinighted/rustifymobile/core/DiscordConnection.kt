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
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Optional Discord sign-in with the OAuth2 authorization-code flow and PKCE.
 *
 * Public client only: no client secret is ever embedded or sent. The app opens
 * Discord's authorization page in the phone browser with scopes
 * `openid sdk.social_layer_presence` and redirect URI
 * `rustifymobile://authorize/callback`. That scope set is Discord's documented
 * minimum for Rich Presence and includes `identify` and `gateway.connect`, which
 * the gateway accepts with a `Bearer ` token. After Discord redirects back, the
 * one-time code is exchanged for an access token and a refresh token on a
 * background worker. That redirect URI must be registered in the Discord
 * Developer Portal under OAuth2 -> Redirects for the Application ID in use.
 * A legacy token that lacks the gateway presence scope is removed at startup so
 * the user can sign in again and Diagnostics shows token stored No.
 *
 * Tokens live only in this app's private SharedPreferences on this phone, are
 * sent only to discord.com endpoints and the Discord gateway, and are never
 * logged or shown in diagnostics. The token is refreshed near expiry and once
 * after a gateway token rejection. Without a token the rest of the app works
 * normally; Rich Presence stays off and Settings says Discord sign-in is needed.
 */
object DiscordConnection {
    private const val AUTH_ENDPOINT = "https://discord.com/oauth2/authorize"
    private const val TOKEN_ENDPOINT = "https://discord.com/api/oauth2/token"
    private const val REVOKE_ENDPOINT = "https://discord.com/api/oauth2/token/revoke"
    private const val PREFS = "rustify_discord"
    private const val SCOPE = "openid sdk.social_layer_presence"
    private const val REFRESH_MARGIN_MS = 5 * 60_000L
    private const val REFRESH_COOLDOWN_MS = 30_000L
    private const val PENDING_TTL_MS = 10 * 60_000L

    const val REDIRECT_SCHEME = "rustifymobile"
    const val REDIRECT_HOST = "authorize"
    const val REDIRECT_PATH = "/callback"
    const val REDIRECT_URI = "$REDIRECT_SCHEME://$REDIRECT_HOST$REDIRECT_PATH"

    data class Snapshot(
        val signedIn: Boolean,
        val expired: Boolean,
        val hasToken: Boolean,
        val refreshing: Boolean,
        val busy: Boolean,
        val waiting: Boolean,
        val userCode: String,
        val verificationUri: String,
        val error: String?,
        val scopes: String = "",
        val lastRefreshedAtMs: Long = 0L,
        val signedInAtMs: Long = 0L,
        val expiresAtMs: Long = 0L,
        val redirectUri: String = REDIRECT_URI,
        val signInAttempt: String = ""
    )

    private data class Reply(val code: Int, val body: String)

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rustify-discord-auth").apply { isDaemon = true }
    }
    private val revokeWorker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rustify-discord-revoke").apply { isDaemon = true }
    }
    private val random = SecureRandom()
    private var appContext: Context? = null
    private lateinit var prefs: SharedPreferences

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

    private var pendingClientId = ""
    private var pendingState = ""
    private var pendingVerifier = ""
    private var pendingStartedAt = 0L

    /** Called on the main thread after a successful sign-in, refresh or sign-out. Never carries a token in logs. */
    @Volatile
    var onTokenChanged: ((String) -> Unit)? = null

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            val ctx = context.applicationContext
            appContext = ctx
            prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            discardLegacyTokenWithoutGatewayScope()
        }
    }

    /**
     * Older builds saved tokens without Discord's gateway presence scope (for example a
     * device-flow token or an identify-only token). Those tokens cannot authenticate the
     * gateway and block the Sign in button, so remove one once at startup. A token without
     * a recorded scope is also treated as legacy.
     */
    private fun discardLegacyTokenWithoutGatewayScope() {
        val token = prefs.getString("access_token", "").orEmpty().trim()
        if (token.isEmpty()) return
        val scopes = prefs.getString("scopes", "").orEmpty()
        val list = scopes.split(' ', ',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val hasGatewayScope = list.any {
            it == "sdk.social_layer_presence" || it == "sdk.social_layer" || it == "gateway.connect"
        }
        if (hasGatewayScope) return
        prefs.edit()
            .remove("access_token")
            .remove("refresh_token")
            .remove("scopes")
            .remove("expires_at_ms")
            .remove("signed_in_at_ms")
            .remove("last_refreshed_ms")
            .remove("redirect_uri")
            .remove("client_id")
            .commit()
        recordAttempt("old token without gateway presence scope removed; sign in again")
    }

    /** Saves a plain-language stage for the last Discord sign-in attempt. Never includes a token. */
    private fun recordAttempt(stage: String) {
        SpyLogger.event("DISCORD_AUTH", "attempt=${stage.take(240)}")
        if (!::prefs.isInitialized) return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val text = "$stamp · " + stage.trim().take(200)
        prefs.edit().putString("last_signin_attempt", text).apply()
        notifyChanged()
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
            error = lastError,
            scopes = prefs.getString("scopes", "").orEmpty(),
            lastRefreshedAtMs = prefs.getLong("last_refreshed_ms", 0L),
            signedInAtMs = prefs.getLong("signed_in_at_ms", 0L),
            expiresAtMs = expiresAt,
            redirectUri = REDIRECT_URI,
            signInAttempt = prefs.getString("last_signin_attempt", "").orEmpty()
        )
    }

    /**
     * Returns the saved access token only while it is valid enough to use.
     * When the token is near expiry, a background refresh starts. Never blocks.
     */
    fun currentAccessToken(): String {
        if (!::prefs.isInitialized) return ""
        val token = prefs.getString("access_token", "").orEmpty().trim()
        if (token.isEmpty()) return ""
        val expiresAt = prefs.getLong("expires_at_ms", 0L)
        if (expiresAt > 0L) {
            val now = System.currentTimeMillis()
            if (now >= expiresAt - REFRESH_MARGIN_MS) {
                SpyLogger.event("DISCORD_AUTH", "token_near_expiry expiresInMs=${expiresAt - now}")
                requestRefresh(rejectedToken = null, callback = null)
                if (now >= expiresAt) return ""
            }
        }
        return token
    }

    /** MainActivity calls this so hidden UI updates wait until the app returns to the front. */
    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        if (value && notifyPending) {
            notifyPending = false
            main.post { if (foreground) AppState.notifyChanged() else notifyPending = true }
        }
    }

    /** Starts authorization-code sign-in with PKCE and opens Discord's page in the phone browser. */
    fun signIn(appId: String) {
        if (!::prefs.isInitialized) {
            lastError = "Discord sign-in is not ready yet. Try again."
            SpyLogger.error("DISCORD_AUTH", "signin_not_ready")
            recordAttempt("not started: Discord sign-in is not ready yet")
            notifyChanged()
            return
        }
        val clientId = appId.trim()
        if (!clientId.matches(Regex("\\d{17,20}"))) {
            lastError = "Enter a 17 to 20 digit Discord Application ID first."
            SpyLogger.warn("DISCORD_AUTH", "signin_invalid_app_id")
            recordAttempt("not started: invalid Discord Application ID")
            notifyChanged()
            return
        }
        val state = randomUrlSafe(32)
        val verifier = randomUrlSafe(64)
        val challenge = sha256Base64Url(verifier)
        val uri = Uri.parse(AUTH_ENDPOINT).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
        val myEpoch: Int
        synchronized(lock) {
            epoch++
            myEpoch = epoch
            pendingClientId = clientId
            pendingState = state
            pendingVerifier = verifier
            pendingStartedAt = System.currentTimeMillis()
            busy = true
            waiting = true
            userCode = ""
            verificationUri = uri.toString()
            savePendingLocked()
            lastError = null
        }
        recordAttempt("started; opened browser with scope $SCOPE")
        notifyChanged()
        openBrowser(uri.toString(), myEpoch)
    }

    fun cancelSignIn() {
        synchronized(lock) {
            clearPendingLocked()
            epoch++
            busy = false
            waiting = false
            userCode = ""
            verificationUri = ""
            lastError = "Sign in cancelled."
        }
        recordAttempt("cancelled by user")
        notifyChanged()
    }

    /**
     * Handles the browser redirect for the fixed Discord redirect URI. Parsing is
     * quick and the token exchange runs on the auth worker, never on the UI thread.
     * Returns true when this URI belongs to Discord sign-in.
     */
    fun handleRedirect(uri: Uri): Boolean {
        if (uri.scheme != REDIRECT_SCHEME || uri.host != REDIRECT_HOST || uri.path != REDIRECT_PATH) {
            return false
        }
        if (!::prefs.isInitialized) return true
        var code = ""
        var exchangeClient = ""
        var exchangeVerifier = ""
        var myEpoch = -1
        var changed = false
        var outcome = ""
        synchronized(lock) {
            if (!busy || !waiting || pendingState.isEmpty()) restorePendingLocked()
            if (busy && !waiting && pendingState.isEmpty()) {
                // A code exchange for this sign-in is already running; ignore a duplicate redirect.
                outcome = ""
            } else if (!busy || !waiting || pendingState.isEmpty()) {
                lastError = "Discord sign-in expired or was cancelled. Tap Sign in and try again."
                outcome = "returned from browser; no pending sign-in (expired or cancelled)"
                changed = true
            } else {
                val returnedState = uri.getQueryParameter("state").orEmpty()
                val error = uri.getQueryParameter("error")
                val description = uri.getQueryParameter("error_description")
                if (returnedState != pendingState) {
                    clearPendingLocked()
                    epoch++
                    busy = false
                    waiting = false
                    verificationUri = ""
                    lastError = "Discord sign-in state did not match. Tap Sign in and try again."
                    outcome = "returned from browser; state mismatch"
                    changed = true
                } else if (!error.isNullOrBlank()) {
                    clearPendingLocked()
                    epoch++
                    busy = false
                    waiting = false
                    verificationUri = ""
                    lastError = if (error == "access_denied") {
                        "Sign in was cancelled in Discord."
                    } else {
                        "Discord sign-in failed: ${description?.takeIf { it.isNotBlank() } ?: error}"
                    }
                    outcome = "returned from browser; Discord error: ${description?.takeIf { it.isNotBlank() } ?: error}"
                    changed = true
                } else {
                    code = uri.getQueryParameter("code").orEmpty()
                    if (code.isBlank()) {
                        clearPendingLocked()
                        epoch++
                        busy = false
                        waiting = false
                        verificationUri = ""
                        lastError = "Discord did not return a sign-in code. Tap Sign in and try again."
                        outcome = "returned from browser; no code in redirect"
                        changed = true
                    } else {
                        exchangeClient = pendingClientId
                        exchangeVerifier = pendingVerifier
                        myEpoch = epoch
                        clearPendingLocked()
                        waiting = false
                        verificationUri = ""
                        lastError = null
                        outcome = "returned from browser; code received; exchanging token"
                        changed = true
                    }
                }
            }
        }
        if (outcome.isNotEmpty()) recordAttempt(outcome)
        if (myEpoch >= 0) {
            notifyChanged()
            worker.execute { completeAuthorization(myEpoch, exchangeClient, exchangeVerifier, code) }
        } else if (changed) {
            notifyChanged()
        }
        return true
    }

    /**
     * Clears the saved token on this phone synchronously, then revokes it at
     * Discord on a separate worker so a slow request never delays the UI.
     */
    fun signOut(): Boolean {
        SpyLogger.event("DISCORD_AUTH", "signout")
        if (!::prefs.isInitialized) return true
        val access: String
        val refresh: String
        val clientId: String
        val cleared: Boolean
        synchronized(lock) {
            access = prefs.getString("access_token", "").orEmpty()
            refresh = prefs.getString("refresh_token", "").orEmpty()
            clientId = prefs.getString("client_id", "").orEmpty()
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
        recordAttempt(if (cleared) "signed out; token and scopes cleared" else "sign out failed; token not cleared")
        notifyChanged()
        main.post { onTokenChanged?.invoke("") }
        val token = refresh.ifEmpty { access }
        if (token.isNotEmpty()) {
            val hint = if (refresh.isNotEmpty()) "refresh_token" else "access_token"
            revokeWorker.execute {
                runCatching {
                    postForm(
                        REVOKE_ENDPOINT,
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

    /** Renews an expired or near-expiry access token with the saved refresh token. Never blocks. */
    fun refreshIfNeeded() {
        if (!::prefs.isInitialized) return
        val refresh = prefs.getString("refresh_token", "").orEmpty()
        val token = prefs.getString("access_token", "").orEmpty()
        val expiresAt = prefs.getLong("expires_at_ms", 0L)
        if (token.isEmpty() || refresh.isEmpty() || expiresAt <= 0L) return
        if (System.currentTimeMillis() < expiresAt - REFRESH_MARGIN_MS) return
        requestRefresh(rejectedToken = null, callback = null)
    }

    /**
     * After a gateway token rejection (close codes 4004, 4009 or 4014), refresh
     * once and call back on the main thread with the new token, or "" on failure.
     */
    fun refreshAfterUnauthorized(rejectedToken: String, callback: (String) -> Unit) {
        requestRefresh(rejectedToken = rejectedToken.trim(), callback = callback)
    }

    fun openVerification() {
        val uri = verificationUri.ifEmpty { AUTH_ENDPOINT }
        val ctx = appContext
        if (ctx == null) {
            lastError = "No browser is available. Open Discord sign-in from Settings."
            recordAttempt("browser not opened; no browser available")
            notifyChanged()
            return
        }
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            lastError = "No browser is available. Open Discord sign-in from Settings."
            recordAttempt("browser not opened; could not start browser")
            notifyChanged()
        }
    }

    private fun completeAuthorization(myEpoch: Int, clientId: String, verifier: String, code: String) {
        if (myEpoch != epoch) return
        SpyLogger.event("DISCORD_AUTH", "token_exchange_start epoch=$myEpoch")
        try {
            val reply = postForm(
                TOKEN_ENDPOINT,
                mapOf(
                    "client_id" to clientId,
                    "grant_type" to "authorization_code",
                    "code" to code,
                    "redirect_uri" to REDIRECT_URI,
                    "code_verifier" to verifier
                )
            )
            SpyLogger.event("DISCORD_AUTH", "token_exchange_reply http=${reply.code} bodyLen=${reply.body.length}")
            val json = runCatching { JSONObject(reply.body) }.getOrNull()
            val access = json?.optString("access_token", "").orEmpty()
            val refresh = json?.optString("refresh_token", "").orEmpty()
            val scope = json?.optString("scope", "").orEmpty().ifEmpty { SCOPE }
            val expiresIn = json?.optLong("expires_in", 0L) ?: 0L
            if (reply.code in 200..299 && access.isNotEmpty()) {
                val now = System.currentTimeMillis()
                var saved = false
                synchronized(lock) {
                    if (myEpoch == epoch) {
                        saved = prefs.edit()
                            .putString("access_token", access)
                            .putString("refresh_token", refresh)
                            .putString("scopes", scope)
                            .putString("client_id", clientId)
                            .putLong("expires_at_ms", if (expiresIn > 0L) now + expiresIn * 1000L else 0L)
                            .putLong("signed_in_at_ms", now)
                            .putLong("last_refreshed_ms", 0L)
                            .putString("redirect_uri", REDIRECT_URI)
                            .commit()
                        if (myEpoch == epoch) {
                            busy = false
                            waiting = false
                            userCode = ""
                            verificationUri = ""
                            lastError = if (saved) null else "Could not save the Discord token on this phone."
                        }
                    }
                }
                if (myEpoch == epoch) {
                    recordAttempt(
                        if (saved) "token exchange HTTP ${reply.code}; saved with scope $scope"
                        else "token exchange HTTP ${reply.code}; token received but could not be saved"
                    )
                }
                SpyLogger.event("DISCORD_AUTH", "token_exchange_result saved=$saved scope=\"${scope.take(120)}\" expiresIn=${expiresIn}")
                if (saved) {
                    notifyChanged()
                    main.post { onTokenChanged?.invoke(access) }
                } else {
                    notifyChanged()
                }
            } else if (myEpoch == epoch) {
                val message = authError(reply, json)
                fail(myEpoch, message, "token exchange HTTP ${reply.code}; $message")
            }
        } catch (t: Throwable) {
            SpyLogger.error("DISCORD_AUTH", "token_exchange_failed epoch=$myEpoch", t)
            fail(
                myEpoch,
                "Could not reach Discord to finish sign in. Check your connection and try again.",
                "token exchange failed; could not reach Discord"
            )
        }
    }

    private fun requestRefresh(rejectedToken: String?, callback: ((String) -> Unit)?) {
        if (!::prefs.isInitialized) {
            main.post { callback?.invoke("") }
            return
        }
        val now = System.currentTimeMillis()
        val access = prefs.getString("access_token", "").orEmpty().trim()
        val refresh = prefs.getString("refresh_token", "").orEmpty().trim()
        if (access.isEmpty() || refresh.isEmpty()) {
            if (rejectedToken != null) {
                lastError = "Discord sign-in expired. Tap Sign out to remove the token, then Sign in again."
                notifyChanged()
            }
            main.post { callback?.invoke("") }
            return
        }
        val startEpoch: Int
        synchronized(lock) {
            val expiresAt = prefs.getLong("expires_at_ms", 0L)
            val nearExpiry = expiresAt > 0L && now >= expiresAt - REFRESH_MARGIN_MS
            if (rejectedToken == null && !nearExpiry) return
            if (rejectedToken == null && now - lastRefreshAttemptMs < REFRESH_COOLDOWN_MS) return
            if (refreshing && rejectedToken == null) return
            refreshing = true
            lastRefreshAttemptMs = now
            startEpoch = epoch
        }
        SpyLogger.event("DISCORD_AUTH", "refresh_start rejected=${rejectedToken != null} epoch=$startEpoch")
        notifyChanged()
        worker.execute {
            var result = ""
            try {
                val clientId = prefs.getString("client_id", "").orEmpty().ifEmpty { DISCORD_DEFAULT_APP_ID }
                val accessNow = prefs.getString("access_token", "").orEmpty().trim()
                val refreshNow = prefs.getString("refresh_token", "").orEmpty().trim()
                val expiresNow = prefs.getLong("expires_at_ms", 0L)
                val t = System.currentTimeMillis()
                val currentValid = accessNow.isNotEmpty() && (expiresNow <= 0L || t < expiresNow)
                val currentFresh = accessNow.isNotEmpty() && (expiresNow <= 0L || t < expiresNow - REFRESH_MARGIN_MS)
                if (rejectedToken != null && currentValid && accessNow != rejectedToken) {
                    // Another request already refreshed after this token was rejected.
                    result = accessNow
                } else if (rejectedToken == null && currentFresh) {
                    result = accessNow
                } else if (refreshNow.isEmpty()) {
                    synchronized(lock) {
                        lastError = "Discord sign-in expired. Tap Sign out to remove the token, then Sign in again."
                        refreshing = false
                    }
                    notifyChanged()
                } else {
                    val reply = postForm(
                        TOKEN_ENDPOINT,
                        mapOf(
                            "client_id" to clientId,
                            "grant_type" to "refresh_token",
                            "refresh_token" to refreshNow
                        )
                    )
                    val json = runCatching { JSONObject(reply.body) }.getOrNull()
                    val newAccess = json?.optString("access_token", "").orEmpty()
                    if (reply.code in 200..299 && newAccess.isNotEmpty()) {
                        val newRefresh = json?.optString("refresh_token", "").orEmpty().ifEmpty { refreshNow }
                        val scope = json?.optString("scope", "").orEmpty()
                            .ifEmpty { prefs.getString("scopes", "").orEmpty().ifEmpty { SCOPE } }
                        val expiresIn = json?.optLong("expires_in", 0L) ?: 0L
                        val savedAt = System.currentTimeMillis()
                        // A sign-out, new sign-in or cancel while the request was in flight increments epoch
                        // and must win: never write old tokens back after the user signed out.
                        val ok = synchronized(lock) {
                            if (startEpoch != epoch || prefs.getString("access_token", "").orEmpty().trim().isEmpty()) {
                                refreshing = false
                                lastError = null
                                false
                            } else {
                                val saved = prefs.edit()
                                    .putString("access_token", newAccess)
                                    .putString("refresh_token", newRefresh)
                                    .putString("scopes", scope)
                                    .putLong("expires_at_ms", if (expiresIn > 0L) savedAt + expiresIn * 1000L else 0L)
                                    .putLong("last_refreshed_ms", savedAt)
                                    .commit()
                                refreshing = false
                                lastError = if (saved) null else "Could not save the refreshed Discord token on this phone."
                                saved
                            }
                        }
                        if (ok) {
                            result = newAccess
                            SpyLogger.event("DISCORD_AUTH", "refresh_ok epoch=$startEpoch expiresIn=$expiresIn")
                            if (rejectedToken == null) main.post { onTokenChanged?.invoke(newAccess) }
                        } else {
                            SpyLogger.warn("DISCORD_AUTH", "refresh_not_saved epoch=$startEpoch currentEpoch=$epoch")
                            if (startEpoch != epoch) {
                                result = ""
                            }
                        }
                        notifyChanged()
                        if (!ok) notifyRefreshFailedIfExpired(rejectedToken, startEpoch)
                    } else {
                        val err = json?.optString("error", "").orEmpty()
                        SpyLogger.warn("DISCORD_AUTH", "refresh_http_error http=${reply.code} error=${err.take(80)} epoch=$startEpoch")
                        synchronized(lock) {
                            refreshing = false
                            lastError = if (err == "invalid_grant") {
                                "Discord sign-in expired. Tap Sign out to remove the token, then Sign in again."
                            } else {
                                authError(reply, json)
                            }
                        }
                        notifyChanged()
                        notifyRefreshFailedIfExpired(rejectedToken, startEpoch)
                    }
                }
            } catch (t: Throwable) {
                SpyLogger.error("DISCORD_AUTH", "refresh_failed epoch=$startEpoch", t)
                synchronized(lock) {
                    refreshing = false
                    lastError = "Could not reach Discord to refresh sign in. Check your connection and try again."
                }
                notifyChanged()
                result = ""
                notifyRefreshFailedIfExpired(rejectedToken, startEpoch)
            } finally {
                synchronized(lock) { refreshing = false }
            }
            if (callback != null) main.post { callback(result) }
        }
    }

    /**
     * Stops the gateway only when a failed automatic refresh leaves no usable
     * token. A token that is still valid for the remaining margin keeps the
     * session alive until expiry or gateway rejection.
     */
    private fun notifyRefreshFailedIfExpired(rejectedToken: String?, startEpoch: Int) {
        if (rejectedToken != null || startEpoch != epoch) return
        val tokenStillValid = startEpoch == epoch && prefs.getString("access_token", "").orEmpty().isNotEmpty() &&
            (prefs.getLong("expires_at_ms", 0L) <= 0L || System.currentTimeMillis() < prefs.getLong("expires_at_ms", 0L))
        if (!tokenStillValid) main.post { onTokenChanged?.invoke("") }
    }

    private fun openBrowser(uri: String, myEpoch: Int) {
        main.post {
            if (myEpoch != epoch) return@post
            val ctx = appContext
            if (ctx == null) {
                fail(
                    myEpoch,
                    "No browser is available. Open Discord sign-in from Settings.",
                    "browser not opened; no browser available"
                )
                return@post
            }
            runCatching {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                fail(
                    myEpoch,
                    "No browser is available. Open Discord sign-in from Settings.",
                    "browser not opened; could not start browser"
                )
            }
        }
    }

    private fun fail(myEpoch: Int, message: String, attempt: String? = null) {
        var applied = false
        synchronized(lock) {
            if (myEpoch == epoch) {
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
        if (applied) {
            recordAttempt(attempt ?: "failed: $message")
            notifyChanged()
        }
    }

    private fun clearPendingLocked() {
        pendingClientId = ""
        pendingState = ""
        pendingVerifier = ""
        pendingStartedAt = 0L
        if (::prefs.isInitialized) {
            prefs.edit().remove("pending_client_id").remove("pending_state")
                .remove("pending_verifier").remove("pending_at_ms").remove("pending_uri").apply()
        }
    }

    /** Saves the PKCE pending flow briefly so a browser redirect can finish after process death. */
    private fun savePendingLocked() {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putString("pending_client_id", pendingClientId)
            .putString("pending_state", pendingState)
            .putString("pending_verifier", pendingVerifier)
            .putLong("pending_at_ms", pendingStartedAt)
            .putString("pending_uri", verificationUri)
            .commit()
    }

    private fun restorePendingLocked() {
        if (!::prefs.isInitialized) return
        val savedState = prefs.getString("pending_state", "").orEmpty()
        val savedVerifier = prefs.getString("pending_verifier", "").orEmpty()
        val savedClient = prefs.getString("pending_client_id", "").orEmpty()
        val savedAt = prefs.getLong("pending_at_ms", 0L)
        val now = System.currentTimeMillis()
        if (savedState.isEmpty() || savedVerifier.isEmpty() || savedClient.isEmpty() || savedAt <= 0L || now - savedAt > PENDING_TTL_MS) {
            clearPendingLocked()
            return
        }
        pendingClientId = savedClient
        pendingState = savedState
        pendingVerifier = savedVerifier
        pendingStartedAt = savedAt
        verificationUri = prefs.getString("pending_uri", "").orEmpty()
        busy = true
        waiting = true
        lastError = null
    }

    private fun notifyChanged() {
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
            reply.code == 401 || err == "invalid_client" || code == 50023 ||
                msg.contains("Invalid client id", ignoreCase = true) ->
                "Discord rejected this Application ID. In the Discord Developer Portal open your app, then: 1) OAuth2 → Public Client on. 2) OAuth2 → Redirects → add $REDIRECT_URI exactly. 3) General Information → copy the Application ID into the box above."
            err == "invalid_grant" ->
                "Discord rejected the sign-in code or redirect. Check that $REDIRECT_URI is registered under OAuth2 → Redirects for this Application ID, then tap Sign in again."
            err == "invalid_scope" ->
                "Discord rejected the sign-in scopes $SCOPE. Check the Application ID and tap Sign in again."
            desc.isNotEmpty() -> "Discord sign-in failed: $desc"
            msg.isNotEmpty() -> "Discord sign-in failed: $msg"
            else -> "Discord sign-in failed (HTTP ${reply.code}). Check OAuth2 → Public Client on and Redirect URI $REDIRECT_URI in the Discord Developer Portal."
        }
    }

    private fun randomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sha256Base64Url(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun postForm(url: String, fields: Map<String, String>): Reply {
        val t0 = System.currentTimeMillis()
        val body = fields.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "RustifyMobile/0.2.9")
            setFixedLengthStreamingMode(body.size)
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val text = readBody(if (code in 200..299) conn.inputStream else conn.errorStream)
            val ms = System.currentTimeMillis() - t0
            SpyLogger.event("NET", "discord_post url=$url http=$code ms=$ms bytes=${body.size}")
            if (ms >= 1200L) SpyLogger.slow("net", "discordPost", ms, "url=$url http=$code")
            Reply(code, text)
        } catch (t: Throwable) {
            SpyLogger.error("NET", "discord_post_failed url=$url ms=${System.currentTimeMillis() - t0}", t)
            throw t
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
