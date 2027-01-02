import java.io.BufferedReader;
import java.io.FileReader;

/**
 * Host measurement harness for the playing frame workload. It models the
 * production frame schedule and per-frame work of the effect views on a plain
 * host JVM. It cannot run Android Views, RenderThread, SurfaceFlinger or the
 * GPU, so every number is a CPU/RSS proxy only.
 *
 * Modes:
 *   old        0.2.9.10 style: 120 Hz weather/pulse with 7 layers, glass 30 Hz
 *   capped     0.2.9.11 style: weather/pulse at 60 fps, glass about 17 Hz
 *   foreground 0.2.9.12: 120 Hz, active weather (one), partial pulse rim,
 *              cached glass surfaces, two bending lens passes and captures
 *   release    0.2.9.13: 120 Hz pulse, weather at 60 Hz, simple glass with
 *              30 Hz idle sheen and no lens or captures
 *   background 0.2.9.13: app paused, no frames posted, no effect timers
 *   minimized  0.2.9.13: app hidden or another app on top, zero frames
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

    /** Dirty-rect pulse path: only the rim rect is redrawn, not the whole view. */
    static void pulseRimFrame() {
        for (int i = 0; i < 8; i++) {
            double p = (i + bpm) * 0.041;
            acc += Math.pow(Math.abs(Math.sin(p)), 1.6) * 0.08;
        }
    }

    static void glassTick(int targets) {
        for (int i = 0; i < targets; i++) acc += (i * 0.01 + glass) * 0.0001;
    }

    /** Model of the removed 0.2.9.12 bending lens work (two AGSL lens draws per frame). */
    static void lensFrame() {
        for (int i = 0; i < 72; i++) {
            double p = (i + frames) * 0.017;
            acc += Math.sqrt(Math.abs(Math.sin(p)) + 0.001) * 0.12 + Math.cos(p * 1.7) * 0.04;
        }
    }

    /** Model of the removed mini/dock capture draws. */
    static void captureFrame() {
        for (int i = 0; i < 420; i++) {
            double p = (i + frames) * 0.013;
            acc += Math.sin(p) * 0.08 + Math.cos(p * 0.7) * 0.05;
        }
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

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "foreground";
        int seconds = args.length > 1 ? Integer.parseInt(args[1]) : 20;
        // Warm up the JIT before the measured run.
        for (int i = 0; i < 2000; i++) {
            for (int l = 0; l < 7; l++) weatherFrame(l);
            pulseFrame();
        }
        frames = 0; bpm = 0; glass = 0; acc = 0;
        long cpu0 = cpuMs();
        long t0 = System.nanoTime();
        long performedFrames = 0;

        if (mode.equals("background") || mode.equals("minimized")) {
            // No Choreographer callbacks, no ValueAnimators, no effect timers:
            // the app main thread sleeps while audio runs in the service.
            long end = System.nanoTime() + seconds * 1_000_000_000L;
            while (System.nanoTime() < end) Thread.sleep(100);
            performedFrames = 0;
        } else {
            long totalFrames = 120L * seconds;
            long weatherDiv = (mode.equals("capped") || mode.equals("release")) ? 2 : 1;
            long pulseDiv = mode.equals("capped") ? 2 : 1;
            long glassStep = mode.equals("old") ? 4 : mode.equals("capped") ? 7 : mode.equals("release") ? 4 : 1;
            // Same active workload for every mode: one selected weather layer and
            // the same visible glass targets. Only schedule, redraw area and blur
            // path differ, matching production defaults.
            int weatherLayers = 1;
            int glassTargets = 24;
            for (long f = 0; f < totalFrames; f++) {
                frames = f;
                performedFrames++;
                if (f % weatherDiv == 0) {
                    for (int layer = 0; layer < weatherLayers; layer++) weatherFrame(layer);
                }
                if (f % pulseDiv == 0) {
                    if (mode.equals("foreground") || mode.equals("release")) pulseRimFrame(); else pulseFrame();
                }
                if (f >= 0 && (f % glassStep == 0)) {
                    glassTick(glassTargets);
                }
                if (mode.equals("foreground")) {
                    lensFrame();
                    if (f % 90 == 0) captureFrame();
                }
            }
        }
        long wallMs = (System.nanoTime() - t0) / 1_000_000L;
        long cpu = cpuMs() - cpu0;
        long rss = peakRssKb();
        System.out.printf("%s seconds=%d frames=%d wallMs=%d cpuMs=%d peakRssKb=%d checksum=%.3f%n",
            mode, seconds, performedFrames, wallMs, cpu, rss, acc % 1000.0);
    }
}
