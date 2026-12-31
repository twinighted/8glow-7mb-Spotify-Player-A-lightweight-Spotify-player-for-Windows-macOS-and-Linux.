package io.github.twinighted.rustifymobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/**
 * Keeps on-device audio alive in the background and with the screen off:
 * a foreground service with a quiet notification, a partial wake lock while
 * it runs, and no key handling and no polling. PlayerController starts it
 * while the Rust player reports playback and stops it on pause, sign out,
 * sleep timer or when the app sees playback has ended.
 */
class PlaybackService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Shown while music plays on this phone"
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val started = runCatching {
            val open = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Rustify")
                .setContentText("Playing on this phone")
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .build()
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rustify:playback").apply {
                setReferenceCounted(false)
            }
            wakeLock = lock
            if (!lock.isHeld) lock.acquire()
            true
        }.getOrDefault(false)
        if (!started) {
            // Android refused the foreground start: stop cleanly and let the
            // controller try again on a later snapshot.
            active = false
            releaseWakeLock()
            stopSelf()
            return START_NOT_STICKY
        }
        active = true
        return START_NOT_STICKY
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wakeLock = null
    }

    override fun onDestroy() {
        active = false
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 206

        /** True only after startForeground succeeded and until the service is destroyed. */
        @Volatile
        var active: Boolean = false

        fun start(context: Context): Boolean = runCatching {
            context.startForegroundService(Intent(context, PlaybackService::class.java))
            true
        }.getOrDefault(false)

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }
    }
}
