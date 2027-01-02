package io.github.twinighted.rustifymobile.ui

import kotlin.math.floor

/**
 * Whole-track pulse timing map saved per song by the Rust scanner.
 * It holds the fractional tempo, beat origin, per-beat energy, quiet beats,
 * drops and strong low hits. A few KB of plain text, parsed once per track.
 */
class PulseMap(
    val bpm: Float,
    val phaseMs: Float,
    val durationMs: Long,
    energy: IntArray,
    private val quiet: BooleanArray,
    drops: List<Pair<Long, Float>>,
    kicks: List<Pair<Long, Float>>
) {
    /** Beat length in ms, computed once per map instead of on every frame. */
    val beatMs: Double = 60_000.0 / bpm.coerceAtLeast(1f).toDouble()
    /** Reciprocal beat length for allocation-free, division-free per-frame lookups. */
    val invBeatMs: Double = 1.0 / beatMs
    /** Per-beat energy already scaled to 0..1, so lookups do no division. */
    private val energyLevels = FloatArray(energy.size) { energy[it] / 9f }
    private val dropTimes = LongArray(drops.size) { drops[it].first }
    private val dropLevels = FloatArray(drops.size) { drops[it].second }
    private val kickTimes = LongArray(kicks.size) { kicks[it].first }
    private val kickLevels = FloatArray(kicks.size) { kicks[it].second }

    /** Counts for the logging edition: beats, quiet beats, strong kicks and drops found in this map. */
    val beatCount: Int get() = energyLevels.size
    val quietCount: Int get() = quiet.count { it }
    val kickCount: Int get() = kickTimes.size
    val dropCount: Int get() = dropTimes.size

    private fun lowerBound(times: LongArray, value: Long): Int {
        var lo = 0
        var hi = times.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (times[mid] < value) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Smoothly interpolated energy (0..1) of the beat around this position. */
    fun energyAt(positionMs: Double): Float {
        if (energyLevels.isEmpty()) return 0.5f
        val f = (positionMs - phaseMs) * invBeatMs
        val k = floor(f).toInt()
        val frac = (f - k).toFloat()
        val a = slotEnergy(k)
        val b = slotEnergy(k + 1)
        val t = frac * frac * (3f - 2f * frac)
        return a + (b - a) * t
    }

    /** Smooth quiet mask: 1 in quiet sections, 0 in normal parts. */
    fun quietAt(positionMs: Double): Float {
        if (quiet.isEmpty()) return 0f
        val f = (positionMs - phaseMs) * invBeatMs
        val k = floor(f).toInt()
        val frac = (f - k).toFloat()
        val a = if (slotQuiet(k)) 1f else 0f
        val b = if (slotQuiet(k + 1)) 1f else 0f
        val t = frac * frac * (3f - 2f * frac)
        return a + (b - a) * t
    }

    private fun slotEnergy(index: Int): Float {
        if (index < 0) return energyLevels[0]
        if (index >= energyLevels.size) return energyLevels[energyLevels.size - 1]
        return energyLevels[index]
    }

    private fun slotQuiet(index: Int): Boolean {
        if (index < 0) return quiet.first()
        if (index >= quiet.size) return quiet.last()
        return quiet[index]
    }

    /** Strongest drop accent near this position, smooth 40 ms rise and 420 ms fall. */
    fun dropAt(positionMs: Double): Float {
        if (dropTimes.isEmpty()) return 0f
        var best = 0f
        val pos = positionMs.toLong()
        var i = lowerBound(dropTimes, pos - 460)
        while (i < dropTimes.size && dropTimes[i] <= pos + 40) {
            val dt = positionMs - dropTimes[i].toDouble()
            if (dt >= -40.0 && dt <= 460.0) {
                val env = if (dt <= 0.0) (1f + dt.toFloat() / 40f).coerceIn(0f, 1f)
                else {
                    val x = (dt / 460.0).toFloat()
                    val fade = 1f - x
                    fade * fade
                }
                val v = dropLevels[i] * env
                if (v > best) best = v
            }
            i++
        }
        return best
    }

    /** Strong low hit accent, smooth 15 ms rise and 110 ms fall. */
    fun kickAt(positionMs: Double): Float {
        if (kickTimes.isEmpty()) return 0f
        var best = 0f
        val pos = positionMs.toLong()
        var i = lowerBound(kickTimes, pos - 130)
        while (i < kickTimes.size && kickTimes[i] <= pos + 15) {
            val dt = positionMs - kickTimes[i].toDouble()
            if (dt >= -15.0 && dt <= 130.0) {
                val env = if (dt <= 0.0) (1f + dt.toFloat() / 15f).coerceIn(0f, 1f)
                else {
                    val x = (dt / 130.0).toFloat()
                    val fade = 1f - x
                    fade * fade
                }
                val v = kickLevels[i] * env
                if (v > best) best = v
            }
            i++
        }
        return best
    }

    companion object {
        /** Parses the compact text map from the Rust scanner. Returns null for old or bad data. */
        fun parse(text: String?): PulseMap? {
            if (text.isNullOrBlank()) return null
            var bpm = 0f
            var phase = 0f
            var slot = 0f
            var duration = 0L
            var energy = ""
            var quiet = ""
            val drops = ArrayList<Pair<Long, Float>>()
            val kicks = ArrayList<Pair<Long, Float>>()
            val lines = text.lineSequence()
            if (lines.firstOrNull() != "RUSTIFY_TIMING_V1") return null
            for (line in lines.drop(1)) {
                val at = line.indexOf('=')
                if (at <= 0) continue
                val key = line.substring(0, at)
                val value = line.substring(at + 1).trim()
                when (key) {
                    "bpm" -> bpm = value.toFloatOrNull() ?: return null
                    "phase" -> phase = value.toFloatOrNull() ?: return null
                    "slot" -> slot = value.toFloatOrNull() ?: return null
                    "duration" -> duration = value.toLongOrNull() ?: return null
                    "energy" -> energy = value
                    "quiet" -> quiet = value
                    "drops" -> parseEvents(value, drops)
                    "kicks" -> parseEvents(value, kicks)
                }
            }
            if (!bpm.isFinite() || bpm < 40f || bpm > 600f) return null
            if (!slot.isFinite() || slot <= 0f) return null
            if (energy.isEmpty() || energy.length != quiet.length) return null
            val energyArray = IntArray(energy.length) { i -> (energy[i] - '0').coerceIn(0, 9) }
            val quietArray = BooleanArray(quiet.length) { i -> quiet[i] == '1' }
            return PulseMap(bpm, phase, duration, energyArray, quietArray, drops, kicks)
        }

        private fun parseEvents(text: String, out: MutableList<Pair<Long, Float>>) {
            for (item in text.split(',')) {
                if (item.isEmpty()) continue
                val at = item.indexOf(':')
                if (at <= 0) continue
                val t = item.substring(0, at).toLongOrNull() ?: continue
                val s = item.substring(at + 1).toFloatOrNull() ?: continue
                out.add(t to (s / 9f).coerceIn(0f, 1f))
            }
        }
    }
}
