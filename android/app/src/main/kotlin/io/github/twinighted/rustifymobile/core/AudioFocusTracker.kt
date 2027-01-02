package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.github.twinighted.rustifymobile.RustifyApp

/**
 * Small audio focus wrapper for the logging edition. It asks for media focus
 * when playback starts, logs focus transitions and reacts to loss and ducking.
 */
object AudioFocusTracker {
    private var am: AudioManager? = null
    private var controller: PlayerController? = null
    private var request: AudioFocusRequest? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var hasFocus = false
    @Volatile private var ducked = false
    @Volatile private var pausedForTransient = false
    @Volatile private var handlingFocusLoss = false
    private var volumeBeforeDuck = 0.8f

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        val c = controller ?: return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                SpyLogger.noteAudioFocus("gained", "gain")
                if (ducked) {
                    ducked = false
                    c.setVolume(volumeBeforeDuck)
                }
                if (pausedForTransient) {
                    pausedForTransient = false
                    if (!c.state.isPlaying && c.state.track != null) c.onMediaPlay()
                }
                SpyLogger.noteAudioFocusReacted(c.state.isPlaying, c.state.volume)
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                pausedForTransient = false
                handlingFocusLoss = true
                SpyLogger.noteAudioFocus("lost", "loss")
                c.onMediaPause()
                SpyLogger.noteAudioFocusReacted(c.state.isPlaying, c.state.volume)
                handlingFocusLoss = false
                val manager = am
                val req = request
                if (manager != null && req != null) runCatching { manager.abandonAudioFocusRequest(req) }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                SpyLogger.noteAudioFocus("lost", "loss_transient")
                pausedForTransient = true
                handlingFocusLoss = true
                c.onMediaPause()
                SpyLogger.noteAudioFocusReacted(c.state.isPlaying, c.state.volume)
                handlingFocusLoss = false
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                handlingFocusLoss = true
                SpyLogger.noteAudioFocus("ducked", "duck")
                if (!ducked) {
                    ducked = true
                    volumeBeforeDuck = c.state.volume
                    c.setVolume((volumeBeforeDuck * 0.2f).coerceAtLeast(0.05f))
                }
                SpyLogger.noteAudioFocusReacted(c.state.isPlaying, c.state.volume)
                handlingFocusLoss = false
            }
        }
    }

    fun init(app: RustifyApp, player: PlayerController) {
        controller = player
        am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(listener, main)
                .build()
        }
    }

    /** Called when playback starts. Requests focus once and logs the result. */
    fun acquire() {
        if (hasFocus) return
        val manager = am ?: return
        val req = request ?: return
        val result = runCatching { manager.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasFocus = true
            SpyLogger.noteAudioFocus("gained", "request_granted")
        } else {
            SpyLogger.noteAudioFocus("request_denied", "request_failed_$result")
        }
    }

    /** Called when playback pauses or stops. */
    fun release() {
        if (handlingFocusLoss) return
        if (!hasFocus) return
        hasFocus = false
        pausedForTransient = false
        if (ducked) {
            ducked = false
            controller?.setVolume(volumeBeforeDuck)
        }
        val manager = am
        val req = request
        if (manager != null && req != null) runCatching { manager.abandonAudioFocusRequest(req) }
        SpyLogger.noteAudioFocusReleased()
    }
}
