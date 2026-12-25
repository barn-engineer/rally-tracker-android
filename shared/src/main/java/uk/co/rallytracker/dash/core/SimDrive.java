package uk.co.rallytracker.dash.core;

/**
 * A pretend car driving laps of a made-up stage, as GPS fixes: for testing the trip meter, the tracker, the AWS
 * upload and the logs at a desk. The lap is a closed, twisty loop of about 3.4 km. The speed follows the bends
 * (slower in tight ones, braking before them) up to about 130 km/h, and the car waits 20 s at the start of each
 * lap, like a stage start, so the trip meter's standstill and stage timer get exercised too.
 *
 * It starts where the device last had a real fix, or a field in Norfolk.
 */
public final class SimDrive extends Thread {
    public static final double STEP = 1.0;            // metres between track points
    public static final double VMAX = 36, ALAT = 7, ACC = 3, BRAKE = 6.5, WAIT_S = 20;

    private final double lat0, lon0;
    private final double[] x, y, heading, vlim;
    private final double lap;
    private volatile int hz;
    private final NmeaGps.Sink sink;
    private volatile boolean stopping;
    private volatile double rateHz;

    public SimDrive(double lat0, double lon0, int hz, NmeaGps.Sink sink) {
        super("sim-drive");
        setDaemon(true);
        this.lat0 = lat0;
        this.lon0 = lon0;
        this.hz = hz;
        this.sink = sink;
        // a wobbly closed loop: r(t) = R (1 + 0.22 sin 3t + 0.08 sin 7t), sampled finely, then every STEP metres
        int n = 20000;
        double[] px = new double[n + 1], py = new double[n + 1], acc = new double[n + 1];
        for (int i = 0; i <= n; i++) {
            double t = 2 * Math.PI * i / n;
            double r = 520 * (1 + 0.22 * Math.sin(3 * t) + 0.08 * Math.sin(7 * t + 1));
            px[i] = r * Math.cos(t);
            py[i] = r * Math.sin(t) * 0.8;
            if (i > 0) acc[i] = acc[i - 1] + Math.hypot(px[i] - px[i - 1], py[i] - py[i - 1]);
        }
        lap = acc[n];
        int m = (int) (lap / STEP);
        x = new double[m];
        y = new double[m];
        heading = new double[m];
        vlim = new double[m];
        int j = 0;
        for (int k = 0; k < m; k++) {
            double s = k * STEP;
            while (j < n - 1 && acc[j + 1] < s) j++;
            double f = (s - acc[j]) / Math.max(1e-9, acc[j + 1] - acc[j]);
            x[k] = px[j] + f * (px[j + 1] - px[j]);
            y[k] = py[j] + f * (py[j + 1] - py[j]);
        }
        for (int k = 0; k < m; k++) {
            int a = (k + m - 1) % m, b = (k + 1) % m;
            heading[k] = Math.atan2(y[b] - y[a], x[b] - x[a]);
        }
        // speed limit from the bend (v = sqrt(a / curvature)), looking over 10 m
        for (int k = 0; k < m; k++) {
            double h1 = heading[(k + m - 5) % m], h2 = heading[(k + 5) % m];
            double dh = Math.abs(Math.atan2(Math.sin(h2 - h1), Math.cos(h2 - h1)));
            double kappa = dh / 10.0;
            vlim[k] = kappa < 1e-6 ? VMAX : Math.min(VMAX, Math.sqrt(ALAT / kappa));
        }
        // braking before bends (backwards, twice round so the lap joins up), and accelerating out of them
        for (int pass = 0; pass < 2; pass++) {
            for (int k = 2 * m - 1; k >= 0; k--) {
                int i = k % m, nx = (k + 1) % m;
                vlim[i] = Math.min(vlim[i], Math.sqrt(vlim[nx] * vlim[nx] + 2 * BRAKE * STEP));
            }
        }
        vlim[0] = 0;                               // the start line: a standing start each lap
        for (int k = 1; k < m; k++) vlim[k] = Math.min(vlim[k], Math.sqrt(vlim[k - 1] * vlim[k - 1] + 2 * ACC * STEP));
        for (int k = m - 1; k > 0; k--) vlim[k] = Math.min(vlim[k], Math.sqrt(vlim[(k + 1) % m] * vlim[(k + 1) % m] + 2 * BRAKE * STEP));
    }

    public double lapM() { return lap; }
    public double rateHz() { return rateHz; }
    public void setHz(int h) { hz = h; }

    public void shutdown() {
        stopping = true;
        interrupt();
    }

    /** Where the car is at distance s round the lap: [x, y, heading, speed limit]. */
    public double[] at(double s) {
        int m = x.length;
        double p = ((s % lap) + lap) % lap / STEP;
        int a = (int) p % m, b = (a + 1) % m;
        double f = p - Math.floor(p);
        double hb = heading[b], ha = heading[a];
        double dh = Math.atan2(Math.sin(hb - ha), Math.cos(hb - ha));
        return new double[]{x[a] + f * (x[b] - x[a]), y[a] + f * (y[b] - y[a]), ha + f * dh, vlim[a] + f * (vlim[b] - vlim[a])};
    }

    @Override
    public void run() {
        Log.i(String.format(java.util.Locale.ROOT, "GPS: simulated drive, %.2f km laps, %d fixes a second", lap / 1000, hz));
        sink.state("no_fix", 12, "Simulated drive starting");
        double s = 0, v = 0, waited = 0;
        int laps = 0, fixes = 0;
        double t0 = Mono.now(), last = Mono.now();
        // put the start line at the point nearest (0, -r): move the track so the start is at lat0, lon0
        double[] st = at(0);
        double cosLat = Math.cos(Math.toRadians(lat0));
        while (!stopping) {
            long period = 1000L / Math.max(1, hz);
            try {
                Thread.sleep(period);
            } catch (InterruptedException e) {
                if (stopping) return;
            }
            double now = Mono.now(), dt = Math.min(1, now - last);
            last = now;
            if (waited < WAIT_S && s == 0) {
                waited += dt;
                v = 0;
            } else {
                // follow the speed limit: brake or accelerate towards it
                double lim = at(s)[3];
                double target = Math.max(lim, waited >= WAIT_S && s < 5 ? 2 : lim);
                if (v < target) v = Math.min(target, v + ACC * dt);
                else v = Math.max(target, v - BRAKE * dt);
                if (v < 1 && s > 1) v = 1;
                s += v * dt;
                if (s >= lap) {
                    laps++;
                    s = 0;
                    waited = 0;
                    v = 0;
                    Log.i("GPS: simulated drive, lap " + laps + " done");
                }
            }
            double[] p = at(s);
            double dx = p[0] - st[0], dy = p[1] - st[1];
            double lat = lat0 + dy / 111320.0, lon = lon0 + dx / (111320.0 * cosLat);
            double course = (90 - Math.toDegrees(p[2]) + 360) % 360;
            double alt = 40 + 8 * Math.sin(2 * Math.PI * s / lap * 2);
            fixes++;
            if (now - t0 >= 5) {
                rateHz = fixes / (now - t0);
                fixes = 0;
                t0 = now;
            }
            sink.fix(new Fix(System.currentTimeMillis(), lat, lon, v, v > 0.5 ? course : null, alt, 12, 0.8));
        }
    }
}
