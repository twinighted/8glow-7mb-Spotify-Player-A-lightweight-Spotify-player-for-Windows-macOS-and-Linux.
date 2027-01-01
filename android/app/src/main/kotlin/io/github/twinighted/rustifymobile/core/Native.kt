package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.util.Log
import org.json.JSONArray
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
    external fun nativeInit(files: String, cache: String, external: String, device: String, context: Context): String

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
    external fun nativeSetSession(access: String, refresh: String, expiresAtMs: Long, username: String): String

    @JvmStatic
    external fun nativeClearTokens(): String

    @JvmStatic
    external fun nativeTokenStatus(): String

    @JvmStatic
    external fun nativeLoginStart(): String

    @JvmStatic
    external fun nativeLoginPoll(): String

    @JvmStatic
    external fun nativeApi(method: String, path: String, body: String): String

    @JvmStatic
    external fun nativeLyrics(artist: String, title: String, album: String, durationMs: Long): String

    @JvmStatic
    external fun nativeTranslateLyrics(linesJson: String): String

    @JvmStatic
    external fun nativePlayerPlayContext(tracksJson: String, start: Int, label: String, contextUri: String): String

    @JvmStatic
    external fun nativePlayerSetPaused(paused: Boolean): String

    @JvmStatic
    external fun nativePlayerNext(): String

    @JvmStatic
    external fun nativePlayerPrevious(): String

    @JvmStatic
    external fun nativePlayerSeek(positionMs: Long): String

    @JvmStatic
    external fun nativePlayerSetVolume(volume: Float): String

    @JvmStatic
    external fun nativePlayerSetShuffle(on: Boolean): String

    @JvmStatic
    external fun nativePlayerSetRepeat(mode: String): String

    @JvmStatic
    external fun nativePlayerSetAutoAdvance(on: Boolean): String

    @JvmStatic
    external fun nativePlayerSetNormalize(on: Boolean): String

    @JvmStatic
    external fun nativePlayerWarm(): String

    @JvmStatic
    external fun nativePlayerMoveUpcoming(from: Int, to: Int): String

    @JvmStatic
    external fun nativePlayerClearUpcoming(): String

    @JvmStatic
    external fun nativePlayerState(): String

    @JvmStatic
    external fun nativeDownloadTrack(uri: String): String

    @JvmStatic
    external fun nativeRemoveDownload(uri: String): String

    @JvmStatic
    external fun nativeDownloadSize(uri: String): String

    @JvmStatic
    external fun nativePlayerRemoveUpcoming(index: Int): String

    @JvmStatic
    external fun nativePlayerUndoUpcoming(): String

    @JvmStatic
    external fun nativeClearCache(): String

    @JvmStatic
    external fun nativeDiscordAvailable(): Boolean

    @JvmStatic
    external fun nativeDiscordStart(appId: Long, token: String, markerPath: String): String

    @JvmStatic
    external fun nativeDiscordSetToken(token: String): String

    @JvmStatic
    external fun nativeDiscordUpdate(
        name: String,
        details: String,
        state: String,
        startSec: Long,
        endSec: Long,
        largeImage: String,
        gen: Int
    ): String

    @JvmStatic
    external fun nativeDiscordClear(): String

    @JvmStatic
    external fun nativeDiscordPump(): String

    @JvmStatic
    external fun nativeDiscordShutdown(): String
}

