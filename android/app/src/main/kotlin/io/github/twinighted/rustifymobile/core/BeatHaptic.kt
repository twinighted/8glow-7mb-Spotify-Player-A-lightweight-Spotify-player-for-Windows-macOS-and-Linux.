package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * One short beat tick through the phone's own vibrator.
 *
 * Uses VibratorManager on Android 12+ (Android 16 included) and falls back to
 * the old Vibrator service on older releases. The VIBRATE permission is a
 * normal install-time permission (declared in the manifest), so no runtime
 * prompt is needed. Ticks are 18 ms one-shot effects; nothing runs while paused,
 * hidden or the screen is off, and every tick checks that the screen is on.
 */
object BeatHaptic {
    private const val TAG = "RustifyHaptic"

    private const val TICK_MS = 18L
    private const val MIN_AMPLITUDE = 105
    private const val MAX_AMPLITUDE = 255

    @Volatile
    private var vibrator: Vibrator? = null

    @Volatile
    private var powerManager: PowerManager? = null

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
                powerManager = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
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
            SpyLogger.event("HAPTIC", "init usable=$usable amplitudeControl=$amplitudeControl tickMs=$TICK_MS")
        }
    }

    /** True when this phone reports a vibrator that can play a tick. */
    fun available(): Boolean = ready && usable

    /** True while the screen is on and unlocked enough to show the app. */
    fun screenOn(): Boolean {
        val pm = powerManager ?: return true
        return runCatching { pm.isInteractive }.getOrDefault(true)
    }

    /**
     * Plays one short tick on the calling thread. Returns true when the vibrator
     * accepted it. Ticks are blocked while the screen is off.
     */
    fun tick(): Boolean {
        if (!usable || !screenOn()) return false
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
                SpyLogger.event("HAPTIC", "vibrate amp=${(MIN_AMPLITUDE + (MAX_AMPLITUDE - MIN_AMPLITUDE) * strength).toInt().coerceIn(1, 255)} strength=${"%.2f".format(strength)} ms=$TICK_MS up=${android.os.SystemClock.elapsedRealtime()}")
            } else {
                v.vibrate(VibrationEffect.createOneShot(TICK_MS, VibrationEffect.DEFAULT_AMPLITUDE))
                SpyLogger.event("HAPTIC", "vibrate amp=default ms=$TICK_MS up=${android.os.SystemClock.elapsedRealtime()}")
            }
            true
        }.onFailure {
            SpyLogger.error("HAPTIC", "FAIL tick error=${it.message}", it)
            Log.w(TAG, "Beat tick failed: ${it.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    /** Stops any tick still running (called when the pulse stops or the app pauses). */
    fun cancel() {
        runCatching { vibrator?.cancel() }
    }
}
