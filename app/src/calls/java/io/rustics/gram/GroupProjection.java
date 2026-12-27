package io.rustics.gram;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.nio.ByteBuffer;

/** A single consent, one virtual display, and a bounded stream of packed I420 frames. */
final class GroupProjection {
    interface Sink {
        void frame(byte[] i420, int width, int height, long timestampMs);
        void stopped();
    }

    // Serializes delivery with visibility and cancellation. The sink must consume frames synchronously.
    static final class FrameGate {
        private final Sink sink;
        private boolean active = true;
        private boolean visible = true;
        private boolean hasFrame;
        private long lastFrameNs;

        FrameGate(Sink sink) { this.sink = sink; }
        synchronized boolean active() { return active; }
        synchronized void setVisible(boolean value) { visible = value; }
        synchronized boolean stop() {
            if (!active) return false;
            active = false;
            return true;
        }
        synchronized boolean canAccept(long nowNs) {
            return active && visible && (!hasFrame || nowNs - lastFrameNs >= 83_333_334L);
        }
        synchronized void deliver(byte[] data, int width, int height, long timestampMs, long nowNs) {
            if (!canAccept(nowNs)) return;
            hasFrame = true;
            lastFrameNs = nowNs;
            sink.frame(data, width, height, timestampMs);
        }
    }

