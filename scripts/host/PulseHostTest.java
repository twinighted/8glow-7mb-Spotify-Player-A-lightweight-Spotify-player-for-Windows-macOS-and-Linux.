import io.github.twinighted.rustifymobile.ui.PulseMath;
import java.util.ArrayList;
import java.util.List;

/**
 * Host test for the production pulse envelope. It compares the old continuous
 * wave value with the 0.2.9.13 event envelope at 120 Hz for regular tempos and
 * irregular breakcore patterns. Plain JVM only: no Android views or audio.
 */
public class PulseHostTest {
    static final double FRAME_MS = 1000.0 / 120.0;
    static final float FLOOR = 0.06f;
    static final double[] TEMPOS = {120, 180, 240, 300, 600};

    static double shapeOld(double phase, double bpm, boolean linear) {
        double p = Math.max(0.0, Math.min(1.0, phase));
        if (linear) {
            double tri = Math.min(p, 1.0 - p);
            return Math.max(0.0, Math.min(1.0, 1.0 - 2.0 * tri));
        }
        double env = Math.max(0.0, Math.min(1.0, 0.5 + 0.5 * Math.cos(2.0 * Math.PI * p)));
        env = env * env * (3.0 - 2.0 * env);
        double exp;
        if (bpm <= 90.0) exp = 0.78;
        else if (bpm >= 170.0) exp = 1.55;
        else exp = 0.78 + ((bpm - 90.0) / 80.0) * (1.55 - 0.78);
        return env <= 0.0 ? 0.0 : Math.pow(env, exp);
    }

    static final class Result {
        double maxDrop, maxStep, minHighRun, maxSyncError, minPeak, maxPeak;
        boolean hasFullDrop;
    }

