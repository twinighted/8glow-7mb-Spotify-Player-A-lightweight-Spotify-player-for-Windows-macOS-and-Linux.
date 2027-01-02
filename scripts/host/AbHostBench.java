import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Host-only AB benchmark and pulse-rule check.
 *
 * It compares a model of the 0.2.9.12 liquid-glass frame work (liquid) with a
 * model of the AB build frame work (ab). Both run the same 120 Hz schedule for
 * 20 seconds: one weather layer, pulse updates, dock and mini player glass work,
 * fog and the scroll/track backdrop captures.
 *
 * Host limits: this runs on a plain host JVM. It does NOT run Android Views,
 * RenderThread, SurfaceFlinger or the GPU. The AGSL lens pixel work and real
 * frame pacing cannot be measured here. CPU, wall time, allocation and RSS are
 * host proxies only.
 *
 * The pulse section checks the AB envelope rules: beat-grid hits stay locked to
 * the map at 60, 90, 120, 144 and 165 Hz (so 600 BPM keeps every beat), extra
 * kick/drop hits closer than 100 ms to another hit or the next beat merge,
 * attack is about 30 to 50 ms, release about 140 to 220 ms and a continuous
 * baseline stays above zero. Constants mirror BpmPulse.kt.
 */
public class AbHostBench {
    static long frames, bpm, glass, sink;
    static double acc;
    static double oldPulseValue;
    static Object keepList;
    static Object keepString;
    static int modelledAllocs;

    static void weatherFrame(int layer) {
        for (int i = 0; i < 280; i++) {
            double x = (i * 37 + frames) * 0.011;
            double y = (i * 53 + layer * 17 + frames) * 0.009;
            acc += Math.sin(x) * 0.5 + Math.cos(y) * 0.5 + Math.sqrt(Math.abs(Math.sin(x + y)) + 0.001);
        }
    }

    /** Old default map pulse: linear beat wave, map gain and per-frame float smoothing. */
    static void pulseOldFrame() {
        double phase = ((frames * bpm / 120.0) % 1.0);
        double tri = Math.min(phase, 1.0 - phase);
        double w = 1.0 - 2.0 * tri;
        double energy = 0.70 + 0.30 * ((frames % 60) / 60.0);
        double next = 0.06 + (1.0 - 0.06) * w * energy;
        oldPulseValue += (next - oldPulseValue) * 0.70;
        acc += oldPulseValue;
    }

    /** AB envelope math: beat check, two multiplications, one exp step and the value update. */
    static double newPulseValue;
    static void pulseNewFrame() {
        double dt = 8.333333;
        long beat = (long) (frames * bpm / 120.0);
        double target = (beat % 2 == 0) ? 0.86 : 0.10;
        double tau = target > newPulseValue ? ATTACK_TAU_MS : RELEASE_TAU_MS;
        double alpha = 1.0 - Math.exp(-dt / tau);
        newPulseValue += (target - newPulseValue) * alpha;
        acc += newPulseValue;
    }

    /** Old mini/dock CPU work: list mapping, text ellipsize strings and lens uniform setup. */
    static void glassOldFrame() {
        int total = 0;
        for (int k = 0; k < 8; k++) {
            ArrayList<Integer> mapped = new ArrayList<Integer>(4);
            for (int i = 0; i < 4; i++) mapped.add(Integer.valueOf(i));
            keepList = mapped;
            total += mapped.size();
        }
        String title = "Song title";
        String artist = "Artist name";
        String t = title.substring(0, Math.min(10, title.length())) + "\u2026";
        String a = artist.substring(0, Math.min(10, artist.length())) + "\u2026";
        keepString = t + a;
        total += t.length() + a.length();
        // Two lenses: matrix reset and six shader uniform writes per lens.
        for (int l = 0; l < 2; l++) {
            glass += 1;
            for (int u = 0; u < 6; u++) acc += (u + glass) * 0.0001;
        }
        sink += total;
        modelledAllocs += 10;
    }

    /** AB glass work: cached arrays, cached text, cached shaders; no per-frame allocations. */
    static void glassNewFrame() {
        int total = 4 + 12 + 11;
        // Extra cached top-edge, fog and wet-glass draws on the dock and mini pill.
        for (int l = 0; l < 2; l++) {
            glass += 1;
            acc += (l + glass) * 0.0001;
        }
        sink += total;
    }

