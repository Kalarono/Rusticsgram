package io.rustics.gram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Displays packed I420 frames. Offered arrays must remain immutable after delivery. */
final class CallVideoView extends View {
    private static final long MAX_PIXELS = 1920L * 1080;
    private final int intervalMs, maxEdge;
    private static final ThreadPoolExecutor CONVERTER = new ThreadPoolExecutor(
            2, 2, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16),
            runnable -> new Thread(runnable, "CallVideoConverter"));
    static {
        CONVERTER.allowCoreThreadTimeOut(true);
    }

    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF destination = new RectF();
    private final Runnable worker = this::convertPending;
    private final Runnable publisher = this::publish;
    private Frame pending;
    private Bitmap ready;
    private volatile Bitmap displayed;
    private long generation;
    private long lastStart;
    private boolean working;
    private boolean publishScheduled;
    private boolean closed;
    private int[] scratch;
    Runnable onFirstFrame;

    CallVideoView(Context context) {
        this(context, false);
    }

    CallVideoView(Context context, boolean miniature) {
        super(context);
        maxEdge = miniature ? 160 : 640;
        intervalMs = miniature ? 100 : 50;
    }

    /** Called from a decoder thread. Replaces any frame waiting for conversion. */
    boolean offer(byte[] packedI420, int width, int height, int rotationDegrees) {
        if (packedI420 == null || width <= 0 || height <= 0 || width > 4096 || height > 4096 ||
                (rotationDegrees != 0 && rotationDegrees != 90 &&
                 rotationDegrees != 180 && rotationDegrees != 270)) return false;
        long pixels = (long) width * height;
        if (pixels > MAX_PIXELS) return false;
        long chroma = ((width + 1L) / 2) * ((height + 1L) / 2);
        if (pixels + 2 * chroma != packedI420.length) return false;
        synchronized (lock) {
            if (closed) return false;
            pending = new Frame(packedI420, width, height, rotationDegrees, generation);
            if (!working) {
                working = true;
                try {
                    CONVERTER.execute(worker);
                } catch (RejectedExecutionException full) {
                    working = false;
                    pending = null;
                    return false;
                }
            }
            return true;
        }
    }

    /** Invalidate queued and in-flight frames before accepting a new source, including from the signalling thread. */
    void discardFrames() {
        synchronized (lock) {
            generation++;
            scratch = null;
            pending = null;
            ready = null;
            displayed = null;
            publishScheduled = false;
            main.removeCallbacks(publisher);
        }
    }

    void clear() {
        discardFrames();
        invalidate();
    }

    /** Called on the main thread. Further offers are ignored. */
    void close() {
        synchronized (lock) {
            closed = true;
            scratch = null;
            onFirstFrame = null;
            generation++;
            pending = null;
            ready = null;
            displayed = null;
            publishScheduled = false;
            main.removeCallbacks(publisher);
            CONVERTER.remove(worker);
        }
        invalidate();
    }

    private void convertPending() {
        while (true) {
            long delay;
            synchronized (lock) {
                if (closed || pending == null) {
                    working = false;
                    return;
                }
                delay = Math.max(0, lastStart + intervalMs - SystemClock.uptimeMillis());
            }
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    synchronized (lock) {
                        pending = null;
                        working = false;
                    }
                    return;
                }
            }
            Frame frame;
            synchronized (lock) {
                if (closed || pending == null) {
                    working = false;
                    return;
                }
                frame = pending;
                pending = null;
                lastStart = SystemClock.uptimeMillis();
            }
            Bitmap bitmap = convert(frame);
            synchronized (lock) {
                if (!closed && frame.generation == generation) {
                    ready = bitmap;
                    if (!publishScheduled) {
                        publishScheduled = true;
                        main.post(publisher);
                    }
                }
            }
        }
    }

    private void publish() {
        boolean first;
        synchronized (lock) {
            publishScheduled = false;
            if (closed) return;
            first = displayed == null;
            displayed = ready;
            ready = null;
        }
        if (first && displayed != null && onFirstFrame != null) onFirstFrame.run();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(Color.BLACK);
        Bitmap bitmap = displayed;
        if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
        float scale = Math.min((float) getWidth() / bitmap.getWidth(),
                (float) getHeight() / bitmap.getHeight());
        float width = bitmap.getWidth() * scale;
        float height = bitmap.getHeight() * scale;
        float left = (getWidth() - width) / 2;
        float top = (getHeight() - height) / 2;
        destination.set(left, top, left + width, top + height);
        canvas.drawBitmap(bitmap, null, destination, paint);
    }

    private Bitmap convert(Frame frame) {
        int cw = (frame.width + 1) / 2, ch = (frame.height + 1) / 2;
        int uOffset = frame.width * frame.height, vOffset = uOffset + cw * ch;
        int edge = Math.max(maxEdge, Math.max(frame.width, frame.height));
        int w = Math.max(1, frame.width * maxEdge / edge);
        int h = Math.max(1, frame.height * maxEdge / edge);
        int outWidth = frame.rotation == 90 || frame.rotation == 270 ? h : w;
        int outHeight = frame.rotation == 90 || frame.rotation == 270 ? w : h;
        int[] pixels;
        synchronized (lock) {
            if (closed || frame.generation != generation) return null;
            if (scratch == null || scratch.length < w * h) scratch = new int[w * h];
            pixels = scratch;
        }
        byte[] data = frame.data;
        for (int y = 0; y < h; y++) {
            int sy = y * frame.height / h;
            for (int x = 0; x < w; x++) {
                int sx = x * frame.width / w;
                int c = (data[sy * frame.width + sx] & 255) - 16;
                int uv = (sy / 2) * cw + sx / 2;
                int d = (data[uOffset + uv] & 255) - 128;
                int e = (data[vOffset + uv] & 255) - 128;
                int r = clamp((298 * c + 409 * e + 128) >> 8);
                int g = clamp((298 * c - 100 * d - 208 * e + 128) >> 8);
                int b = clamp((298 * c + 516 * d + 128) >> 8);
                int dx = x, dy = y;
                switch (frame.rotation) {
                    case 90: dx = h - 1 - y; dy = x; break;
                    case 180: dx = w - 1 - x; dy = h - 1 - y; break;
                    case 270: dx = y; dy = w - 1 - x; break;
                }
                pixels[dy * outWidth + dx] = Color.rgb(r, g, b);
            }
        }
        return Bitmap.createBitmap(pixels, outWidth, outHeight, Bitmap.Config.ARGB_8888);
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static final class Frame {
        final byte[] data;
        final int width, height, rotation;
        final long generation;

        Frame(byte[] data, int width, int height, int rotation, long generation) {
            this.data = data;
            this.width = width;
            this.height = height;
            this.rotation = rotation;
            this.generation = generation;
        }
    }
}
