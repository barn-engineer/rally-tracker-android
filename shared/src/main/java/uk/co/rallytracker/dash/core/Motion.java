package uk.co.rallytracker.dash.core;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * The accelerometer and gyro, turned into the car's own directions once calibrated:
 * long_g (+ accelerating, - braking), lat_g (+ pulled left: a left-hand bend), vert_g (1.0 standing still),
 * yaw (+ turning left), pitch (+ nose going down), roll (+ rolling right) in degrees a second.
 *
 * Calibration learns which way the device is mounted: keep the car still for 3 s (which way is up, and the
 * gyro's zero), then brake firmly in a straight line (which way is forward). It is kept in the settings.
 * With motion_auto it also happens by itself: whenever the GPS says the car is stopped and the device is still,
 * it levels again (so a phone moved in its holder corrects itself), and it learns forward from the drive: the
 * device's horizontal force, against the GPS speed rising and falling and the car turning (gpsFix).
 *
 * The peaks sent to AWS and the events (MotionEvents) use smoothed values (about 0.1 s), not single samples, so
 * vibration and rattles don't count.
 *
 * Every sample (motion_hz, 100 a second) goes into motion-<run>.csv with the run's engine and GPS logs.
 */
public final class Motion {
    public static final double G = 9.80665;

    /** The GPS speed now (m/s), or null: tells braking from accelerating during calibration. */
    public interface Speed { Double now(); }

    /** The run (DataLogger), or null when not logging: the motion log follows it. */
    public interface Run { String stamp(); }

    /** Saves a new calibration (12 numbers, or empty to forget it). */
    public interface Saver { void save(List<Double> cal); }

    private volatile Config cfg;
    private final File dir;
    private final Run run;
    private final Speed speed;
    private final Saver saver;

    // the latest gyro reading (rad/s, the device's axes)
    private double gx, gy, gz;
    private boolean haveGyro;
    // device to car: rows forward, left, up; gyro bias
    private double[] r;
    private double[] bias = new double[3];

    private String state = "waiting", message = "Waiting for the motion sensors";
    private int samples;
    private double rateT0 = -1, rateHz;
    private double lastSampleT = -1;

    // now: averaged over the last 0.2 s for the status page
    private final double[] now = new double[6];
    private final double[] acc = new double[6];
    private int accN;
    private double accT0 = -1;

    // peaks since the last message to AWS
    private double pLon, pLat, pVmax = Double.NaN, pVmin = Double.NaN, pYaw;
    private boolean pAny;

    // the log
    private BufferedWriter out;
    private String outStamp;
    private File outFile;
    private long rows;
    private final SimpleDateFormat tf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);

    // calibration
    private String calStep = "idle", calMsg = "";
    private double calT0, stillT0;
    private final double[] sA = new double[3], sA2 = new double[3], sG = new double[3];
    private int sN;
    private double[] up;
    private final double[] bSum = new double[3];
    private int bN;
    private double bT0 = -1, bLastT;
    private Double bSpeed0;

    // smoothing: sm about 0.1 s (peaks, events), fast about 0.03 s (jumps, impacts)
    private final double[] sm = new double[6], fast = new double[6];
    private double smT = -1;
    private final MotionEvents events;

    // automatic calibration: still while stopped
    private final double[] aA = new double[3], aA2 = new double[3], aG = new double[3];
    private int aN;
    private double aT0 = -1, lastAutoSave = -1e9;
    private double[] pendUp, pendBias;          // levelled, forward not known yet
    // forward from the GPS: the device's force between fixes, against the GPS's change of speed
    private final double[] iA = new double[3];
    private double iYaw;
    private int iN;
    private Fix prevFix;
    // sums over the fixes: the force (across the ground) times the car's own forward and left, and what their averages need
    private final double[] fOn = new double[3], fLeft = new double[3], fH = new double[3];
    private double fHH, fA, fL, fCar, fN;
    private String autoMsg = "";

    // is the phone sitting in its holder? Not while it's being handled, or once gravity has moved off the
    // calibrated "up": motion events and the g summary pause until it settles again.
    private final double[] grav = new double[3];
    private double gravT = -1, unsettledUntil = -1, settledSince = -1, tiltSince = -1;
    private boolean mounted = true;
    private String mountMsg = "";

    public Motion(Config cfg, File dir, Run run, Speed speed, Saver saver) {
        this.dir = dir;
        this.run = run;
        this.speed = speed;
        this.saver = saver;
        this.events = new MotionEvents(cfg);
        reconfigure(cfg);
        tf.setTimeZone(TimeZone.getDefault());
    }

    public MotionEvents events() { return events; }

    public synchronized void reconfigure(Config c) {
        cfg = c;
        events.reconfigure(c);
        if (c.motionCal.size() == 12) {
            r = new double[9];
            for (int i = 0; i < 9; i++) r[i] = c.motionCal.get(i);
            for (int i = 0; i < 3; i++) bias[i] = c.motionCal.get(9 + i);
        } else {
            r = null;
            bias = new double[3];
        }
        if (!c.motion) {
            closeLog("motion sensors switched off");
            state = "off";
            message = "Switched off in Settings";
        } else if (state.equals("off")) {
            state = "waiting";
            message = "Waiting for the motion sensors";
        }
    }

    /** The device has no accelerometer (or no gyro): say so. */
    public synchronized void noSensor(String why) {
        state = "no_sensor";
        message = why;
    }

    public synchronized void gyro(double x, double y, double z) {
        gx = x;
        gy = y;
        gz = z;
        haveGyro = true;
    }

    /** One accelerometer sample (m/s², the device's axes, gravity included) at wallMs, mono seconds. */
    public synchronized void accel(double wallMs, double mono, double ax, double ay, double az) {
        Config c = cfg;
        if (!c.motion) return;
        lastSampleT = mono;
        samples++;
        if (rateT0 < 0) rateT0 = mono;
        if (mono - rateT0 >= 2) {
            rateHz = samples / (mono - rateT0);
            samples = 0;
            rateT0 = mono;
        }
        double[] car = null;
        if (r != null) {
            double wx = gx - bias[0], wy = gy - bias[1], wz = gz - bias[2];
            car = new double[]{
                    (r[0] * ax + r[1] * ay + r[2] * az) / G,
                    (r[3] * ax + r[4] * ay + r[5] * az) / G,
                    (r[6] * ax + r[7] * ay + r[8] * az) / G,
                    Math.toDegrees(r[0] * wx + r[1] * wy + r[2] * wz),       // roll: about forward
                    Math.toDegrees(r[3] * wx + r[4] * wy + r[5] * wz),       // pitch: about left
                    Math.toDegrees(r[6] * wx + r[7] * wy + r[8] * wz)};      // yaw: about up
            smooth(mono, car);
            average(mono, car);
            // for the pacenotes (2.14.0): the mean yaw rate and the lowest vertical g between GPS fixes
            if (haveGyro) { rYaw += car[5]; rN++; }
            if (car[2] < rVmin) rVmin = car[2];
            if (mountCheck(mono, ax, ay, az)) {
                peaks(sm);
                events.sample(mono, (long) wallMs, sm, fast);
            }
        }
        if (c.motionAuto && haveGyro) auto(mono, ax, ay, az);
        String st = !haveGyro ? "no gyro" : null;
        state = r == null ? "raw" : "ok";
        message = r != null && !mounted ? mountMsg : r == null ? (c.motionAuto ? (pendUp != null ? autoMsg : "Not calibrated yet: it calibrates itself once stopped, then driving (or Calibrate below)")
                : "Not calibrated: logging the raw readings only (Calibrate below)")
                : st == null ? "" : "This device has no gyro: g only";
        if (!calStep.equals("idle") && !calStep.equals("done") && !calStep.equals("failed")) calibrate(mono, ax, ay, az);
        log(wallMs, ax, ay, az, car);
    }

    /**
     * Whether the phone is settled in its holder. Unsettled: turned faster than 60 °/s while the GPS says walking
     * pace or slower (someone holding it), or gravity more than 25° off the calibrated up for 2 s while stopped
     * (it moved). Settled
     * again once gravity is within 10° of up and it's been still for 3 s (auto-levelling at a stop also counts).
     */
    private boolean mountCheck(double t, double ax, double ay, double az) {
        double dt = gravT < 0 ? 1 : Math.min(1, Math.max(0, t - gravT));
        gravT = t;
        double k = 1 - Math.exp(-dt / 1.0);
        grav[0] += (ax - grav[0]) * k;
        grav[1] += (ay - grav[1]) * k;
        grav[2] += (az - grav[2]) * k;
        double gm = Math.sqrt(dot(grav, grav));
        double ang = gm < 1 ? 0 : Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (grav[0] * r[6] + grav[1] * r[7] + grav[2] * r[8]) / gm))));
        double wx = gx - bias[0], wy = gy - bias[1], wz = gz - bias[2];
        double rate = Math.sqrt(wx * wx + wy * wy + wz * wz);
        Double v = speed.now();
        boolean slow = v == null || v < 2.2;
        if (haveGyro && rate > 1.05 && slow) {
            unsettledUntil = t + 10;
            unmount("The phone is being handled: motion events paused until it's back in its holder");
        }
        // tilted off "up" for 2 s while the GPS says (nearly) stopped: braking and cornering don't count, as they
        // only tilt the felt gravity while the car is moving
        if (ang > 25 && v != null && v < 2.2) {
            if (tiltSince < 0) tiltSince = t;
        } else {
            tiltSince = -1;
        }
        if (tiltSince >= 0 && t - tiltSince >= 2) {
            unmount(String.format(Locale.ROOT, "The phone has moved %.0f° in its holder: motion events paused (it levels again at the next stop)", ang));
        }
        if (!mounted) {
            boolean calm = ang < 10 && (!haveGyro || rate < 0.3) && t > unsettledUntil;
            if (!calm) settledSince = -1;
            else if (settledSince < 0) settledSince = t;
            else if (t - settledSince >= 3) {
                mounted = true;
                mountMsg = "";
                Log.i("motion: the phone is settled again");
            }
        }
        return mounted;
    }

    private void unmount(String why) {
        settledSince = -1;
        if (!mounted) return;
        mounted = false;
        mountMsg = why;
        resetForward();             // it may go back in its holder another way round
        events.reset();
        Log.i("motion: " + why);
    }

    private void smooth(double mono, double[] car) {
        double dt = smT < 0 ? 1 : Math.min(1, Math.max(0, mono - smT));
        smT = mono;
        double k = 1 - Math.exp(-dt / 0.1), kf = 1 - Math.exp(-dt / 0.03);
        for (int i = 0; i < 6; i++) {
            sm[i] += (car[i] - sm[i]) * k;
            fast[i] += (car[i] - fast[i]) * kf;
        }
    }

    // ------------------------------------------------------------------ automatic calibration
    private double[] upNow() {
        return r != null ? new double[]{r[6], r[7], r[8]} : pendUp;
    }

    private static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double[] unit(double[] a) {
        double m = Math.sqrt(dot(a, a));
        return m == 0 ? a : new double[]{a[0] / m, a[1] / m, a[2] / m};
    }

    private void resetAuto() {
        for (int i = 0; i < 3; i++) aA[i] = aA2[i] = aG[i] = 0;
        aN = 0;
        aT0 = -1;
    }

    /** Each sample: still while the GPS says stopped (level again), and the force between fixes (forward). */
    private void auto(double t, double ax, double ay, double az) {
        iA[0] += ax;
        iA[1] += ay;
        iA[2] += az;
        double[] u = upNow();
        if (u != null) iYaw += (gx - bias[0]) * u[0] + (gy - bias[1]) * u[1] + (gz - bias[2]) * u[2];
        iN++;
        boolean busy = !calStep.equals("idle") && !calStep.equals("done") && !calStep.equals("failed");
        Double v = speed.now();
        if (busy || v == null || v > 0.5) {
            resetAuto();
            return;
        }
        double[] a = {ax, ay, az};
        if (aT0 < 0) aT0 = t;
        for (int i = 0; i < 3; i++) {
            aA[i] += a[i];
            aA2[i] += a[i] * a[i];
        }
        aG[0] += gx;
        aG[1] += gy;
        aG[2] += gz;
        aN++;
        double worst = 0;
        for (int i = 0; i < 3; i++) {
            double m = aA[i] / aN;
            worst = Math.max(worst, Math.sqrt(Math.max(0, aA2[i] / aN - m * m)));
        }
        if (aN > 10 && (worst > 0.35 || Math.sqrt(gx * gx + gy * gy + gz * gz) > 0.12)) {
            resetAuto();
            return;
        }
        if (t - aT0 < 3 || aN < 30) return;
        double[] m = {aA[0] / aN, aA[1] / aN, aA[2] / aN};
        double mag = Math.sqrt(dot(m, m));
        double[] nb = {aG[0] / aN, aG[1] / aN, aG[2] / aN};
        resetAuto();
        if (Math.abs(mag - G) > 1.0) return;
        double[] nu = unit(m);
        if (r == null) {
            boolean moved = pendUp == null || Math.toDegrees(Math.acos(Math.min(1, dot(pendUp, nu)))) > 4;
            if (moved) resetForward();
            pendUp = nu;
            pendBias = nb;
            bias = nb;
            autoMsg = "Levelled: drive on to find forward (braking, speeding up and bends)";
            return;
        }
        double[] up0 = {r[6], r[7], r[8]};
        double ang = Math.toDegrees(Math.acos(Math.min(1, dot(up0, nu))));
        double db = Math.sqrt((nb[0] - bias[0]) * (nb[0] - bias[0]) + (nb[1] - bias[1]) * (nb[1] - bias[1]) + (nb[2] - bias[2]) * (nb[2] - bias[2]));
        if (ang > 4) {
            double[] f0 = {r[0], r[1], r[2]};
            double along = dot(f0, nu);
            double[] fp = {f0[0] - along * nu[0], f0[1] - along * nu[1], f0[2] - along * nu[2]};
            resetForward();
            if (Math.sqrt(dot(fp, fp)) < 0.5) {
                // turned right over: forward is lost; find it again from the GPS
                r = null;
                pendUp = nu;
                pendBias = nb;
                bias = nb;
                autoMsg = String.format(Locale.ROOT, "The device moved %.0f°: drive on to find forward again", ang);
                Log.i("motion: " + autoMsg);
                return;
            }
            setCal(unit(fp), nu, nb, String.format(Locale.ROOT, "Levelled again (the device had moved %.0f°)", ang));
        } else if (db > 0.003 && t - lastAutoSave > 60) {
            setCal(new double[]{r[0], r[1], r[2]}, up0, nb, "");
            lastAutoSave = t;
        }
    }

    private void resetForward() {
        for (int i = 0; i < 3; i++) fOn[i] = fLeft[i] = fH[i] = 0;
        fHH = fA = fL = fCar = fN = 0;
    }

    private void setCal(double[] fwd, double[] up1, double[] b, String msg) {
        double[] left = unit(cross(up1, fwd));
        fwd = unit(cross(left, up1));
        List<Double> cal = new ArrayList<>();
        for (double[] row : new double[][]{fwd, left, up1}) for (double x : row) cal.add(Math.round(x * 1e6) / 1e6);
        for (double x : b) cal.add(Math.round(x * 1e7) / 1e7);
        r = new double[9];
        for (int i = 0; i < 9; i++) r[i] = cal.get(i);
        bias = b.clone();
        pendUp = null;
        pendBias = null;
        if (!msg.isEmpty()) {
            autoMsg = msg;
            Log.i("motion: " + msg);
        }
        saver.save(cal);
    }

    private double rYaw, rVmin = 9;
    private int rN;

    /** Since the last call (each GPS fix): the mean yaw rate (°/s, + left) and the lowest vertical g; nulls before calibration. */
    public synchronized Double[] takeRecce() {
        Double[] out = {rN > 0 && r != null ? rYaw / rN : null, rVmin < 9 && r != null ? rVmin : null};
        rYaw = 0;
        rN = 0;
        rVmin = 9;
        return out;
    }

    /**
     * Every good GPS fix: learns which way is forward. The force the device felt since the last fix is matched with what the car did:
     * its change of speed (forward), and how fast it turned times its speed (to the left). Bends count as well as braking, as there
     * are many more of them (2.27.3: on a real drive, braking alone took minutes and could stay 20 degrees out).
     */
    public synchronized void gpsFix(Fix x) {
        events.fix(x);
        Fix p = prevFix;
        double dt = p == null ? 0 : (x.utcMs - p.utcMs) / 1000.0;
        if (dt > 0 && dt < 0.9) return;         // a fast GPS: about a second at a time, as its speed is too rough for less
        prevFix = x;
        int n = iN;
        double[] h = {iA[0] / Math.max(1, n), iA[1] / Math.max(1, n), iA[2] / Math.max(1, n)};
        double yaw = iYaw / Math.max(1, n);
        iA[0] = iA[1] = iA[2] = 0;
        iYaw = 0;
        iN = 0;
        double[] u = upNow();
        if (!cfg.motionAuto || r != null && !mounted || p == null || u == null || n < 5) return;
        if (dt <= 0 || dt > 2 || Math.min(x.speedMs, p.speedMs) < 2) return;
        double on = (x.speedMs - p.speedMs) / dt, left = yaw * (x.speedMs + p.speedMs) / 2;
        if (Math.hypot(on, left) < 0.6) return;
        double along = dot(h, u);
        for (int i = 0; i < 3; i++) {
            h[i] -= along * u[i];
            fOn[i] += h[i] * on;
            fLeft[i] += h[i] * left;
            fH[i] += h[i];
        }
        fHH += dot(h, h);
        fA += on;
        fL += left;
        fCar += on * on + left * left;
        fN++;
        // taken from their averages, so that a phone levelled on a slope doesn't pull it round
        double[] cl = new double[3], est = new double[3];
        for (int i = 0; i < 3; i++) cl[i] = fLeft[i] - fH[i] * fL / fN;
        double[] turned = cross(cl, u);
        for (int i = 0; i < 3; i++) est[i] = fOn[i] - fH[i] * fA / fN + turned[i];
        double size = Math.sqrt(dot(est, est)), felt = fHH - dot(fH, fH) / fN, did = fCar - (fA * fA + fL * fL) / fN;
        double agree = Math.min(1, size / Math.sqrt(Math.max(1e-9, felt * did))), seen = fCar;
        double unsure = Math.toDegrees(Math.sqrt((1 - agree * agree) / (2 * Math.max(0.01, agree * agree) * fN)));
        if (fCar > 300) {                       // forget slowly, so a change is followed
            for (int i = 0; i < 3; i++) { fOn[i] /= 2; fLeft[i] /= 2; fH[i] /= 2; }
            fHH /= 2; fA /= 2; fL /= 2; fCar /= 2; fN /= 2;
        }
        if (size == 0 || agree < 0.6) return;
        est = unit(est);
        if (r == null) {
            if (seen >= 25 && fN >= 5 && unsure < 8) setCal(est, u, pendBias != null ? pendBias : bias, "Calibrated automatically from the GPS");
        } else if (seen >= 25 && fN >= 10) {
            double ang = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, dot(new double[]{r[0], r[1], r[2]}, est)))));
            if (ang > Math.max(4, 3 * unsure)) setCal(est, u, bias, String.format(Locale.ROOT, "Forward corrected by %.0f° from the GPS", ang));
        }
    }

    private void average(double mono, double[] car) {
        if (accT0 < 0) accT0 = mono;
        for (int i = 0; i < 6; i++) acc[i] += car[i];
        accN++;
        if (mono - accT0 >= 0.2) {
            for (int i = 0; i < 6; i++) {
                now[i] = acc[i] / accN;
                acc[i] = 0;
            }
            accN = 0;
            accT0 = mono;
        }
    }

    private void peaks(double[] car) {
        if (!pAny || Math.abs(car[0]) > Math.abs(pLon)) pLon = car[0];
        if (!pAny || Math.abs(car[1]) > Math.abs(pLat)) pLat = car[1];
        if (!pAny || car[2] > pVmax) pVmax = car[2];
        if (!pAny || car[2] < pVmin) pVmin = car[2];
        if (!pAny || Math.abs(car[5]) > Math.abs(pYaw)) pYaw = car[5];
        pAny = true;
    }

    /** The peaks since the last call (the biggest either way for lon, lat and yaw), then starts again. */
    public synchronized Map<String, String> takePeaks() {
        if (!pAny) return null;
        Map<String, String> m = new LinkedHashMap<>();
        m.put("g_lon", String.format(Locale.ROOT, "%.2f", pLon));
        m.put("g_lat", String.format(Locale.ROOT, "%.2f", pLat));
        m.put("g_vmax", String.format(Locale.ROOT, "%.2f", pVmax));
        m.put("g_vmin", String.format(Locale.ROOT, "%.2f", pVmin));
        m.put("yaw", String.format(Locale.ROOT, "%.1f", pYaw));
        pAny = false;
        return m;
    }

    // ------------------------------------------------------------------ the log
    /** mounted (2.20.0, last so that older readers still work): 0 while the phone is being handled or has moved. */
    public static final String HEAD = "time,t_ms,ax,ay,az,gx_dps,gy_dps,gz_dps,long_g,lat_g,vert_g,roll_dps,pitch_dps,yaw_dps,mounted\n";

    private void log(double wallMs, double ax, double ay, double az, double[] car) {
        String stamp = run.stamp();
        if (stamp == null) {
            closeLog("the run ended");
            return;
        }
        if (!stamp.equals(outStamp)) {
            closeLog("a new run");
            try {
                File f = new File(dir, "motion-" + stamp + ".csv");
                out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8), 256 * 1024);
                if (f.length() == 0) out.write(HEAD);
                outStamp = stamp;
                outFile = f;
                rows = 0;
            } catch (IOException e) {
                Log.w("motion log: " + e.getMessage());
                out = null;
                outStamp = stamp;        // don't retry at 100 Hz: the next run tries again
                return;
            }
        }
        if (out == null) return;
        StringBuilder sb = new StringBuilder(160);
        sb.append(tf.format(new Date((long) wallMs))).append(',').append((long) wallMs);
        f3(sb, ax);
        f3(sb, ay);
        f3(sb, az);
        f2(sb, Math.toDegrees(gx));
        f2(sb, Math.toDegrees(gy));
        f2(sb, Math.toDegrees(gz));
        if (car != null) {
            f3(sb, car[0]);
            f3(sb, car[1]);
            f3(sb, car[2]);
            f2(sb, car[3]);
            f2(sb, car[4]);
            f2(sb, car[5]);
        } else {
            sb.append(",,,,,,");
        }
        sb.append(',').append(mounted ? '1' : '0').append('\n');
        try {
            out.write(sb.toString());
            rows++;
        } catch (IOException e) {
            Log.w("motion log: " + e.getMessage());
            closeLog("cannot write");
        }
    }

    private static void f3(StringBuilder sb, double v) {
        sb.append(',').append(Math.round(v * 1000) / 1000.0);
    }

    private static void f2(StringBuilder sb, double v) {
        sb.append(',').append(Math.round(v * 100) / 100.0);
    }

    /** Every couple of seconds: writes out, and closes the log if the engine log has stopped. */
    public synchronized void tick(double mono) {
        if (out != null) {
            if (run.stamp() == null) {
                closeLog("the run ended");
                return;
            }
            try {
                out.flush();
            } catch (IOException e) {
                closeLog("cannot write");
            }
        }
        if (lastSampleT >= 0 && mono - lastSampleT > 3 && cfg.motion && !state.equals("no_sensor")) {
            state = "waiting";
            message = "No motion readings for " + (int) (mono - lastSampleT) + " s";
        }
        if (calStep.equals("still") || calStep.equals("brake")) {
            if (mono - calT0 > 180) {
                calStep = "failed";
                calMsg = "Calibration gave up after 3 minutes: press Calibrate to try again";
            }
        }
    }

    private void closeLog(String why) {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            Log.i("motion log closed (" + why + "): " + outFile.getName() + ", " + rows + " rows");
        }
        out = null;
        outStamp = null;
    }

    public synchronized void close() {
        closeLog("stopping");
    }

    // ------------------------------------------------------------------ calibration
    public synchronized String command(String cmd) {
        switch (cmd) {
            case "calibrate":
                calStep = "still";
                calT0 = lastSampleT < 0 ? Mono.now() : lastSampleT;
                resetStill();
                up = null;
                calMsg = "Keep the car still and level for 3 seconds…";
                Log.i("motion: calibrating");
                return calMsg;
            case "cancel":
                calStep = "idle";
                calMsg = "";
                return "Calibration cancelled";
            case "clear":
                calStep = "idle";
                calMsg = "";
                saver.save(new ArrayList<Double>());
                return "Calibration cleared: raw readings only";
            default:
                throw new IllegalArgumentException("unknown command " + cmd);
        }
    }

    private void resetStill() {
        for (int i = 0; i < 3; i++) sA[i] = sA2[i] = sG[i] = 0;
        sN = 0;
        stillT0 = -1;
    }

    private void calibrate(double t, double ax, double ay, double az) {
        double[] a = {ax, ay, az};
        if (calStep.equals("still")) {
            double gyroMag = Math.sqrt(gx * gx + gy * gy + gz * gz);
            if (stillT0 < 0) stillT0 = t;
            for (int i = 0; i < 3; i++) {
                sA[i] += a[i];
                sA2[i] += a[i] * a[i];
            }
            sG[0] += gx;
            sG[1] += gy;
            sG[2] += gz;
            sN++;
            double worst = 0;
            for (int i = 0; i < 3; i++) {
                double m = sA[i] / sN;
                worst = Math.max(worst, Math.sqrt(Math.max(0, sA2[i] / sN - m * m)));
            }
            if (sN > 10 && (worst > 0.35 || gyroMag > 0.12)) {
                calMsg = "Moving: keep the car still and level for 3 seconds…";
                resetStill();
                return;
            }
            if (t - stillT0 >= 3 && sN >= 30) {
                double[] m = {sA[0] / sN, sA[1] / sN, sA[2] / sN};
                double mag = Math.sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2]);
                if (Math.abs(mag - G) > 1.0) {
                    calMsg = String.format(Locale.ROOT, "Odd reading (%.1f m/s² standing still): trying again…", mag);
                    resetStill();
                    return;
                }
                up = new double[]{m[0] / mag, m[1] / mag, m[2] / mag};
                bias = new double[]{sG[0] / sN, sG[1] / sN, sG[2] / sN};
                calStep = "brake";
                bT0 = -1;
                calMsg = "Now brake firmly in a straight line, from about 20 mph to a stop.";
            }
            return;
        }
        // brake: the horizontal force during a firm, straight stop points backwards
        double along = a[0] * up[0] + a[1] * up[1] + a[2] * up[2];
        double[] h = {a[0] - along * up[0], a[1] - along * up[1], a[2] - along * up[2]};
        double hMag = Math.sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]);
        double yaw = (gx - bias[0]) * up[0] + (gy - bias[1]) * up[1] + (gz - bias[2]) * up[2];
        boolean pushing = hMag > 2.5 && Math.abs(yaw) < 0.17;
        if (pushing) {
            if (bT0 < 0) {
                bT0 = t;
                for (int i = 0; i < 3; i++) bSum[i] = 0;
                bN = 0;
                bSpeed0 = speed.now();
            }
            for (int i = 0; i < 3; i++) bSum[i] += h[i];
            bN++;
            bLastT = t;
            calMsg = "Braking…";
        } else if (bT0 >= 0 && t - bLastT > 0.15) {
            double dur = bLastT - bT0;
            if (dur >= 0.5 && bN >= 20) {
                Double v1 = speed.now();
                // braking pushes backwards; if the GPS says the car was speeding up, it was forwards
                double sign = bSpeed0 != null && v1 != null && v1 > bSpeed0 + 1 ? 1 : -1;
                double[] fwd = {sign * bSum[0], sign * bSum[1], sign * bSum[2]};
                double fm = Math.sqrt(fwd[0] * fwd[0] + fwd[1] * fwd[1] + fwd[2] * fwd[2]);
                for (int i = 0; i < 3; i++) fwd[i] /= fm;
                double[] left = {up[1] * fwd[2] - up[2] * fwd[1], up[2] * fwd[0] - up[0] * fwd[2], up[0] * fwd[1] - up[1] * fwd[0]};
                List<Double> cal = new ArrayList<>();
                for (double[] row : new double[][]{fwd, left, up}) for (double x : row) cal.add(Math.round(x * 1e6) / 1e6);
                for (double x : bias) cal.add(Math.round(x * 1e7) / 1e7);
                calStep = "done";
                calMsg = String.format(Locale.ROOT, "Calibrated (%.1f s of %.2f g braking)", dur, bSum.length == 0 ? 0 : Math.sqrt(
                        bSum[0] * bSum[0] + bSum[1] * bSum[1] + bSum[2] * bSum[2]) / bN / G);
                Log.i("motion: " + calMsg);
                saver.save(cal);
            } else {
                calMsg = "Too short: brake firmly for at least half a second, in a straight line.";
            }
            bT0 = -1;
        }
    }

    // ------------------------------------------------------------------ the status page
    /** The car's g and turning now (about 0.2 s average), or null when not calibrated or not running. */
    public synchronized Map<String, Object> now() {
        return r == null || !state.equals("ok") || !mounted ? null : Json.obj(
                "long_g", Math.round(now[0] * 100) / 100.0, "lat_g", Math.round(now[1] * 100) / 100.0,
                "vert_g", Math.round(now[2] * 100) / 100.0, "yaw", Math.round(now[5] * 10) / 10.0);
    }

    public synchronized Map<String, Object> status() {
        Map<String, Object> n = r == null || !state.equals("ok") ? null : Json.obj(
                "long_g", Math.round(now[0] * 100) / 100.0, "lat_g", Math.round(now[1] * 100) / 100.0,
                "vert_g", Math.round(now[2] * 100) / 100.0, "roll", Math.round(now[3] * 10) / 10.0,
                "pitch", Math.round(now[4] * 10) / 10.0, "yaw", Math.round(now[5] * 10) / 10.0);
        return Json.obj("state", state, "message", message, "rate_hz", Math.round(rateHz),
                "calibrated", r != null, "mounted", mounted, "auto", cfg.motionAuto ? autoMsg : null, "cal", Json.obj("step", calStep, "message", calMsg), "now", n,
                "file", out == null ? null : outFile.getName(), "rows", rows);
    }
}
