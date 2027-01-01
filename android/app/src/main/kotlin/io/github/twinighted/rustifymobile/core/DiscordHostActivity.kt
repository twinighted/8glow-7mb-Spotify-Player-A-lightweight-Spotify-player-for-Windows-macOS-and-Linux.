package io.github.twinighted.rustifymobile.core

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import com.discord.socialsdk.DiscordSocialSdkInit

/**
 * Tiny transparent Activity that exists only in the :discord process while Rich Presence is on.
 * The SDK requires a real Activity in its own process to resolve the Discord app. It loads the
 * SDK native library once through DiscordSocialSdkInit's static initializer and attaches this
 * Activity on the main thread inside onCreate. It stays alive, transparent and touch-through,
 * for the whole time Rich Presence is on; only the service teardown finishes it.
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
        // Stay transparent and never intercept touches or focus while Rich Presence is on.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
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
        // Do not finish here: switching to another app or locking the screen must not tear down
        // the SDK engine Activity. DiscordPresenceService calls finishIfAlive() on teardown.
    }

    override fun onDestroy() {
        if (alive === this) alive = null
        super.onDestroy()
    }
}