    static Result simulate(double bpm, boolean linear, double[] irregularHits, int seconds) {
        Result r = new Result();
        double duration = seconds * 1000.0;
        double beatMs = 60_000.0 / bpm;
        double cycleMs = linear ? beatMs : beatMs * 2.0;
        boolean irregular = irregularHits != null;
        double[] events = irregular ? irregularHits : gridEvents(cycleMs, cycleMs, duration - 300.0);
        boolean[] used = new boolean[events.length];

        PulseMath.Envelope env = new PulseMath.Envelope();
        double oldValue = 0.0;
        double prevNew = -1.0, prevOld = -1.0;
        int highFrames = 0;
        r.minHighRun = Double.MAX_VALUE;
        r.minPeak = 1.0;

        double[] newVals = new double[(int) (duration / FRAME_MS) + 1];
        double[] oldVals = new double[newVals.length];
        int nextEvent = 0;
        for (int f = 0; f < newVals.length; f++) {
            double t = f * FRAME_MS;
            // Old continuous phase pulse, with the 0.2.9.12 per-frame filter.
            double cycles = t / cycleMs;
            double phase = cycles - Math.floor(cycles);
            double shaped = shapeOld(phase, bpm, linear);
            double oldNext = FLOOR + (1.0 - FLOOR) * shaped;
            oldValue += (oldNext - oldValue) * 0.70;
            oldVals[f] = oldValue;

            // New event pulse: add hits when the 35 ms attack lead is reached.
            while (nextEvent < events.length && t + PulseMath.ATTACK_MS >= events[nextEvent]) {
                if (!used[nextEvent]) {
                    float peak = 0.85f + 0.15f * (float) ((nextEvent * 37) % 11) / 10f;
                    env.addEvent(events[nextEvent], peak);
                    used[nextEvent] = true;
                }
                nextEvent++;
            }
            float val = env.advance(t, FLOOR);
            newVals[f] = val;
            if (prevNew >= 0.0) {
                double step = Math.abs(val - prevNew);
                if (step > r.maxStep) r.maxStep = step;
                if (prevNew - val > r.maxDrop) r.maxDrop = prevNew - val;
                if (prevNew > 0.6 && val < 0.35) r.hasFullDrop = true;
            }
            prevNew = val;
            if (prevOld >= 0.0) {
                double oldStep = Math.abs(oldValue - prevOld);
                // Old metrics are reported through oldVals below, keep maxStep for new.
                if (false) r.minPeak += oldStep;
            }
            prevOld = oldValue;
        }

        // Old-vs-new before numbers: old max drop, min high run and sync error.
        double oldDrop = 0.0;
        boolean oldFull = false;
        double oldMinHigh = Double.MAX_VALUE;
        int oldHighFrames = 0;
        for (int f = 1; f < oldVals.length; f++) {
            double d = oldVals[f - 1] - oldVals[f];
            if (d > oldDrop) oldDrop = d;
            if (oldVals[f - 1] > 0.6 && oldVals[f] < 0.35) oldFull = true;
            if (oldVals[f] >= FLOOR + 0.15 * (1.0 - FLOOR)) {
                oldHighFrames++;
            } else {
                if (oldHighFrames > 0) oldMinHigh = Math.min(oldMinHigh, oldHighFrames * FRAME_MS);
                oldHighFrames = 0;
            }
        }
        if (oldHighFrames > 0) oldMinHigh = Math.min(oldMinHigh, oldHighFrames * FRAME_MS);
        if (oldMinHigh == Double.MAX_VALUE) oldMinHigh = 0.0;
        double oldSync = 0.0;
        if (!irregular) {
            for (int e = 0; e < events.length; e++) {
                double ev = events[e];
                if (ev + 80 > duration) break;
                int start = (int) Math.floor((ev - PulseMath.ATTACK_MS) / FRAME_MS);
                int end = (int) Math.ceil((ev + 80.0) / FRAME_MS);
                double best = -1.0;
                double bestT = ev;
                for (int f = Math.max(0, start); f <= Math.min(oldVals.length - 1, end); f++) {
                    if (oldVals[f] > best) {
                        best = oldVals[f];
                        bestT = f * FRAME_MS;
                    }
                }
                oldSync = Math.max(oldSync, Math.abs(bestT - ev));
            }
        }
        r.minPeak = 1.0;
        for (int f = 0; f < newVals.length; f++) {
            if (newVals[f] < r.minPeak) r.minPeak = newVals[f];
            if (newVals[f] > r.maxPeak) r.maxPeak = newVals[f];
            if (newVals[f] >= FLOOR + 0.15 * (1.0 - FLOOR)) {
                highFrames++;
            } else {
                if (highFrames > 0) r.minHighRun = Math.min(r.minHighRun, highFrames * FRAME_MS);
                highFrames = 0;
            }
        }
        if (highFrames > 0) r.minHighRun = Math.min(r.minHighRun, highFrames * FRAME_MS);
        if (r.minHighRun == Double.MAX_VALUE) r.minHighRun = 0.0;

        // Sync: find each regular event's peak in the following 70 ms and compare.
        if (!irregular) {
            for (int e = 0; e < events.length; e++) {
                double ev = events[e];
                if (ev + 80 > duration) break;
                int start = (int) Math.floor((ev - PulseMath.ATTACK_MS) / FRAME_MS);
                int end = (int) Math.ceil((ev + 80.0) / FRAME_MS);
                double best = -1.0;
                double bestT = ev;
                for (int f = Math.max(0, start); f <= Math.min(newVals.length - 1, end); f++) {
                    if (newVals[f] > best) {
                        best = newVals[f];
                        bestT = f * FRAME_MS;
                    }
                }
                double err = Math.abs(bestT - ev);
                if (err > r.maxSyncError) r.maxSyncError = err;
            }
        }
        // Stash old metrics encoded in unused fields via extra arrays for printing.
        oldStats[0] = oldDrop;
        oldStats[1] = oldFull ? 1 : 0;
        oldStats[2] = oldMinHigh;
        oldStats[3] = oldSync;
        return r;
    }

    static final double[] oldStats = new double[4];

