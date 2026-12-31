package io.github.twinighted.rustifymobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.Repo

/** Fires once when the sleep timer ends. Pauses the on-device player or the demo preview. */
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
        val main = Handler(Looper.getMainLooper())
        Thread {
            runCatching {
                if (!app.nativeReady || store.demoMode) return@runCatching
                val status = Core.tokenStatus()
                if (!status.optBoolean("active", false)) {
                    // The process may have been started by this alarm: restore the saved session first.
                    val saved = app.tokenStore.load()
                    if (saved != null) Core.setSession(saved.access, saved.refresh, saved.expiresAtMs, "")
                }
            }
            // Demo state touches views and animators, and PlayerController state is main-thread,
            // so both the pause and the foreground-service stop run on the main thread.
            main.post {
                runCatching { app.controller.onSleepTimerFired() }
                Repo.syncSessionToStore()
                pending.finish()
            }
        }.start()
    }
}
