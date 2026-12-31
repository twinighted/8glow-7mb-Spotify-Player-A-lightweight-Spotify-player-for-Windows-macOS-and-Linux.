package io.github.twinighted.rustifymobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles home-screen widget button taps. Not exported, so only the widget's own
 * PendingIntents can reach it and other apps cannot toggle or skip playback.
 */
class RustifyWidgetActionsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? RustifyApp
        when (intent.action) {
            ACTION_TOGGLE -> {
                val c = app?.controller
                if (c != null && c.state.track != null) c.togglePlay() else openApp(context)
            }
            ACTION_NEXT -> {
                val c = app?.controller
                if (c != null && c.state.track != null) c.next() else openApp(context)
            }
        }
        RustifyWidgetProvider.refreshAll(context)
    }

    private fun openApp(context: Context) {
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }

    companion object {
        const val ACTION_TOGGLE = "io.github.twinighted.rustifymobile.action.WIDGET_TOGGLE"
        const val ACTION_NEXT = "io.github.twinighted.rustifymobile.action.WIDGET_NEXT"
    }
}
