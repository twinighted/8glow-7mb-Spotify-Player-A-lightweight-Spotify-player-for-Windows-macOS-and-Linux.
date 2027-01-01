package io.github.twinighted.rustifymobile

import io.github.twinighted.rustifymobile.core.SpyLogger
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.Repo

/**
 * Fires once shortly before the sleep timer ends: fades the on-device volume
 * out over about 6 seconds, then pauses and stops the media card. Uses one
 * system alarm and one short fade; no polling timer. If the timer is turned
 * off or changed during the fade, the volume comes back and playback goes on.
 */
class SleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SpyLogger.event("SERVICE", "sleepTimerAlarm action=${intent.action}")
        val pending = goAsync()
        val app = context.applicationContext as? RustifyApp
        if (app == null) {
            pending.finish()
            return
        }
        val scheduledEnd = app.store.sleepEndWallMs
        if (scheduledEnd == 0L) {
            pending.finish()
            return
        }
        val main = Handler(Looper.getMainLooper())
        Thread {
            var cancelled = false
            runCatching {
                if (!app.nativeReady) return@runCatching
                val status = Core.tokenStatus()
                if (!status.optBoolean("active", false)) {
                    // The process may have been started by this alarm: restore the saved session first.
                    val saved = app.tokenStore.load()
                    if (saved != null) Core.setSession(saved.access, saved.refresh, saved.expiresAtMs, "")
                }
                val savedVolume = app.store.sleepSavedVolume.coerceIn(0.05f, 1f)
                // Volume fades in 24 short steps (6 seconds) before stopping.
                val steps = 24
                for (i in 1..steps) {
                    if (app.store.sleepEndWallMs != scheduledEnd) {
                        cancelled = true
                        break
                    }
                    Thread.sleep(250L)
                    if (app.store.sleepEndWallMs != scheduledEnd) {
                        cancelled = true
                        break
                    }
                    val t = i.toFloat() / steps
                    val factor = (1f - t) * (1f - t)
                    if (AppState.signedIn) Core.playerSetVolume(savedVolume * factor)
                }
                if (cancelled && AppState.signedIn) Core.playerSetVolume(savedVolume)
            }
            // PlayerController state and the media session live on the main thread.
            main.post {
                val stillScheduled = app.store.sleepEndWallMs == scheduledEnd && scheduledEnd != 0L
                if (stillScheduled) {
                    runCatching { app.controller.onSleepTimerFired() }
                }
                // If it was cancelled or moved while fading, setSleepTimer already restored the volume.
                Repo.syncSessionToStore()
                pending.finish()
            }
        }.start()
    }
}
