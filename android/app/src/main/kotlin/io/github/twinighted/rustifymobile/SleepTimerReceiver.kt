package io.github.twinighted.rustifymobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.Repo

/** Fires once when the sleep timer ends. Pauses Spotify Connect or the demo preview. */
class SleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as? RustifyApp
        if (app == null) {
            pending.finish()
            return
        }
        val store = app.store
        store.sleepEndWallMs = 0L
        store.sleepMinutes = 0
        if (store.demoMode) {
            // Demo state touches views and animators, so it must run on the main thread.
            Handler(Looper.getMainLooper()).post {
                runCatching { app.controller.onSleepTimerFired() }
                pending.finish()
            }
            return
        }
        Thread {
            runCatching {
                if (!app.nativeReady) return@runCatching
                val status = Core.tokenStatus()
                if (!status.optBoolean("hasAccess", false)) {
                    // The process may have been started by this alarm: restore the saved session first.
                    val saved = app.tokenStore.load()
                    if (saved != null) Core.setTokens(store.clientId, saved.access, saved.refresh, saved.expiresAtMs)
                }
                Core.pausePlayback()
                Repo.syncSessionToStore()
            }
            pending.finish()
        }.start()
    }
}
