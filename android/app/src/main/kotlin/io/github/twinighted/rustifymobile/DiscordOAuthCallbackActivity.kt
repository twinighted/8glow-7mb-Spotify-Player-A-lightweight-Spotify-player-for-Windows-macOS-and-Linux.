package io.github.twinighted.rustifymobile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import io.github.twinighted.rustifymobile.core.DiscordConnection
import io.github.twinighted.rustifymobile.core.SpyLogger

/**
 * Tiny no-UI Activity for the Discord OAuth redirect `rustifymobile://authorize/callback`.
 *
 * The browser starts this Activity directly, so the redirect does not depend on
 * MainActivity launch mode, task state or an existing intent. It passes the URI
 * to DiscordConnection.handleRedirect (which checks state and exchanges the code
 * on a background worker), brings the app back to the front, then finishes.
 * It never shows UI and never prints or stores the token.
 */
class DiscordOAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
        finish()
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data ?: return
        SpyLogger.event("DISCORD_AUTH", "oauth_callback received scheme=${data.scheme} host=${data.host} path=${data.path}")
        if (DiscordConnection.handleRedirect(data)) {
            runCatching {
                startActivity(
                    Intent(this, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                )
            }
        }
    }
}
