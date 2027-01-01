package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * One soft beat tick through the phone's own vibrator.
 *
 * Uses VibratorManager on Android 12+ (Android 16 included) and falls back to
 * the old Vibrator service on older releases. The VIBRATE permission is a
 * normal install-time permission (declared in the manifest), so no runtime
 * prompt is needed. The tick is a short one-shot VibrationEffect; nothing runs
 * unless the caller asks for a tick, so paused, hidden or screen-off playback
 * costs nothing.
 */
object BeatHaptic {
    private const val TAG = "RustifyHaptic"

    /** A short tick: 16 ms, scaled by the light-to-strong strength slider. */
    private const val TICK_MS = 16L
    private const val MIN_AMPLITUDE = 70
    private const val MAX_AMPLITUDE = 255

    @Volatile
    private var vibrator: Vibrator? = null

    /** Last strength and effect, so repeated beat ticks do not allocate a new effect. */
    @Volatile
    private var cachedStrength: Float = -1f
    @Volatile
    private var cachedEffect: VibrationEffect? = null

    @Volatile
    private var amplitudeControl: Boolean = false

    @Volatile
    private var usable: Boolean = false

    @Volatile
    private var ready: Boolean = false

    /** Called once from Application.onCreate. Never throws. */
    fun init(context: Context) {
        if (ready) return
        synchronized(this) {
            if (ready) return
            try {
                val app = context.applicationContext
                val v: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val manager = app.getSystemService(VibratorManager::class.java)
                    manager?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
                vibrator = v
                val has = v != null && runCatching { v.hasVibrator() }.getOrDefault(false)
                usable = has
                amplitudeControl = if (v == null) false else usable && runCatching { v.hasAmplitudeControl() }.getOrDefault(false)
            } catch (t: Throwable) {
                Log.w(TAG, "Vibrator lookup failed: ${t.javaClass.simpleName}")
                vibrator = null
                usable = false
                amplitudeControl = false
            }
            ready = true
        }
    }

    /** True when this phone reports a vibrator that can play a beat tick. */
    fun available(): Boolean = ready && usable

    /**
     * Plays one short beat tick on the calling thread (the main thread, from
     * the shared beat clock). Returns true when the vibrator accepted it.
     */
    fun tick(): Boolean {
        if (!usable) return false
        val v = vibrator ?: return false
        return runCatching {
            val strength = AppState.settings.hapticStrength.coerceIn(0f, 1f)
            if (amplitudeControl) {
                val cached = cachedEffect
                val effect = if (cached != null && cachedStrength == strength) {
                    cached
                } else {
                    val amplitude = (MIN_AMPLITUDE + (MAX_AMPLITUDE - MIN_AMPLITUDE) * strength)
                        .toInt().coerceIn(1, 255)
                    VibrationEffect.createOneShot(TICK_MS, amplitude).also {
                        cachedEffect = it
                        cachedStrength = strength
                    }
                }
                v.vibrate(effect)
            } else {
                v.vibrate(VibrationEffect.createOneShot(TICK_MS, VibrationEffect.DEFAULT_AMPLITUDE))
            }
            true
        }.onFailure {
            Log.w(TAG, "Beat tick failed: ${it.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    /** Stops any tick still running (called when the pulse stops or the app pauses). */
    fun cancel() {
        runCatching { vibrator?.cancel() }
    }
}
