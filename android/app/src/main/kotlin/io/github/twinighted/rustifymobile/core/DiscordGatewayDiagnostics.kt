package io.github.twinighted.rustifymobile.core

import java.io.File

/**
 * Read-only diagnostics for the main-process Discord gateway client.
 *
 * Every field is plain English text for Settings and the Crash log row. The
 * token itself is never stored here and never logged. The last step is also
 * saved in the app's private files directory so a later cold start can show
 * where the last attempt stopped.
 */
object DiscordGatewayDiagnostics {
    const val STEP_FILE = "discord-last-step.txt"

    data class Diagnostics(
        val tokenState: String = "Not checked yet.",
        val tokenStored: String = "No",
        val tokenScopes: String = "None recorded.",
        val tokenRefreshedAt: String = "Never",
        val signInAttempt: String = "No sign-in attempt recorded yet.",
        val restCheck: String = "Not checked yet.",
        val identifyInfo: String = "No IDENTIFY sent yet.",
        val socketState: String = "Off",
        val sessionState: String = "Not connected",
        val lastPresenceResult: String = "No presence sent yet.",
        val lastActivity: String = "No activity sent yet.",
        val lastError: String = "None.",
        val lastStep: String = "No step recorded yet."
    ) {
        fun text(): String =
            "Gateway socket state: $socketState\n" +
                "Discord gateway session: $sessionState\n" +
                "Discord sign-in token: $tokenState\n" +
                "Discord token stored on phone: $tokenStored\n" +
                "Discord token scopes: $tokenScopes\n" +
                "Last Discord token refresh: $tokenRefreshedAt\n" +
                "Last Discord sign-in attempt: $signInAttempt\n" +
                "Discord token REST check: $restCheck\n" +
                "Last gateway IDENTIFY: $identifyInfo\n" +
                "Last presence send result: $lastPresenceResult\n" +
                "Activity fields sent: $lastActivity\n" +
                "Last error: $lastError\n" +
                "Last recorded Discord step: $lastStep"
    }

    @Volatile
    private var current = Diagnostics()

    fun snapshot(): Diagnostics = current

    fun store(next: Diagnostics) {
        current = next
    }

    fun readStepText(dir: File): String =
        runCatching {
            val f = File(dir, STEP_FILE)
            if (f.isFile && f.length() in 1L..240L) {
                f.readText(Charsets.UTF_8).trim().take(120)
            } else {
                ""
            }
        }.getOrDefault("")

    fun writeStepFile(dir: File, step: String) {
        val clean = step.trim().take(120)
        if (clean.isEmpty() || readStepText(dir) == clean) return
        runCatching { File(dir, STEP_FILE).writeText(clean, Charsets.UTF_8) }
    }
}