    /** Old fog: full-width gradient rect, four wisps and a second fog pass in wet glass. */
    static void fogOldFrame() {
        for (int i = 0; i < 160; i++) {
            acc += Math.sin((i + frames) * 0.017) * 0.25;
        }
    }

    /** AB fog: only inside the dock pill (gradient plus three clipped wisps). */
    static void fogNewFrame() {
        for (int i = 0; i < 12; i++) {
            acc += Math.sin((i + frames) * 0.017) * 0.25;
        }
    }

    /** Old backdrop captures for mini and dock: two captures every 5 seconds. */
    static void snapshotOldFrame() {
        if (frames % 600 == 0) {
            for (int i = 0; i < 240; i++) acc += Math.cos((i + frames) * 0.013);
        }
    }

    static long cpuMs() {
        return ProcessHandle.current().info().totalCpuDuration().orElse(java.time.Duration.ZERO).toMillis();
    }

    static long peakRssKb() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("VmHWM:")) return Long.parseLong(line.replaceAll("[^0-9]", ""));
            }
        } catch (Exception ignored) {}
        return 0;
    }

    static long allocatedBytes() {
        try {
            java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            if (bean instanceof com.sun.management.ThreadMXBean) {
                return ((com.sun.management.ThreadMXBean) bean).getCurrentThreadAllocatedBytes();
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    static void runMode(String mode, int seconds) {
        frames = 0; bpm = 0; glass = 0; acc = 0; sink = 0; modelledAllocs = 0; oldPulseValue = 0;
        // Warm up both models.
        for (int i = 0; i < 2000; i++) {
            weatherFrame(0); pulseOldFrame(); pulseNewFrame();
            glassOldFrame(); glassNewFrame(); fogOldFrame(); fogNewFrame(); snapshotOldFrame();
        }
        frames = 0; bpm = 0; glass = 0; acc = 0; sink = 0; modelledAllocs = 0; oldPulseValue = 0; newPulseValue = 0;
        long cpu0 = cpuMs();
        long alloc0 = allocatedBytes();
        long t0 = System.nanoTime();
        long totalFrames = 120L * seconds;
        boolean liquid = mode.equals("liquid");
        for (long f = 0; f < totalFrames; f++) {
            frames = f;
            bpm = 120 + (f % 100);
            weatherFrame(0);
            if (liquid) {
                pulseOldFrame();
                glassOldFrame();
                fogOldFrame();
                snapshotOldFrame();
            } else {
                pulseNewFrame();
                glassNewFrame();
                fogNewFrame();
            }
        }
        long wallMs = (System.nanoTime() - t0) / 1_000_000L;
        long cpu = cpuMs() - cpu0;
        long allocKb = (allocatedBytes() - alloc0) / 1024L;
        long rss = peakRssKb();
        System.out.printf(Locale.ROOT,
            "%s seconds=%d frames=%d wallMs=%d cpuMs=%d peakRssKb=%d allocKb=%d modelledAllocs=%d checksum=%.3f%n",
            mode, seconds, totalFrames, wallMs, cpu, rss, allocKb, modelledAllocs, acc % 1000.0);
    }

    // ---- AB pulse envelope model (same rules and constants as BpmPulse.kt) ----
    static final double HIT_MERGE_MS = 100.0;
    static final double ATTACK_TAU_MS = 18.0;
    static final double RELEASE_TAU_MS = 70.0;
    static final double HOLD_MS = 45.0;
    static final double BASE_FLOOR = 0.08;

    static class PulseModel {
        double value = 0.0;
        double envTarget = 0.0;
        double holdUntil = Double.NEGATIVE_INFINITY;
        long lastBeat = Long.MIN_VALUE;
        long lastPos = Long.MIN_VALUE;
        long lastHitPos = Long.MIN_VALUE;
        long lastAcceptedPos = Long.MIN_VALUE;
        long accepted = 0;
        long extraAccepted = 0;
        long minAcceptedGap = Long.MAX_VALUE;

        void accept(long posMs, double candidate) {
            envTarget = candidate;
            holdUntil = posMs + HOLD_MS;
            if (lastAcceptedPos != Long.MIN_VALUE) {
                minAcceptedGap = Math.min(minAcceptedGap, posMs - lastAcceptedPos);
            }
            lastAcceptedPos = posMs;
            lastHitPos = posMs;
            accepted++;
        }

        /** Beat-grid hits are authoritative and always accepted. */
        void offerBeat(long posMs, double candidate) {
            accept(posMs, candidate);
        }

        /** Kick/drop extras merge if another hit or the next beat is closer than 100 ms. */
        boolean offerExtra(long posMs, double candidate, double timeToNextBeatMs) {
            boolean gapOk = lastHitPos == Long.MIN_VALUE || posMs < lastHitPos ||
                posMs - lastHitPos >= (long) HIT_MERGE_MS;
            if (!gapOk || timeToNextBeatMs < HIT_MERGE_MS) return false;
            accept(posMs, candidate);
            extraAccepted++;
            return true;
        }

        double step(long posMs, double dtMs, double bpm, double phaseMs, double amp, double floor) {
            if (lastPos != Long.MIN_VALUE && posMs < lastPos - 120) {
                lastBeat = Long.MIN_VALUE;
                lastHitPos = Long.MIN_VALUE;
                holdUntil = Double.NEGATIVE_INFINITY;
                envTarget = 0.0;
            }
            lastPos = posMs;
            double beatMs = 60000.0 / bpm;
            double beats = (posMs - phaseMs) / beatMs;
            double beatFloor = Math.floor(beats);
            long beatIndex = (long) beatFloor;
            double frac = beats - beatFloor;
            boolean beatHit = false;
            if (lastBeat == Long.MIN_VALUE) {
                lastBeat = beatIndex;
                beatHit = frac < 0.10;
            } else if (beatIndex > lastBeat) {
                long jump = beatIndex - lastBeat;
                lastBeat = beatIndex;
                beatHit = jump == 1 || frac < 0.10;
            } else if (beatIndex < lastBeat) {
                lastBeat = beatIndex;
                beatHit = frac < 0.10;
            }
            if (beatHit) offerBeat(posMs, floor + (1.0 - floor) * amp);
            double target = posMs < holdUntil ? envTarget : floor;
            double tau = target > value ? ATTACK_TAU_MS : RELEASE_TAU_MS;
            double alpha = 1.0 - Math.exp(-dtMs / tau);
            value += (target - value) * alpha;
            return value;
        }
    }

    static void fail(String msg) {
        System.out.println("FAIL pulse rule: " + msg);
        System.exit(1);
    }

    static void checkPulseRules() {
        // 1) 60 BPM hits: measure the second pulse after the baseline is established.
        double floor = BASE_FLOOR;
        int total = 120 * 2;
        double[] vals = new double[total];
        PulseModel slow = new PulseModel();
        int lastF = 0;
        for (int f = 0; f < total; f++) {
            long pos = Math.round(f * 1000.0 / 120.0);
            vals[f] = slow.step(pos, 1000.0 / 120.0, 60.0, 0.0, 0.9, floor);
            lastF = f;
            if (pos > 1600) break;
        }
        double base = floor;
        for (int f = 0; f <= lastF; f++) {
            long pos = Math.round(f * 1000.0 / 120.0);
            if (pos >= 850 && pos <= 950) base = Math.max(base, vals[f]);
        }
        double pk = 0.0;
        long peakAt = 0;
        for (int f = 0; f <= lastF; f++) {
            long pos = Math.round(f * 1000.0 / 120.0);
            if (pos >= 1000 && pos < 1250 && vals[f] > pk) { pk = vals[f]; peakAt = pos; }
        }
        long rise = -1, fall = -1;
        for (int f = 0; f <= lastF; f++) {
            long pos = Math.round(f * 1000.0 / 120.0);
            if (pos >= 1000 && pos <= peakAt && rise < 0 && vals[f] >= base + 0.9 * (pk - base)) rise = pos - 1000;
            if (pos >= peakAt && fall < 0 && vals[f] <= base + 0.1 * (pk - base)) fall = pos - peakAt;
        }
        if (rise < 30 || rise > 50) fail("attack 90% time " + rise + " ms is outside 30-50 ms");
        if (fall < 140 || fall > 220) fail("release 90% time " + fall + " ms is outside 140-220 ms");
        System.out.printf(Locale.ROOT,
            "PASS pulse envelope: attack90=%d ms release90=%d ms baseline=%.3f peak=%.3f%n", rise, fall, base, pk);

        // 2) 600 BPM at 60, 90, 120, 144 and 165 Hz: every beat must stay accepted.
        int[] rates = {60, 90, 120, 144, 165};
        for (int rate : rates) {
            PulseModel fast = new PulseModel();
            double frameMs = 1000.0 / rate;
            double fastMin = 1.0;
            double fastMax = 0.0;
            long lastHit = -1;
            long maxHitGap = 0;
            long minHitGap = Long.MAX_VALUE;
            long maxBeatSlip = 0;
            long lastPos = 0;
            for (int f = 0; f < rate * 5; f++) {
                long pos = Math.round(f * 1000.0 / rate);
                lastPos = pos;
                long before = fast.accepted;
                double v = fast.step(pos, frameMs, 600.0, 0.0, 0.9, floor);
                if (fast.accepted > before) {
                    if (lastHit >= 0) {
                        maxHitGap = Math.max(maxHitGap, pos - lastHit);
                        minHitGap = Math.min(minHitGap, pos - lastHit);
                    }
                    lastHit = pos;
                    long nearestBeat = Math.round(pos / 100.0) * 100L;
                    maxBeatSlip = Math.max(maxBeatSlip, Math.abs(pos - nearestBeat));
                }
                if (pos >= 400) { fastMin = Math.min(fastMin, v); fastMax = Math.max(fastMax, v); }
            }
            long expectedBeats = 1 + lastPos / 100;
            if (Math.abs(fast.accepted - expectedBeats) > 1) {
                fail(rate + " Hz 600 BPM lost beats: accepted=" + fast.accepted + " expected=" + expectedBeats);
            }
            if (maxHitGap > 100 + frameMs + 1.0) fail(rate + " Hz 600 BPM hit gap too long: " + maxHitGap + " ms");
            if (minHitGap < 100 - frameMs - 1.0) fail(rate + " Hz 600 BPM hit gap too short: " + minHitGap + " ms");
            if (maxBeatSlip > frameMs + 1.0) fail(rate + " Hz 600 BPM hit drifted from map beat: " + maxBeatSlip + " ms");
            if (fastMin < 0.25) fail(rate + " Hz 600 BPM dropped too low: min=" + fastMin);
            if (fastMax - fastMin < 0.10) fail(rate + " Hz 600 BPM flattened out: range=" + (fastMax - fastMin));
            System.out.printf(Locale.ROOT,
                "PASS 600 BPM @%d Hz: hits=%d gaps=%d..%d ms beatSlip<=%d ms value=%.3f..%.3f%n",
                rate, fast.accepted, minHitGap, maxHitGap, maxBeatSlip, fastMin, fastMax);
        }

        // 3) Kick/drop extras: dense hits closer than 100 ms merge, near-beat extras merge.
        PulseModel dense = new PulseModel();
        for (long pos = 0; pos <= 1000; pos += 20) dense.offerExtra(pos, 0.9, 1000.0);
        if (dense.minAcceptedGap < 100) fail("dense hits merged less than 100 ms: " + dense.minAcceptedGap);
        if (dense.accepted != 11) fail("dense extras accepted " + dense.accepted + ", expected 11");
        PulseModel nearBeat = new PulseModel();
        nearBeat.offerBeat(0, 0.9);
        if (nearBeat.offerExtra(40, 0.95, 60)) fail("extra 40 ms before the next beat was not merged");
        if (!nearBeat.offerExtra(120, 0.95, 400)) fail("clear extra between beats was rejected");
        System.out.printf(Locale.ROOT,
            "PASS merge rule: 51 extras at 20 ms became %d pulses (min gap %d ms); extra 40 ms before beat merged, 120 ms extra accepted%n",
            dense.accepted, dense.minAcceptedGap);

        // 4) Quiet part rests but keeps a continuous positive value.
        PulseModel quiet = new PulseModel();
        double quietMin = 1.0, quietPeak = 0.0;
        for (int f = 0; f < 120 * 2; f++) {
            long pos = Math.round(f * 1000.0 / 120.0);
            double v = quiet.step(pos, 1000.0 / 120.0, 120.0, 0.0, 0.14, 0.02);
            if (pos > 100) { quietMin = Math.min(quietMin, v); quietPeak = Math.max(quietPeak, v); }
        }
        if (quietMin < 0.015 || quietPeak > pk * 0.5) fail("quiet part did not rest cleanly: " + quietMin + ".." + quietPeak);
        System.out.printf(Locale.ROOT, "PASS quiet part: value=%.3f..%.3f (normal peak %.3f)%n", quietMin, quietPeak, pk);
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "all";
        int seconds = args.length > 1 ? Integer.parseInt(args[1]) : 20;
        if (mode.equals("all") || mode.equals("pulse")) checkPulseRules();
        if (mode.equals("all") || mode.equals("liquid")) runMode("liquid", seconds);
        if (mode.equals("all") || mode.equals("ab")) runMode("ab", seconds);
    }
}