    private final Context app;
    private final Sink sink;
    private final FrameGate gate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object imageLock = new Object();
    private HandlerThread thread;
    private ImageReader reader;
    private VirtualDisplay display;
    private MediaProjection projection;
    private boolean receiverRegistered;
    private boolean cleaned;
    private int width, height;

    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) finish(true);
        }
    };
    private final MediaProjection.Callback callback = new MediaProjection.Callback() {
        @Override public void onStop() { finish(true); }
        @Override public void onCapturedContentVisibilityChanged(boolean visible) {
            gate.setVisible(visible);
        }
    };

    private GroupProjection(Context app, Sink sink) {
        this.app = app.getApplicationContext();
        this.sink = sink;
        this.gate = new FrameGate(sink);
    }

    @SuppressWarnings("deprecation")
    private static DisplayMetrics displayMetrics(Context app) {
        WindowManager manager = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        if (manager == null || manager.getDefaultDisplay() == null)
            throw new IllegalStateException("Display unavailable");
        DisplayMetrics metrics = new DisplayMetrics();
        manager.getDefaultDisplay().getRealMetrics(metrics);
        return metrics;
    }

    static int[] dimensions(Context app) {
        DisplayMetrics metrics = displayMetrics(app);
        return fitDimensions(metrics.widthPixels, metrics.heightPixels);
    }

    static GroupProjection start(Context app, Intent consent, Sink sink) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("Projection must start on the main thread");
        if (app == null || consent == null || sink == null)
            throw new IllegalArgumentException("Missing projection arguments");
        GroupProjection capture = new GroupProjection(app, sink);
        try {
            capture.open(consent);
            return capture;
        } catch (Exception failure) {
            capture.finish(true);
            throw failure;
        }
    }

    @SuppressWarnings("deprecation")
    private void open(Intent consent) {
        if (screenLocked()) throw new IllegalStateException("Screen is locked");
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33)
            app.registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED);
        else
            app.registerReceiver(screenOff, filter);
        receiverRegistered = true;
        DisplayMetrics metrics = displayMetrics(app);
        int[] size = fitDimensions(metrics.widthPixels, metrics.heightPixels);
        width = size[0];
        height = size[1];
        MediaProjectionManager manager = (MediaProjectionManager)
                app.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (manager == null) throw new IllegalStateException("Projection unavailable");
        projection = manager.getMediaProjection(-1, consent);
        if (projection == null) throw new IllegalStateException("Projection denied");
        projection.registerCallback(callback, main);
        if (Build.VERSION.SDK_INT >= 34) gate.setVisible(false);
        thread = new HandlerThread("GroupProjection");
        thread.start();
        Handler worker = new Handler(thread.getLooper());
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onImage, worker);
        display = projection.createVirtualDisplay("GroupProjection", width, height,
                Math.max(1, metrics.densityDpi), DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), new VirtualDisplay.Callback() {
                    @Override public void onStopped() { finish(true); }
                }, main);
        if (display == null) throw new IllegalStateException("Virtual display unavailable");
        if (screenLocked()) throw new IllegalStateException("Screen is locked");
    }

    private boolean screenLocked() {
        KeyguardManager keyguard = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
        PowerManager power = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        return (keyguard != null && keyguard.isKeyguardLocked()) ||
                (power != null && !power.isInteractive());
    }

    private void onImage(ImageReader source) {
        synchronized (imageLock) {
            if (!gate.active()) return;
            try (Image image = source.acquireLatestImage()) {
                if (image == null) return;
                if (screenLocked()) {
                    finish(true);
                    return;
                }
                long now = System.nanoTime();
                if (!gate.canAccept(now)) return;
                Rect crop = image.getCropRect();
                if (image.getWidth() != width || image.getHeight() != height ||
                        crop.left != 0 || crop.top != 0 || crop.right != width || crop.bottom != height)
                    throw new IllegalStateException("Unexpected capture dimensions");
                Image.Plane[] planes = image.getPlanes();
                if (planes.length != 1) throw new IllegalStateException("Unexpected RGBA planes");
                Image.Plane plane = planes[0];
                byte[] frame = toI420(plane.getBuffer(), width, height,
                        plane.getRowStride(), plane.getPixelStride());
                if (screenLocked()) {
                    finish(true);
                    return;
                }
                gate.deliver(frame, width, height, image.getTimestamp() / 1_000_000L, System.nanoTime());
            } catch (RuntimeException failure) {
                finish(true);
            }
        }
    }

    void stop() { finish(false); }

    private void finish(boolean notify) {
        if (!gate.stop()) return;
        if (Looper.myLooper() == Looper.getMainLooper()) cleanup(notify);
        else main.post(() -> cleanup(notify));
    }

    private void cleanup(boolean notify) {
        if (cleaned) return;
        cleaned = true;
        synchronized (imageLock) {
            if (reader != null) {
                try { reader.setOnImageAvailableListener(null, null); } catch (RuntimeException ignored) { }
            }
            if (display != null) {
                try { display.release(); } catch (RuntimeException ignored) { }
                display = null;
            }
            if (reader != null) {
                try { reader.close(); } catch (RuntimeException ignored) { }
                reader = null;
            }
        }
        if (projection != null) {
            try { projection.unregisterCallback(callback); } catch (RuntimeException ignored) { }
            try { projection.stop(); } catch (RuntimeException ignored) { }
            projection = null;
        }
        if (receiverRegistered) {
            try { app.unregisterReceiver(screenOff); } catch (RuntimeException ignored) { }
            receiverRegistered = false;
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
        if (notify) sink.stopped();
    }
    static int[] fitDimensions(int width, int height) {
        if (width < 2 || height < 2) throw new IllegalArgumentException("Invalid display dimensions");
        int longest = Math.max(width, height);
        if (longest > 720) {
            width = (int) ((long) width * 720 / longest);
            height = (int) ((long) height * 720 / longest);
        }
        return new int[] {Math.max(2, width & ~1), Math.max(2, height & ~1)};
    }

    static byte[] toI420(ByteBuffer rgba, int width, int height, int rowStride, int pixelStride) {
        if (rgba == null || width < 2 || height < 2 || width > 720 || height > 720 ||
                (width & 1) != 0 || (height & 1) != 0 || pixelStride < 4 ||
                rowStride < (long) (width - 1) * pixelStride + 4) {
            throw new IllegalArgumentException("Invalid RGBA layout");
        }
        int base = rgba.position();
        long end = (long) base + (long) (height - 1) * rowStride +
                (long) (width - 1) * pixelStride + 4;
        if (end > rgba.limit()) throw new IllegalArgumentException("Truncated RGBA buffer");
        int area = width * height;
        byte[] result = new byte[area + area / 2];
        int u = area, v = area + area / 4;
        for (int y = 0; y < height; y += 2) {
            for (int x = 0; x < width; x += 2) {
                int red = 0, green = 0, blue = 0;
                for (int dy = 0; dy < 2; dy++) {
                    for (int dx = 0; dx < 2; dx++) {
                        int offset = base + (y + dy) * rowStride + (x + dx) * pixelStride;
                        int r = rgba.get(offset) & 255;
                        int g = rgba.get(offset + 1) & 255;
                        int b = rgba.get(offset + 2) & 255;
                        result[(y + dy) * width + x + dx] = (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                        red += r;
                        green += g;
                        blue += b;
                    }
                }
                int r = red / 4, g = green / 4, b = blue / 4;
                result[u++] = (byte) (((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
                result[v++] = (byte) (((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
        }
        return result;
    }
}
