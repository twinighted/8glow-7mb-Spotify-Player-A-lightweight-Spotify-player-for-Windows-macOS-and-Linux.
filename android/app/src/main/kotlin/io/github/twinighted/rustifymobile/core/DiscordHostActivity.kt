package io.github.twinighted.rustifymobile.core

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import com.discord.socialsdk.DiscordSocialSdkInit

/**
 * Tiny transparent Activity that exists only in the :discord process while Rich Presence is on.
 * The SDK requires a real Activity in its own process to resolve the Discord app. It loads the
 * SDK native library once through DiscordSocialSdkInit's static initializer and attaches this
 * Activity on the main thread inside onCreate. It finishes at once, unless the one-time retry
 * strategy asks it to stay until the service stops.
 */
class DiscordHostActivity : Activity() {
    companion object {
        @Volatile
        var onReady: (() -> Unit)? = null

        @Volatile
        var onFailed: ((String) -> Unit)? = null

        @Volatile
        private var alive: DiscordHostActivity? = null

        fun finishIfAlive() {
            onReady = null
            onFailed = null
            val host = alive
            alive = null
            if (host != null) runCatching { host.finish() }
        }
    }

    private fun mark(step: String) {
        DiscordPresenceProtocol.writeStepFile(filesDir, step)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        alive = this
        val keepAlive = intent?.getBooleanExtra(DiscordPresenceProtocol.KEY_HOST_KEEP, false) ?: false
        if (keepAlive) {
            // The one-time retry keeps this transparent Activity alive. Never intercept touches.
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        var error: String? = null
        try {
            // Load the class first without running its static initializer: no native library
            // is touched until this real Activity exists in the :discord process.
            Class.forName("com.discord.socialsdk.DiscordSocialSdkInit", false, classLoader)
            mark("SDK class loaded")
            // One load only: the static initializer calls System.loadLibrary exactly once.
            // setEngineActivity runs on this process's main thread and sets the SDK context.
            DiscordSocialSdkInit.setEngineActivity(this)
            mark("engine host activity attached")
            mark("native library loaded")
        } catch (t: Throwable) {
            error = t.message ?: t.javaClass.simpleName
            mark("host activity failed: $error")
        }
        val ready = onReady
        val failed = onFailed
        onReady = null
        onFailed = null
        if (error == null) {
            ready?.invoke()
        } else {
            failed?.invoke(error)
        }
        if (!keepAlive) finish()
    }

    override fun onDestroy() {
        if (alive === this) alive = null
        super.onDestroy()
    }
}
