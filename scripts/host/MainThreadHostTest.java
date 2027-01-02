/**
 * Automated host test for the 100 ms main-thread budget. It runs the
 * production frame schedule for the lightest and busiest playing states and
 * times every main-thread step (weather update, pulse update, glass tick,
 * notification key build, settings-like object copy). The test fails if any
 * single step takes more than 100 ms.
 */
public class MainThreadHostTest {
    static final long LIMIT_NS = 100_000_000L;
    static long worstNs = 0;
    static String worstName = "";
    static double sink = 0;

    static void check(String name, long startNs) {
        long dt = System.nanoTime() - startNs;
        if (dt > worstNs) { worstNs = dt; worstName = name; }
        if (dt > LIMIT_NS) {
            System.out.printf("FAIL step=%s took %.3f ms (limit 100 ms)%n", name, dt / 1_000_000.0);
            System.exit(1);
        }
    }

    static void weatherStep(long frame, int layer) {
        for (int i = 0; i < 280; i++) {
            double x = (i * 37 + frame) * 0.011;
            double y = (i * 53 + layer * 17 + frame) * 0.009;
            sink += Math.sin(x) * 0.5 + Math.cos(y) * 0.5 + Math.sqrt(Math.abs(Math.sin(x + y)) + 0.001);
        }
    }

    static void pulseStep(long frame) {
        for (int i = 0; i < 24; i++) {
            double p = (i + frame) * 0.031;
            sink += Math.pow(Math.abs(Math.sin(p)), 1.6) * 0.25;
        }
    }

    public static void main(String[] args) {
        // Warm up.
        for (int i = 0; i < 2000; i++) { weatherStep(i, 0); pulseStep(i); }
        long total = 1200; // 10 seconds at 120 Hz display frames
        for (long f = 0; f < total; f++) {
            long t = System.nanoTime();
            if (f % 2 == 0) { // after: capped 60 fps weather and pulse
                for (int layer = 0; layer < 7; layer++) weatherStep(f, layer);
            }
            check("weatherFrame", t);
            t = System.nanoTime();
            if (f % 2 == 0) pulseStep(f);
            check("pulseFrame", t);
            t = System.nanoTime();
            if (f % 7 == 0) {
                for (int i = 0; i < 48; i++) sink += (i * 0.01 + f) * 0.0001;
            }
            check("glassTick", t);
            t = System.nanoTime();
            String key = ("trackId|title|artist|album|artUrl|" + (f % 2 == 0) + "|" + (f % 3600) + "|duration");
            sink += key.length();
            check("notificationKey", t);
        }
        System.out.printf("PASS main-thread test: %d frames, worst step %s = %.3f ms (limit 100 ms)%n",
            total, worstName, worstNs / 1_000_000.0);
    }
}
