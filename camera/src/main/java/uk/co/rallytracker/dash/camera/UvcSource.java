package uk.co.rallytracker.dash.camera;

import android.graphics.SurfaceTexture;
import android.hardware.usb.UsbDevice;
import android.view.Surface;

import com.herohan.uvcapp.CameraHelper;
import com.herohan.uvcapp.ICameraHelper;
import com.pedro.encoder.input.sources.OrientationConfig;
import com.pedro.encoder.input.sources.OrientationForced;
import com.pedro.encoder.input.sources.video.VideoSource;
import com.serenegiant.usb.Size;

import java.util.List;

/**
 * A USB (UVC) webcam as the stream's picture, through UVCAndroid. Waits for the camera to be plugged in, asks for
 * USB permission (Android remembers it if "always" is ticked), opens it at the stream's size where the camera has
 * it (else the nearest smaller), and starts again by itself when it is unplugged and plugged back in.
 *
 * Must be created and used on the main thread.
 */
final class UvcSource extends VideoSource {
    interface Status { void uvc(boolean ok, String message); }

    private final Status status;
    private ICameraHelper helper;
    private Surface surface;
    private boolean running;

    UvcSource(Status status) {
        this.status = status;
    }

    @Override
    protected boolean create(int width, int height, int fps, int rotation) {
        return true;
    }

    @Override
    public void start(SurfaceTexture surfaceTexture) {
        setSurfaceTexture(surfaceTexture);
        if (running) return;
        surface = new Surface(surfaceTexture);
        helper = new CameraHelper();
        helper.setStateCallback(callback);
        running = true;
        status.uvc(false, "Waiting for the USB camera");
    }

    @Override
    public void stop() {
        if (helper != null) {
            try {
                if (surface != null) helper.removeSurface(surface);
                helper.release();
            } catch (RuntimeException ignored) {
            }
        }
        if (surface != null) surface.release();
        surface = null;
        helper = null;
        running = false;
    }

    @Override
    public void release() {}

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public OrientationConfig getOrientationConfig() {
        return new OrientationConfig(null, null, OrientationForced.LANDSCAPE);
    }

    /** The camera's size for the stream: the same, else the biggest not larger, else whatever it offers first. */
    private Size pick(List<Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        Size best = null;
        for (Size s : sizes) {
            if (s.width == getWidth() && s.height == getHeight()) return s;
            if (s.width <= getWidth() && s.height <= getHeight() && (best == null || s.width * s.height > best.width * best.height)) best = s;
        }
        return best != null ? best : sizes.get(0);
    }

    private final ICameraHelper.StateCallback callback = new ICameraHelper.StateCallback() {
        @Override
        public void onAttach(UsbDevice device) {
            status.uvc(false, "USB camera found (" + name(device) + "): opening");
            if (helper != null) helper.selectDevice(device);
        }

        @Override
        public void onDeviceOpen(UsbDevice device, boolean isFirstOpen) {
            if (helper == null) return;
            Size s = pick(helper.getSupportedSizeList());
            if (s != null) helper.openCamera(s);
            else helper.openCamera();
        }

        @Override
        public void onCameraOpen(UsbDevice device) {
            if (helper == null) return;
            helper.startPreview();
            if (surface != null) helper.addSurface(surface, false);
            Size s = helper.getPreviewSize();
            status.uvc(true, "USB camera: " + name(device) + (s == null ? "" : ", " + s.width + "x" + s.height));
        }

        @Override
        public void onCameraClose(UsbDevice device) {
            if (surface != null && helper != null) {
                try { helper.removeSurface(surface); } catch (RuntimeException ignored) {}
            }
            status.uvc(false, "USB camera closed");
        }

        @Override
        public void onDeviceClose(UsbDevice device) {}

        @Override
        public void onDetach(UsbDevice device) {
            status.uvc(false, "USB camera unplugged: waiting for it");
        }

        @Override
        public void onCancel(UsbDevice device) {
            status.uvc(false, "USB camera: permission not given. Unplug it, plug it back in and allow it (tick \"always\")");
        }
    };

    private static String name(UsbDevice d) {
        String n = d.getProductName();
        return n == null || n.trim().isEmpty() ? d.getDeviceName() : n.trim();
    }
}