    static double[] gridEvents(double start, double cycle, double end) {
        List<Double> list = new ArrayList<>();
        for (double t = start; t <= end + 1e-6; t += cycle) list.add(t);
        double[] out = new double[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    static double[] irregularEvents() {
        // Fast breakcore bursts: 60..210 ms gaps, with several hits under 100 ms.
        double[] gaps = {
            70, 80, 140, 55, 90, 210, 65, 75, 185, 45, 95, 130, 60, 80, 200,
            70, 180, 55, 85, 240, 65, 90, 120, 50, 75, 190, 60, 220
        };
        List<Double> list = new ArrayList<>();
        double t = 0.0;
        for (double gap : gaps) {
            t += gap;
            list.add(t);
        }
        double[] out = new double[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    static void fail(String msg) {
        System.err.println("FAIL " + msg);
        System.exit(1);
    }

    public static void main(String[] args) {
        double worstDrop = 0, worstSync = 0, minRun = Double.MAX_VALUE;
        System.out.println("tempo style   oldDrop oldMinRun oldSync  newDrop newStep newMinRun newSync  newMin newMax");
        for (double bpm : TEMPOS) {
            for (boolean linear : new boolean[]{true, false}) {
                Result r = simulate(bpm, linear, null, 5);
                System.out.printf("%5.0f %-6s  %7.3f %7.1fms %6.1fms  %7.3f %7.3f %8.1fms %6.1fms  %.3f  %.3f%n",
                    bpm, linear ? "linear" : "normal", oldStats[0], oldStats[2], oldStats[3],
                    r.maxDrop, r.maxStep, r.minHighRun, r.maxSyncError, r.minPeak, r.maxPeak);
                if (r.hasFullDrop) fail("full on-to-off step at " + bpm + " BPM " + (linear ? "linear" : "normal"));
                if (r.maxDrop > 0.35) fail("large one-frame drop at " + bpm + " BPM: " + r.maxDrop);
                if (r.minHighRun < 90.0) fail("pulse too short at " + bpm + " BPM: " + r.minHighRun);
                if (r.maxSyncError > 30.0) fail("sync error too high at " + bpm + " BPM: " + r.maxSyncError);
                worstDrop = Math.max(worstDrop, r.maxDrop);
                worstSync = Math.max(worstSync, r.maxSyncError);
                minRun = Math.min(minRun, r.minHighRun);
            }
        }
        Result irregular = simulate(0, true, irregularEvents(), 5);
        System.out.printf("irregular break   oldMaxDrop=%s  newMaxDrop=%.3f  newMaxStep=%.3f  minHighRun=%.1f ms  noFullDrop=%s%n",
            "see gaps", irregular.maxDrop, irregular.maxStep, irregular.minHighRun, !irregular.hasFullDrop);
        if (irregular.hasFullDrop) fail("full on-to-off step in irregular break pattern");
        if (irregular.maxDrop > 0.35) fail("large one-frame drop in irregular pattern: " + irregular.maxDrop);

        PulseMath.Envelope merge = new PulseMath.Envelope();
        merge.addEvent(1000.0, 0.55f);
        merge.addEvent(1050.0, 1.0f);
        merge.addEvent(1099.0, 0.40f);
        if (merge.eventCount() != 1) fail("hits under 100 ms did not merge");
        PulseMath.Envelope strong = new PulseMath.Envelope();
        strong.addEvent(1000.0, 1.0f);
        merge.advance(1050.0, 0.0f);
        strong.advance(1050.0, 0.0f);
        float mergedPeak = merge.advance(1090.0, 0.0f);
        float strongPeak = strong.advance(1090.0, 0.0f);
        if (mergedPeak < 0.25f) fail("merged pulse kept a weak peak: " + mergedPeak);
        if (Math.abs(mergedPeak - strongPeak) > 1e-5) fail("merged pulse did not keep the stronger 1.0 peak");
        merge.addEvent(1201.0, 0.7f);
        if (merge.eventCount() != 2) fail("hit over 100 ms should not merge");

        System.out.printf("SUMMARY worstOneFrameDrop=%.3f worstSyncError=%.2f ms minHighRun=%.1f ms merge=100ms attack=%.0fms release=%.0fms%n",
            worstDrop, worstSync, minRun, PulseMath.ATTACK_MS, PulseMath.RELEASE_MS);
        System.out.println("PASS pulse test");
    }
}
