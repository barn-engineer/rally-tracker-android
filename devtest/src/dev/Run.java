package dev;

import uk.co.rallytracker.dash.core.*;
import java.io.File;

/** java dev.Run <filesDir> <webDir>: the engine with the simulator and a car driving a 1 km loop. */
public final class Run {
    public static void main(String[] a) throws Exception {
        Engine e = new Engine(new DesktopPlatform(new File(a[0]), new File(a[1])));
        e.start();
        if (System.getenv("RD_TEST_VIDEO") != null) {         // as if the car had the Camera service (camera buttons)
            java.lang.reflect.Method m = Engine.class.getDeclaredMethod("carVideo", java.util.Map.class);
            m.setAccessible(true);
            m.invoke(e, Json.obj("video", Json.obj("url", "rtsp://veh-t:pw@rally-tracker.co.uk:8554/car/veh-t",
                    "url2", "rtsp://veh-t:pw@rally-tracker.co.uk:8554/car/veh-t/2")));
        }
        double lat0 = 52.6, lon0 = 1.3, r = 1000 / (2 * Math.PI);
        long t0 = System.currentTimeMillis();
        e.onGps("no_fix", 3, "Searching: 3 satellites");
        // simulated motion sensors: a device lying flat, the car cornering gently
        Thread mt = new Thread(() -> {
            double t = 0;
            while (true) {
                t += 0.01;
                double lat = 0.4 * Math.sin(t / 3);
                e.motion().gyro(0, 0, Math.toRadians(20 * Math.sin(t / 3)));
                e.motion().accel(System.currentTimeMillis(), Mono.now(), -lat * 9.81, 0.1 * Math.sin(t), 9.81 + 0.3 * Math.sin(t * 7));
                try { Thread.sleep(10); } catch (InterruptedException x) { return; }
            }
        });
        mt.setDaemon(true);
        mt.start();
        Thread.sleep(1500);
        for (int i = 0; ; i++) {
            double v = 20 + 8 * Math.sin(i / 15.0);           // m/s
            double ang = 0;
            double s = 0;
            for (int k = 0; k <= i; k++) s += 20 + 8 * Math.sin(k / 15.0);
            ang = s / r;
            double lat = lat0 + r * Math.sin(ang) / 111320.0, lon = lon0 + r * (1 - Math.cos(ang)) / (111320.0 * Math.cos(Math.toRadians(lat0)));
            e.onFix(new Fix(t0 + i * 1000L, lat, lon, v, Math.toDegrees(ang) % 360, 41.0, 11, 0.8));
            Thread.sleep(1000);
        }
    }
}
