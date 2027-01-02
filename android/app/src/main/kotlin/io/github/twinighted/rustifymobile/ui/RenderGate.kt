package io.github.twinighted.rustifymobile.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.view.View

/**
 * One gate for costly blur and glow work. Layers are skipped while the app is in
 * the background, the screen is off or the view is hidden.
 */
object RenderGate {
    @Volatile
    var foreground: Boolean = false
        private set

    @Volatile
    var screenOn: Boolean = true
        private set

    private var initialized = false
    private var appContext: Context? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    runCatching { GlassMotion.onScreenStateChanged() }
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    runCatching { GlassMotion.onScreenStateChanged() }
                }
            }
        }
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        appContext = app
        screenOn = runCatching {
            (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        }.getOrDefault(true)
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        }
    }

    /** Main thread: called from MainActivity lifecycle callbacks. */
    fun setForeground(on: Boolean) {
        foreground = on
        if (on) {
            screenOn = runCatching {
                (appContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive
            }.getOrNull() ?: screenOn
        }
    }

    fun canAnimate(view: View): Boolean {
        return foreground && screenOn && view.isShown && view.windowVisibility == View.VISIBLE
    }

    /** Blur and glow layers draw only when the app, screen and view are all visible. */
    fun effectsAllowed(view: View): Boolean = canAnimate(view)

    /** Short reason why a layer is skipped, for logs only. */
    fun skipReason(view: View): String = when {
        !screenOn -> "screen_off"
        !foreground -> "background"
        !view.isShown || view.windowVisibility != View.VISIBLE -> "view_hidden"
        else -> "ok"
    }
}
