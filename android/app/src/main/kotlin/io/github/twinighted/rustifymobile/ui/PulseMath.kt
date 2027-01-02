package io.github.twinighted.rustifymobile.ui

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure pulse envelope math shared by the Android pulse clock and host tests.
 *
 * Beat hits become fixed events. Hits closer than about 100 ms merge into one
 * event with the stronger peak, so rapid kicks never blink. Each event has a
 * soft attack that peaks on the beat, a slower eased release and a continuous
 * resting floor. A critically damped follower smooths the 120 Hz samples and
 * adds about 6 ms of lag, which keeps the visible peak close to the beat.
 */
object PulseMath {
    /** Soft rise before the beat: the peak lands on the beat. */
    const val ATTACK_MS = 40.0
    /** Slower eased fall after the beat. */
    const val RELEASE_MS = 180.0
    /** Hits closer than this merge into one pulse with the stronger peak. */
    const val MERGE_MS = 100.0
    /** Critically damped follower frequency; about 6 ms of visual lag. */
    const val OMEGA = 180.0
    private const val MAX_EVENTS = 8
    private const val SUBSTEP_MS = 4.0

    /** Eased height (0..1) of one event at [posMs] with its hit at [eventMs]. */
    @JvmStatic
    fun eventEnv(posMs: Double, eventMs: Double): Double {
        val t = posMs - eventMs
        if (t < -ATTACK_MS || t > RELEASE_MS) return 0.0
        if (t < 0.0) {
            val x = (t + ATTACK_MS) / ATTACK_MS
            return x * x * (3.0 - 2.0 * x)
        }
        val x = 1.0 - t / RELEASE_MS
        return x * x * (3.0 - 2.0 * x)
    }

    /** Beat-grid hit index whose attack lead has been reached at [posMs]. */
    @JvmStatic
    fun hitIndex(posMs: Double, originMs: Double, cycleMs: Double, attackMs: Double): Long =
        floor((posMs + attackMs - originMs) / cycleMs).toLong()

    /** Hit time in song position for one beat-grid index. */
    @JvmStatic
    fun hitTime(originMs: Double, cycleMs: Double, index: Long): Double = originMs + index * cycleMs

    /** Event state and critically damped output follower. Not thread-safe. */
    class Envelope {
        private val times = DoubleArray(MAX_EVENTS)
        private val peaks = FloatArray(MAX_EVENTS)
        private var count = 0
        private var lastSampleMs = Double.NaN
        private var y = 0.0
        private var v = 0.0

        fun reset() {
            count = 0
            lastSampleMs = Double.NaN
            y = 0.0
            v = 0.0
        }

        fun eventCount(): Int = count

        /** Adds one hit, merging it into the previous event when closer than MERGE_MS. */
        fun addEvent(timeMs: Double, peak: Float) {
            val p = max(0f, min(1f, peak))
            if (count > 0 && timeMs - times[count - 1] < MERGE_MS) {
                if (p > peaks[count - 1]) peaks[count - 1] = p
                return
            }
            if (count == MAX_EVENTS) {
                System.arraycopy(times, 1, times, 0, MAX_EVENTS - 1)
                System.arraycopy(peaks, 1, peaks, 0, MAX_EVENTS - 1)
                count = MAX_EVENTS - 1
            }
            times[count] = timeMs
            peaks[count] = p
            count++
        }

        /** Target value before damping: continuous floor plus the strongest live event. */
        fun target(posMs: Double, floor: Float): Double {
            var lift = 0.0
            for (i in 0 until count) {
                val liftHere = (peaks[i] - floor) * eventEnv(posMs, times[i])
                if (liftHere > lift) lift = liftHere
            }
            return max(0.0, min(1.0, floor + lift))
        }

        /** Advances to [posMs] and returns the smoothed 0..1 pulse value. */
        fun advance(posMs: Double, floor: Float): Float {
            val base = max(0f, min(1f, floor))
            if (lastSampleMs.isNaN()) {
                lastSampleMs = posMs
                y = base.toDouble()
                v = 0.0
                return base
            }
            val dt = posMs - lastSampleMs
            if (dt <= 0.0) return clamp(y)
            lastSampleMs = posMs
            val smoothTarget = target(posMs, base)
            val remaining = min(dt, 100.0)
            val steps = max(1, ceil(remaining / SUBSTEP_MS).toInt())
            val h = remaining / steps
            val omega = OMEGA / 1000.0
            for (i in 0 until steps) {
                // Exact critically damped step with a constant target over h (ms).
                val u = y - smoothTarget
                val b = v + omega * u
                val e = exp(-omega * h)
                val uh = u + b * h
                y = smoothTarget + uh * e
                v = (b - omega * uh) * e
            }
            var keep = 0
            val cutoff = posMs - RELEASE_MS - ATTACK_MS
            for (i in 0 until count) {
                if (times[i] >= cutoff) {
                    times[keep] = times[i]
                    peaks[keep] = peaks[i]
                    keep++
                }
            }
            count = keep
            if (y < 0.0) {
                y = 0.0
                v = 0.0
            } else if (y > 1.0) {
                y = 1.0
                v = 0.0
            }
            return clamp(y)
        }

        private fun clamp(value: Double): Float = max(0.0, min(1.0, value)).toFloat()
    }
}
