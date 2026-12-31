package io.github.twinighted.rustifymobile.core

import android.util.Log
import org.json.JSONObject

/**
 * JNI bridge to the Rust core (rust/src/lib.rs). Every call returns JSON text and
 * never throws: failures come back as {"ok":false,"error":"..."}.
 */
object Native {
    private const val TAG = "RustifyNative"

    @Volatile
    private var loaded = false

    @Volatile
    var loadError: String? = null
        private set

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            try {
                System.loadLibrary("rustify_core")
                loaded = true
            } catch (t: Throwable) {
                loadError = t.message ?: t.javaClass.simpleName
                Log.e(TAG, "Rust core failed to load", t)
            }
        }
        return loaded
    }

    @JvmStatic
    external fun nativeVersion(): String

    @JvmStatic
    external fun nativeInit(files: String, cache: String, external: String, device: String): String

    @JvmStatic
    external fun nativeHeartbeat()

    @JvmStatic
    external fun nativeSetForeground(foreground: Boolean)

    @JvmStatic
    external fun nativeWriteCrash(text: String): String

    @JvmStatic
    external fun nativeReadCrash(): String

    @JvmStatic
    external fun nativeClearCrash(): String

    @JvmStatic
    external fun nativeReadWatchdog(): String

    @JvmStatic
    external fun nativeClearWatchdog(): String

    @JvmStatic
    external fun nativeSettingsGet(): String

    @JvmStatic
    external fun nativeSettingsSet(patch: String): String

    @JvmStatic
    external fun nativeSetTokens(clientId: String, access: String, refresh: String, expiresAtMs: Long): String

    @JvmStatic
    external fun nativeClearTokens(): String

    @JvmStatic
    external fun nativeTokenStatus(): String

    @JvmStatic
    external fun nativePausePlayback(): String

    @JvmStatic
    external fun nativeCreateAuthUrl(clientId: String, redirectUri: String): String

    @JvmStatic
    external fun nativeCompleteLogin(code: String, state: String): String

    @JvmStatic
    external fun nativeApi(method: String, path: String, body: String): String

    @JvmStatic
    external fun nativeLyrics(artist: String, title: String, album: String, durationMs: Long): String

    @JvmStatic
    external fun nativeSmartShuffle(itemsJson: String): String
}

data class ApiResult(
    val ok: Boolean,
    val status: Int,
    val data: Any?,
    val error: String?
) {
    fun asObject(): JSONObject? = data as? JSONObject
}

/** Safe wrappers around the native calls. No wrapper throws. */
object Core {
    private fun call(block: () -> String): JSONObject {
        if (!Native.ensureLoaded()) {
            return JSONObject().put("ok", false).put("error", Native.loadError ?: "Rust core is not loaded")
        }
        return try {
            JSONObject(block())
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", t.message ?: "Native call failed")
        }
    }

    fun version(): String {
        if (!Native.ensureLoaded()) return "?"
        return runCatching { Native.nativeVersion() }.getOrDefault("?")
    }

    fun init(files: String, cache: String, external: String, device: String): JSONObject =
        call { Native.nativeInit(files, cache, external, device) }

    fun heartbeat() {
        if (Native.ensureLoaded()) runCatching { Native.nativeHeartbeat() }
    }

    fun setForeground(foreground: Boolean) {
        if (Native.ensureLoaded()) runCatching { Native.nativeSetForeground(foreground) }
    }

    fun writeCrash(text: String): JSONObject = call { Native.nativeWriteCrash(text) }

    fun readCrash(): String {
        if (!Native.ensureLoaded()) return ""
        return runCatching { Native.nativeReadCrash() }.getOrDefault("")
    }

    fun clearCrash() {
        call { Native.nativeClearCrash() }
    }

    fun readWatchdog(): String {
        if (!Native.ensureLoaded()) return ""
        return runCatching { Native.nativeReadWatchdog() }.getOrDefault("")
    }

    fun clearWatchdog() {
        call { Native.nativeClearWatchdog() }
    }

    fun settingsGet(): JSONObject = call { Native.nativeSettingsGet() }

    fun settingsSet(patch: JSONObject): JSONObject = call { Native.nativeSettingsSet(patch.toString()) }

    fun setTokens(clientId: String, access: String, refresh: String, expiresAtMs: Long) {
        call { Native.nativeSetTokens(clientId, access, refresh, expiresAtMs) }
    }

    fun clearTokens() {
        call { Native.nativeClearTokens() }
    }

    fun tokenStatus(): JSONObject = call { Native.nativeTokenStatus() }

    fun pausePlayback(): JSONObject = call { Native.nativePausePlayback() }




    fun createAuthUrl(clientId: String, redirectUri: String): JSONObject =
        call { Native.nativeCreateAuthUrl(clientId, redirectUri) }

    fun completeLogin(code: String, state: String): JSONObject =
        call { Native.nativeCompleteLogin(code, state) }

    fun api(method: String, path: String, body: String = ""): ApiResult {
        val res = call { Native.nativeApi(method, path, body) }
        return ApiResult(
            ok = res.optBoolean("ok", false),
            status = res.optInt("status", 0),
            data = res.opt("data"),
            error = if (res.has("error") && !res.isNull("error")) res.optString("error") else null
        )
    }

    fun lyrics(artist: String, title: String, album: String, durationMs: Long): JSONObject =
        call { Native.nativeLyrics(artist, title, album, durationMs) }

    fun smartShuffle(itemsJson: String): JSONObject = call { Native.nativeSmartShuffle(itemsJson) }
}
