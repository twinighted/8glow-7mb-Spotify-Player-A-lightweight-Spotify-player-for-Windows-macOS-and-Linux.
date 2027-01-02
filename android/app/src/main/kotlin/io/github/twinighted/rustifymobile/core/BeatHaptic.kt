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
    private var cachedScale: Float = -1f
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
            SpyLogger.event("HAPTIC", "init usable=$usable amplitudeControl=$amplitudeControl tickMs=$TICK_MS minAmp=$MIN_AMPLITUDE maxAmp=$MAX_AMPLITUDE hasVibrator=${vibrator?.hasVibrator() == true}")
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
    fun tick(): Boolean = tick(1f)

    /**
     * Plays one tick. [strengthScale] below 1 makes a lighter tick for filled beats;
     * the default 1f is the exact normal tick used by the beat engine.
     */
    fun tick(strengthScale: Float): Boolean {
        if (!usable) {
            SpyLogger.hapticSkipped("unsupported")
            return false
        }
        if (!screenOn()) {
            SpyLogger.hapticSkipped("screen_off")
            return false
        }
        val v = vibrator ?: run {
            SpyLogger.hapticSkipped("unsupported")
            return false
        }
        return runCatching {
            val strength = AppState.settings.hapticStrength.coerceIn(0f, 1f)
            if (strength <= 0f) SpyLogger.hapticSkipped("strength_zero")
            val scale = strengthScale.coerceIn(0.35f, 1f)
            val light = scale < 0.999f
            val duration = if (light) (TICK_MS - 6L).coerceAtLeast(8L) else TICK_MS
            val baseAmp = (MIN_AMPLITUDE + (MAX_AMPLITUDE - MIN_AMPLITUDE) * strength).toInt().coerceIn(1, 255)
            var appliedAmp = -1
            if (amplitudeControl) {
                val cached = cachedEffect
                val effect = if (cached != null && cachedStrength == strength && cachedScale == scale) {
                    cached
                } else {
                    val amplitude = ((MIN_AMPLITUDE + (MAX_AMPLITUDE - MIN_AMPLITUDE) * strength) * scale)
                        .toInt().coerceIn(1, 255)
                    VibrationEffect.createOneShot(duration, amplitude).also {
                        cachedEffect = it
                        cachedStrength = strength
                        cachedScale = scale
                    }
                }
                v.vibrate(effect)
                appliedAmp = (baseAmp * scale).toInt().coerceIn(1, 255)
            } else {
                v.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
            }
            SpyLogger.hapticCall(baseAmp, TICK_MS, appliedAmp, duration, true)
            true
        }.onFailure {
            SpyLogger.hapticCall(0, TICK_MS, 0, TICK_MS, false, it.javaClass.simpleName)
            SpyLogger.error("HAPTIC", "FAIL tick type=${it.javaClass.name}", it)
            Log.w(TAG, "Beat tick failed: ${it.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    /** Stops any tick still running (called when the pulse stops or the app pauses). */
    fun cancel() {
        runCatching { vibrator?.cancel() }
    }
}
