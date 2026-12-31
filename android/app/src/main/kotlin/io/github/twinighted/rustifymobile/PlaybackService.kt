package io.github.twinighted.rustifymobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.PlaybackState as PlayerState

/**
 * Keeps on-device audio alive in the background and with the screen off:
 * a foreground media service with one MediaStyle notification, a partial wake
 * lock only while playing, and a platform MediaSession so the Android media
 * panel, lock screen and HyperOS island show the song, artwork, duration and
 * controls and drive playback. No key listeners, no timers, no polling: the
 * controller pushes updates only on real changes (song, play, pause, seek).
 */
class PlaybackService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var session: MediaSession? = null
    private var foregroundStarted = false
    private var artUrl: String = ""
    private var artBitmap: Bitmap? = null
    private var lastNotificationKey: String = ""
    private var lastAccent: Int = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val s = MediaSession(this, "Rustify").apply {
            // Media button and transport routing is automatic on Android 13+ (the old flags are deprecated).
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    val c = controller()
                    main.post { c?.onMediaPlay() }
                }

                override fun onPause() {
                    val c = controller()
                    main.post { c?.onMediaPause() }
                }

                override fun onSkipToNext() {
                    val c = controller()
                    main.post { c?.next() }
                }

                override fun onSkipToPrevious() {
                    val c = controller()
                    main.post { c?.previous() }
                }

                override fun onSeekTo(pos: Long) {
                    val c = controller()
                    main.post { c?.seekTo(pos) }
                }

                override fun onStop() {
                    val c = controller()
                    main.post {
                        c?.onMediaPause()
                        active = false
                        stopSelf()
                        c?.onServiceStopped(true)
                    }
                }
            })
            setSessionActivity(openIntent(this@PlaybackService))
            isActive = true
        }
        session = s
        instance = this
    }

    private fun controller() = (application as? RustifyApp)?.controller

    private fun createChannel() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Media controls for music playing on this phone"
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> controller()?.onMediaPlay()
            ACTION_PAUSE -> controller()?.onMediaPause()
            ACTION_NEXT -> controller()?.next()
            ACTION_PREV -> controller()?.previous()
            ACTION_STOP -> {
                active = false
                controller()?.onMediaPause()
                controller()?.onServiceStopped(true)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val app = application as? RustifyApp
        val state = pendingState ?: app?.controller?.state ?: PlayerState()
        val position = pendingPosition ?: app?.controller?.positionMs() ?: state.progressMs
        val accent = if (pendingAccent != 0) pendingAccent else lastAccent.coerceAtLeast(0)
        val started = runCatching {
            if (!foregroundStarted) {
                val notif = buildNotification(state, position, if (accent != 0) accent else 0xFF1ED760.toInt(), artFor(state.track?.artUrl.orEmpty()), state.isPlaying)
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                foregroundStarted = true
            }
            true
        }.getOrDefault(false)
        if (!started) {
            active = false
            releaseWakeLock()
            stopSelf()
            return START_NOT_STICKY
        }
        active = true
        setPlayingWake(this, state.isPlaying)
        push(state, position, if (accent != 0) accent else 0xFF1ED760.toInt(), force = true)
        pendingState = null
        return START_NOT_STICKY
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wakeLock = null
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rustify:playback").apply {
                setReferenceCounted(false)
            }
            wakeLock = lock
            if (!lock.isHeld) lock.acquire()
        }
    }

    private fun artFor(url: String): Bitmap? {
        if (url.isEmpty()) return null
        if (url == artUrl) return artBitmap
        artUrl = url
        artBitmap = null
        ImageLoader.get(url, 512) { bmp ->
            main.post {
                if (artUrl == url && bmp != null) {
                    artBitmap = bmp
                    val st = pendingState ?: controller()?.state
                    if (st != null && st.track?.artUrl == url) {
                        val pos = pendingPosition ?: controller()?.positionMs() ?: st.progressMs
                        val accent = if (pendingAccent != 0) pendingAccent else lastAccent
                        push(st, pos, accent, force = true)
                    }
                }
            }
        }
        return null
    }

    private fun buildNotification(state: PlayerState, position: Long, accent: Int, art: Bitmap?, playing: Boolean): Notification {
        val t = state.track
        val open = openIntent(this)
        val style = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        session?.let { style.setMediaSession(it.sessionToken) }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(t?.title?.takeIf { it.isNotEmpty() } ?: "Rustify")
            .setContentText(t?.artist?.takeIf { it.isNotEmpty() } ?: "Nothing playing")
            .setContentIntent(open)
            .setDeleteIntent(actionIntent(this, ACTION_STOP, 6))
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setColor(accent)
            .setColorized(true)
        if (t != null && t.album.isNotEmpty()) builder.setSubText(t.album)
        if (art != null) builder.setLargeIcon(art)
        val playIcon = if (playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
        val playLabel = if (playing) "Pause" else "Play"
        builder.addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notif_prev), "Previous", actionIntent(this, ACTION_PREV, 1)).build())
        builder.addAction(Notification.Action.Builder(Icon.createWithResource(this, playIcon), playLabel, actionIntent(this, if (playing) ACTION_PAUSE else ACTION_PLAY, 2)).build())
        builder.addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notif_next), "Next", actionIntent(this, ACTION_NEXT, 3)).build())
        builder.setStyle(style)
        // Best-effort HyperOS/MIUI media-card tint extras; standard setColor/setColorized above is used by Android 13+.
        val extras = Bundle()
        extras.putInt("miui.app.monet_color", accent)
        extras.putBoolean("miui.app.monet_color_enabled", true)
        extras.putString("miui.app.monet_color_hex", String.format("#%06X", accent and 0x00FFFFFF))
        builder.addExtras(extras)
        return builder.build()
    }

    private fun push(state: PlayerState, position: Long, accent: Int, force: Boolean) {
        if (!foregroundStarted) return
        val t = state.track
        val art = artFor(t?.artUrl.orEmpty())
        val key = listOf(
            t?.id.orEmpty(), t?.title.orEmpty(), t?.artist.orEmpty(), t?.album.orEmpty(),
            t?.artUrl.orEmpty(), state.isPlaying, accent, t?.durationMs ?: 0L, art != null
        ).joinToString("|")
        val playState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
                    PlaybackState.ACTION_STOP
            )
            .setState(
                if (state.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                position.coerceAtLeast(0L),
                if (state.isPlaying) 1f else 0f
            )
            .build()
        session?.setPlaybackState(playState)
        if (force || lastNotificationKey != key || lastAccent != accent) {
            val meta = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, t?.title.orEmpty())
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t?.artist.orEmpty())
                .putString(MediaMetadata.METADATA_KEY_ALBUM, t?.album.orEmpty())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, t?.durationMs ?: 0L)
            if (art != null) meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            meta.putString(MediaMetadata.METADATA_KEY_MEDIA_ID, t?.id.orEmpty())
            meta.putString(MediaMetadata.METADATA_KEY_MEDIA_URI, t?.uri.orEmpty())
            session?.setMetadata(meta.build())
            val notif = buildNotification(state, position, accent, art, state.isPlaying)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, notif)
            lastNotificationKey = key
            lastAccent = accent
        }
        if (state.isPlaying) acquireWakeLock() else releaseWakeLock()
    }

    override fun onDestroy() {
        // A replacement service can start before the old instance is destroyed; never clear
        // the replacement's active/instance state or remove its notification card.
        val wasCurrent = instance === this
        if (wasCurrent) {
            active = false
            instance = null
        }
        releaseWakeLock()
        runCatching {
            session?.isActive = false
            session?.release()
        }
        session = null
        foregroundStarted = false
        if (wasCurrent) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIFICATION_ID)
            }
        }
        main.post { controller()?.onServiceStopped(false) }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 206
        const val ACTION_PLAY = "io.github.twinighted.rustifymobile.action.PLAY"
        const val ACTION_PAUSE = "io.github.twinighted.rustifymobile.action.PAUSE"
        const val ACTION_NEXT = "io.github.twinighted.rustifymobile.action.NEXT"
        const val ACTION_PREV = "io.github.twinighted.rustifymobile.action.PREV"
        const val ACTION_STOP = "io.github.twinighted.rustifymobile.action.STOP"

        /** True only after startForeground succeeded and until the service is destroyed. */
        @Volatile
        var active: Boolean = false

        @Volatile
        private var instance: PlaybackService? = null

        @Volatile
        private var pendingState: PlayerState? = null

        @Volatile
        private var pendingPosition: Long? = null

        @Volatile
        private var pendingAccent: Int = 0

        private fun openIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
            context, requestCode,
            Intent(context, PlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun start(context: Context, playing: Boolean): Boolean = runCatching {
            val intent = Intent(context, PlaybackService::class.java)
            if (!playing) intent.setAction(ACTION_PAUSE)
            context.startForegroundService(intent)
            true
        }.getOrDefault(false)

        fun stop(context: Context) {
            // Clear the active flag before the asynchronous destroy so an immediate play
            // tap starts a fresh service instead of trusting the dying instance.
            active = false
            runCatching {
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }

        /** Sets or releases the partial wake lock without starting or stopping the service. */
        fun setPlayingWake(context: Context, playing: Boolean) {
            val svc = instance
            if (svc != null) {
                if (playing) svc.acquireWakeLock() else svc.releaseWakeLock()
            }
        }

        /** Called by the controller on real changes only. */
        fun update(app: RustifyApp, state: PlayerState, positionMs: Long, accent: Int) {
            pendingState = state
            pendingPosition = positionMs
            pendingAccent = accent
            val svc = instance
            if (svc != null && active) {
                svc.push(state, positionMs, accent, force = false)
            }
        }

        fun refreshWidgetAndTile(context: Context) {
            runCatching { RustifyWidgetProvider.refreshAll(context) }
            runCatching { RustifyTileService.requestStateUpdate(context) }
        }
    }
}
