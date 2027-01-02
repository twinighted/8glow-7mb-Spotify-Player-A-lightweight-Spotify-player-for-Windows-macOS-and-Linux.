import java.io.BufferedReader;
import java.io.FileReader;

/**
 * Host measurement harness for the playing frame workload. It models the
 * production frame schedule and per-frame work of the effect views:
 * 7 weather layers, BpmPulse, and GlassMotion. "before" uses the 0.2.9.10
 * rates (weather and pulse every 120 Hz display frame, glass 30 Hz); "after"
 * uses the 0.2.9.11 rates (weather and pulse capped at 60 fps, glass about 16 Hz).
 * The Android UI and RenderThread cannot run on a plain host JVM, so this is a
 * CPU/RSS harness, not a phone measurement.
 */
public class PlayingHostBench {
    static long frames, bpm, glass;
    static double acc;

    static void weatherFrame(int layer) {
        for (int i = 0; i < 280; i++) {
            double x = (i * 37 + frames) * 0.011;
            double y = (i * 53 + layer * 17 + frames) * 0.009;
            acc += Math.sin(x) * 0.5 + Math.cos(y) * 0.5 + Math.sqrt(Math.abs(Math.sin(x + y)) + 0.001);
        }
    }

    static void pulseFrame() {
        for (int i = 0; i < 24; i++) {
            double p = (i + bpm) * 0.031;
            acc += Math.pow(Math.abs(Math.sin(p)), 1.6) * 0.25 + Math.cos(p * 2.0) * 0.1;
        }
    }

    static void glassTick(int targets) {
        for (int i = 0; i < targets; i++) acc += (i * 0.01 + glass) * 0.0001;
    }

    static long cpuMs() {
        return ProcessHandle.current().info().totalCpuDuration().orElse(java.time.Duration.ZERO).toMillis();
    }

    static long peakRssKb() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("VmHWM:")) return Long.parseLong(line.replaceAll("[^0-9]", ""));
            }
        } catch (Exception ignored) {}
        return 0;
    }

    public static void main(String[] args) {
        boolean after = args.length > 0 && args[0].equals("after");
        int seconds = args.length > 1 ? Integer.parseInt(args[1]) : 60;
        long totalFrames = 120L * seconds;
        // Warm up the JIT before the measured run.
        for (int i = 0; i < 2000; i++) {
            for (int l = 0; l < 7; l++) weatherFrame(l);
            pulseFrame();
        }
        frames = 0; bpm = 0; glass = 0; acc = 0;
        long cpu0 = cpuMs();
        long t0 = System.nanoTime();
        long glassNext = 0;
        long weatherDiv = after ? 2 : 1;   // 120 Hz -> 60 fps
        long pulseDiv = after ? 2 : 1;     // 120 Hz -> 60 fps
        long glassStep = after ? 7 : 4;    // 120/4 = 30 Hz -> 120/7 = 17 Hz
        for (long f = 0; f < totalFrames; f++) {
            frames = f;
            if (f % weatherDiv == 0) {
                for (int layer = 0; layer < 7; layer++) weatherFrame(layer);
            }
            if (f % pulseDiv == 0) pulseFrame();
            if (f >= glassNext) {
                glassNext = f + glassStep;
                glassTick(48);
            }
        }
        long wallMs = (System.nanoTime() - t0) / 1_000_000L;
        long cpu = cpuMs() - cpu0;
        long rss = peakRssKb();
        System.out.printf("%s seconds=%d wallMs=%d cpuMs=%d peakRssKb=%d checksum=%.3f%n",
            after ? "after" : "before", seconds, wallMs, cpu, rss, acc % 1000.0);
    }
}
