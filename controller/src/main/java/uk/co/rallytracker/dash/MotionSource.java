package uk.co.rallytracker.dash;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import uk.co.rallytracker.dash.core.Config;
import uk.co.rallytracker.dash.core.Log;
import uk.co.rallytracker.dash.core.Mono;
import uk.co.rallytracker.dash.core.Motion;

/** The device's accelerometer and gyro, at motion_hz, into Motion (on their own thread). */
final class MotionSource implements SensorEventListener {
    private final SensorManager sm;
    private final Motion motion;
    private HandlerThread thread;
    private int hz;

    MotionSource(Context ctx, Motion motion) {
        this.sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        this.motion = motion;
    }

    void apply(Config c) {
        if (!c.motion) {
            stop();
            return;
        }
        if (thread != null && hz == c.motionHz) return;
        stop();
        hz = c.motionHz;
        Sensor acc = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor gyr = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if (acc == null) {
            motion.noSensor("This device has no accelerometer");
            return;
        }
        thread = new HandlerThread("motion");
        thread.start();
        Handler h = new Handler(thread.getLooper());
        int us = 1000000 / hz;
        sm.registerListener(this, acc, us, h);
        if (gyr != null) sm.registerListener(this, gyr, us, h);
        Log.i("motion sensors: " + acc.getName() + (gyr == null ? ", no gyro" : ", " + gyr.getName()) + " at " + hz + " a second");
    }

    void stop() {
        if (thread != null) {
            sm.unregisterListener(this);
            thread.quitSafely();
            thread = null;
        }
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            motion.gyro(e.values[0], e.values[1], e.values[2]);
            return;
        }
        // the event's time is on the elapsed-realtime clock: put it on the wall clock and Mono
        double ageS = (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1e9;
        if (ageS < 0 || ageS > 1) ageS = 0;
        motion.accel(System.currentTimeMillis() - ageS * 1000, Mono.now() - ageS, e.values[0], e.values[1], e.values[2]);
    }

    @Override
    public void onAccuracyChanged(Sensor s, int accuracy) {
    }
}
