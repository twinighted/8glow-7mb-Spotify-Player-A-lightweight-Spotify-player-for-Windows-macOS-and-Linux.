package io.github.twinighted.rustifymobile.core

import android.content.Context
import java.io.File

/**
 * Tiny Messenger protocol between the main UI process and the isolated
 * :discord process. No SDK classes are referenced here.
 *
 * Calls: activate (app id, public key), set state (raw track state: title,
 * artist, album, duration, position, playing/paused, visible),
 * set sign-in state, deactivate. Replies: activation result and status,
 * including the plain-English diagnostics lines.
 */
object DiscordPresenceProtocol {
    const val SERVICE_CLASS = "io.github.twinighted.rustifymobile.core.DiscordPresenceService"

    // Main -> :discord
    const val MSG_ACTIVATE = 1
    const val MSG_SET_STATE = 2
    const val MSG_SET_SIGN_IN = 3
    const val MSG_DEACTIVATE = 4

    // :discord -> main
    const val MSG_ACTIVATE_RESULT = 10
    const val MSG_STATUS = 11

    const val KEY_ATTEMPT_ID = "attemptId"
    const val KEY_APP_ID = "appId"
    const val KEY_PUBLIC_KEY = "publicKey"
    /** 0 = real host Activity that finishes at once; 1 = one-time retry that keeps the host Activity alive. */
    const val KEY_STRATEGY = "strategy"
    const val KEY_HOST_KEEP = "hostKeepAlive"
    const val KEY_OK = "ok"
    const val KEY_STATUS = "status"
    const val KEY_TRANSPORT_READY = "transportReady"
    const val KEY_SIGNED_IN = "signedIn"
    /** Phone-local only: handed to the :discord service for the SDK fallback. Never logged or returned. */
    const val KEY_ACCESS_TOKEN = "accessToken"

    const val KEY_VISIBLE = "visible"
    const val KEY_HAS_TRACK = "hasTrack"
    const val KEY_PLAYING = "playing"
    const val KEY_TITLE = "title"
    const val KEY_ARTIST = "artist"
    const val KEY_ALBUM = "album"
    const val KEY_DURATION_MS = "durationMs"
    const val KEY_POSITION_MS = "positionMs"

    // Diagnostics lines shown under the Discord switch and in the crash/log row.
    const val KEY_DIAG_INSTALLED = "diagInstalled"
    const val KEY_DIAG_CLIENT_STATE = "diagClientState"
    const val KEY_DIAG_LAST_RESULT = "diagLastResult"
    const val KEY_DIAG_LAST_ERROR = "diagLastError"
    const val KEY_DIAG_PATH = "diagPath"
    const val KEY_DIAG_SEND_STATUS = "diagSendStatus"
    const val KEY_DIAG_ACTIVITY = "diagActivity"
    const val KEY_DIAG_SIGNED_IN = "diagSignedIn"
    const val KEY_DIAG_STEP = "diagStep"

    const val STEP_FILE = "discord-last-step.txt"

    /** Plain-English diagnostics; read-only and updated only when the service reports a change. */
    data class Diagnostics(
        val installed: String = "Unknown",
        val clientState: String = "Off",
        val lastResult: String = "No update sent yet.",
        val lastError: String = "None.",
        val path: String = "Not sent yet.",
        val sendStatus: String = "No send yet.",
        val activity: String = "No activity sent yet.",
        val signedInAttempt: String = "Not tried.",
        val lastStep: String = "No step recorded yet."
    ) {
        fun text(): String =
            "Discord app installed: $installed\n" +
                "SDK client state: $clientState\n" +
                "Send path: $path\n" +
                "Client status at last send: $sendStatus\n" +
                "Last update result: $lastResult\n" +
                "Activity fields sent: $activity\n" +
                "Signed-in attempt: $signedInAttempt\n" +
                "Last recorded Discord step: $lastStep\n" +
                "Last error message: $lastError"
    }

    @Volatile
    private var diagnostics = Diagnostics()

    /** Small last-step file in the app's own files dir. It is written only when the step changes. */
    fun readStepText(dir: File): String =
        runCatching {
            val f = File(dir, STEP_FILE)
            if (f.isFile && f.length() in 1L..200L) f.readText(Charsets.UTF_8).trim().take(80) else ""
        }.getOrDefault("")

    fun readLastStep(context: Context): String = readStepText(context.filesDir)

    fun writeStepFile(dir: File, step: String) {
        val clean = step.trim().take(80)
        if (clean.isEmpty() || readStepText(dir) == clean) return
        runCatching { File(dir, STEP_FILE).writeText(clean, Charsets.UTF_8) }
    }

    /** Read-only diagnostics kept outside DiscordRichPresence so cold-start Settings stays SDK-free. */
    fun diagnosticsSnapshot(): Diagnostics = diagnostics

    fun storeDiagnostics(next: Diagnostics) {
        diagnostics = next
    }

    const val STATUS_OFF = "Discord status is off. Turn on Share playing song to connect."
    const val STATUS_SHARING_OFF = "Sharing is off. Turn on Share playing song to show your music on Discord."
    const val STATUS_STARTING = "Starting Discord status in its own process…"
    const val STATUS_STOPPED = "Discord status stopped on this device."
    const val STATUS_FAILED = "Discord status isn't available on this device."
}