data class ApiResult(
    val ok: Boolean,
    val status: Int,
    val data: Any?,
    val error: String?,
    val retryAfter: Int = 0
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

    fun init(context: Context, files: String, cache: String, external: String, device: String): JSONObject =
        call { Native.nativeInit(files, cache, external, device, context) }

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

    fun setSession(access: String, refresh: String, expiresAtMs: Long, username: String): JSONObject =
        call { Native.nativeSetSession(access, refresh, expiresAtMs, username) }

    fun clearTokens() {
        call { Native.nativeClearTokens() }
    }

    fun tokenStatus(): JSONObject = call { Native.nativeTokenStatus() }

    fun loginStart(): JSONObject = call { Native.nativeLoginStart() }

    fun loginPoll(): JSONObject = call { Native.nativeLoginPoll() }

    fun api(method: String, path: String, body: String = ""): ApiResult {
        val res = call { Native.nativeApi(method, path, body) }
        return ApiResult(
            ok = res.optBoolean("ok", false),
            status = res.optInt("status", 0),
            data = res.opt("data"),
            error = if (res.has("error") && !res.isNull("error")) res.optString("error") else null,
            retryAfter = res.optString("retryAfter").toIntOrNull() ?: 0
        )
    }

    fun lyrics(artist: String, title: String, album: String, durationMs: Long): JSONObject =
        call { Native.nativeLyrics(artist, title, album, durationMs) }

    fun translateLyrics(lines: JSONArray): JSONObject =
        call { Native.nativeTranslateLyrics(lines.toString()) }

    fun playerPlayContext(tracksJson: String, start: Int, label: String, contextUri: String): JSONObject =
        call { Native.nativePlayerPlayContext(tracksJson, start, label, contextUri) }

    fun playerSetPaused(paused: Boolean): JSONObject = call { Native.nativePlayerSetPaused(paused) }

    fun playerNext(): JSONObject = call { Native.nativePlayerNext() }

    fun playerPrevious(): JSONObject = call { Native.nativePlayerPrevious() }

    fun playerSeek(positionMs: Long): JSONObject = call { Native.nativePlayerSeek(positionMs) }

    fun playerSetVolume(volume: Float): JSONObject = call { Native.nativePlayerSetVolume(volume) }

    fun playerSetShuffle(on: Boolean): JSONObject = call { Native.nativePlayerSetShuffle(on) }

    fun playerSetRepeat(mode: String): JSONObject = call { Native.nativePlayerSetRepeat(mode) }

    fun playerSetAutoAdvance(on: Boolean): JSONObject = call { Native.nativePlayerSetAutoAdvance(on) }

    fun playerSetNormalize(on: Boolean): JSONObject = call { Native.nativePlayerSetNormalize(on) }

    fun playerWarm(): JSONObject = call { Native.nativePlayerWarm() }

    fun playerMoveUpcoming(from: Int, to: Int): JSONObject = call { Native.nativePlayerMoveUpcoming(from, to) }

    fun playerClearUpcoming(): JSONObject = call { Native.nativePlayerClearUpcoming() }

    fun playerRemoveUpcoming(index: Int): JSONObject = call { Native.nativePlayerRemoveUpcoming(index) }

    fun playerUndoUpcoming(): JSONObject = call { Native.nativePlayerUndoUpcoming() }

    fun playerState(): JSONObject = call { Native.nativePlayerState() }

    fun downloadTrack(uri: String): JSONObject = call { Native.nativeDownloadTrack(uri) }

    fun removeDownload(uri: String): JSONObject = call { Native.nativeRemoveDownload(uri) }

    fun downloadSize(uri: String): JSONObject = call { Native.nativeDownloadSize(uri) }

    fun clearCache(): JSONObject = call { Native.nativeClearCache() }

    fun discordAvailable(): Boolean = runCatching { Native.ensureLoaded() && Native.nativeDiscordAvailable() }.getOrDefault(false)

    fun discordStart(appId: Long, token: String, markerPath: String): JSONObject = call { Native.nativeDiscordStart(appId, token, markerPath) }

    fun discordSetToken(token: String): JSONObject = call { Native.nativeDiscordSetToken(token) }

    fun discordUpdate(
        name: String,
        details: String,
        state: String,
        startSec: Long,
        endSec: Long,
        largeImage: String,
        gen: Int
    ): JSONObject = call { Native.nativeDiscordUpdate(name, details, state, startSec, endSec, largeImage, gen) }

    fun discordClear(): JSONObject = call { Native.nativeDiscordClear() }

    fun discordPump(): JSONObject = call { Native.nativeDiscordPump() }

    fun discordShutdown(): JSONObject = call { Native.nativeDiscordShutdown() }
}
