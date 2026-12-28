package io.rustics.gram;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Movie;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A silent, bounded animation viewer. All view and player operations run on the main thread. */
final class GifViewer extends FrameLayout {
    private static final long FILE_LIMIT = 16L * 1024 * 1024;
    private static final long FRAME_PIXELS_LIMIT = 32L * 1024 * 1024;
    private static final int MAX_SIDE = 2048;
    private static final int MAX_PIXELS = 4 * 1024 * 1024;
    private static final int MAX_FRAMES = 256;
    private static final int DISPLAY_SIDE = 1024;
    private static final long START_TIMEOUT_MS = 10_000;
    private static final ThreadPoolExecutor DECODER = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), task -> {
                Thread thread = new Thread(task, "gif-decoder");
                thread.setDaemon(true);
                return thread;
            });

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::failed;
    private Future<?> loading;
    private Runnable displayed;
    private Runnable failure;
    private boolean closed;
    private boolean shown;
    private boolean drawPosted;
    private Drawable drawable;
    private MovieView movieView;
    private TextureView texture;
    private MediaPlayer player;
    private File videoFile;
    private int videoWidth, videoHeight;
    private boolean videoPrepared;
    private boolean videoStarted;

    GifViewer(Context context) {
        super(context);
    }

    void start(File file, boolean video, Runnable onDisplayed, Runnable onFailure) {
        if (closed) return;
        displayed = onDisplayed;
        failure = onFailure;
        main.postDelayed(timeout, START_TIMEOUT_MS);
        try {
            WeakReference<GifViewer> viewer = new WeakReference<>(this);
            Handler ui = main;
            loading = DECODER.submit(() -> decode(file, video, viewer, ui));
        } catch (RuntimeException e) {
            failed();
        }
    }

    // A native decoder may outlive cancellation. Its task must not retain the Activity or view.
    private static void decode(File file, boolean video, WeakReference<GifViewer> reference,
                               Handler ui) {
        try {
            if (!file.isFile() || file.length() <= 0 || file.length() > FILE_LIMIT)
                throw new IOException("Invalid animation file");
            if (video) {
                int[] size = videoSize(file);
                ui.post(() -> {
                    GifViewer viewer = reference.get();
                    if (viewer != null && !viewer.closed) viewer.showVideo(file, size[0], size[1]);
                });
            } else {
                validateGif(file);
                Object decoded = Build.VERSION.SDK_INT >= 28
                        ? Api28.decode(file) : decodeMovie(file);
                ui.post(() -> {
                    GifViewer viewer = reference.get();
                    if (viewer == null || viewer.closed) {
                        if (decoded instanceof Animatable) ((Animatable) decoded).stop();
                        return;
                    }
                    try { viewer.showImage(decoded); }
                    catch (RuntimeException | OutOfMemoryError e) { viewer.failed(); }
                });
            }
        } catch (Exception | OutOfMemoryError e) {
            ui.post(() -> {
                GifViewer viewer = reference.get();
                if (viewer != null) viewer.failed();
            });
        }
    }

    private static boolean validSize(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE
                && (long) width * height <= MAX_PIXELS;
    }

    private static void checkSize(int width, int height) throws IOException {
        if (!validSize(width, height))
            throw new IOException("Animation dimensions are too large");
    }

    private static int littleShort(DataInputStream input) throws IOException {
        return input.readUnsignedByte() | (input.readUnsignedByte() << 8);
    }

    private static void skipBytes(DataInputStream input, int count) throws IOException {
        while (count > 0) {
            int skipped = input.skipBytes(count);
            if (skipped == 0) {
                input.readUnsignedByte();
                skipped = 1;
            }
            count -= skipped;
        }
    }

    private static void skipBlocks(DataInputStream input) throws IOException {
        int size;
        while ((size = input.readUnsignedByte()) != 0) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
            skipBytes(input, size);
        }
    }

    // Validate the logical canvas and frame count before handing compressed data to native decoders.
    private static void validateGif(File file) throws IOException {
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            byte[] header = new byte[6];
            input.readFully(header);
            String signature = new String(header, java.nio.charset.StandardCharsets.US_ASCII);
            if (!"GIF87a".equals(signature) && !"GIF89a".equals(signature))
                throw new IOException("Invalid GIF signature");
            int width = littleShort(input), height = littleShort(input);
            checkSize(width, height);
            int packed = input.readUnsignedByte();
            input.readUnsignedByte(); // Background color index
            input.readUnsignedByte(); // Pixel aspect ratio
            if ((packed & 0x80) != 0) skipBytes(input, 3 << ((packed & 7) + 1));
            int frames = 0;
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                int marker = input.readUnsignedByte();
                if (marker == 0x3b) {
                    if (frames == 0) throw new IOException("Empty GIF");
                    return;
                }
                if (marker == 0x21) {
                    input.readUnsignedByte(); // Extension label
                    skipBlocks(input);
                } else if (marker == 0x2c) {
                    int left = littleShort(input), top = littleShort(input);
                    int frameWidth = littleShort(input), frameHeight = littleShort(input);
                    if (frameWidth <= 0 || frameHeight <= 0
                            || left + frameWidth > width || top + frameHeight > height
                            || ++frames > MAX_FRAMES
                            || (long) width * height * frames > FRAME_PIXELS_LIMIT)
                        throw new IOException("Invalid or oversized GIF frames");
                    int flags = input.readUnsignedByte();
                    if ((flags & 0x80) != 0) skipBytes(input, 3 << ((flags & 7) + 1));
                    int codeSize = input.readUnsignedByte();
                    if (codeSize < 2 || codeSize > 8) throw new IOException("Invalid GIF data");
                    skipBlocks(input);
                } else {
                    throw new IOException("Invalid GIF block");
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static Movie decodeMovie(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            Movie movie = Movie.decodeStream(input);
            if (movie == null) throw new IOException("Cannot decode GIF");
            checkSize(movie.width(), movie.height());
            return movie;
        }
    }

    @TargetApi(28)
    private static final class Api28 {
        static Drawable decode(File file) throws IOException {
            Drawable result = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file),
                    (decoder, info, source) -> {
                        int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                        if (!validSize(width, height) || !"image/gif".equals(info.getMimeType()))
                            throw new IllegalArgumentException("Invalid GIF dimensions or type");
                        float scale = Math.min(1f, (float) DISPLAY_SIDE / Math.max(width, height));
                        if (scale < 1f)
                            decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
                                    Math.max(1, Math.round(height * scale)));
                    });
            if (!(result instanceof AnimatedImageDrawable)) throw new IOException("Not an animated GIF");
            ((AnimatedImageDrawable) result).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
            return result;
        }
    }

    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("AppCompatCustomView") // Platform ImageDecoder drawable on API 28+.
    private void showImage(Object decoded) {
        if (decoded instanceof Movie) {
            movieView = new MovieView((Movie) decoded);
            addView(movieView, new FrameLayout.LayoutParams(-1, -1));
        } else {
            drawable = (Drawable) decoded;
            ImageView image = new ImageView(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    try {
                        super.onDraw(canvas);
                        if (drawable != null) firstDraw();
                    } catch (RuntimeException | OutOfMemoryError e) {
                        post(GifViewer.this::failed);
                    }
                }
            };
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImageDrawable(drawable);
            addView(image, new FrameLayout.LayoutParams(-1, -1));
            if (drawable instanceof Animatable && getWindowVisibility() == VISIBLE)
                ((Animatable) drawable).start();
        }
    }

    private void firstDraw() {
        if (closed || shown || drawPosted) return;
        drawPosted = true;
        post(this::markDisplayed);
    }

    private void markDisplayed() {
        if (closed) return;
        main.removeCallbacks(timeout);
        if (shown) return;
        shown = true;
        if (displayed != null) displayed.run();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // This callback can arrive while the superclass is being constructed.
        if (main == null || closed) return;
        main.removeCallbacks(timeout);
        if (visibility == VISIBLE && displayed != null
                && (!shown || (videoFile != null && !videoStarted)))
            main.postDelayed(timeout, START_TIMEOUT_MS);
        try {
            if (drawable instanceof Animatable) {
                if (visibility == VISIBLE) ((Animatable) drawable).start();
                else ((Animatable) drawable).stop();
            }
        } catch (RuntimeException e) { post(this::failed); }
        updateVideoPlayback(visibility);
    }

    private void updateVideoPlayback(int visibility) {
        if (player == null || !videoPrepared || closed) return;
        try {
            if (visibility == VISIBLE && !videoStarted) {
                player.start();
                videoStarted = true;
            } else if (visibility != VISIBLE && videoStarted) {
                player.pause();
                videoStarted = false;
            }
        } catch (RuntimeException e) { failed(); }
    }

    @SuppressWarnings("deprecation")
    private final class MovieView extends View {
        private Movie movie;
        private long started;

        MovieView(Movie movie) {
            super(GifViewer.this.getContext());
            this.movie = movie;
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (closed || movie == null || getWidth() == 0 || getHeight() == 0) return;
            try {
                long now = SystemClock.uptimeMillis();
                if (started == 0) started = now;
                int duration = movie.duration();
                movie.setTime((int) ((now - started) % (duration > 0 ? duration : 1000)));
                float scale = Math.min((float) getWidth() / movie.width(),
                        (float) getHeight() / movie.height());
                int save = canvas.save();
                try {
                    canvas.translate((getWidth() - movie.width() * scale) / 2f,
                            (getHeight() - movie.height() * scale) / 2f);
                    canvas.scale(scale, scale);
                    movie.draw(canvas, 0, 0);
                } finally {
                    canvas.restoreToCount(save);
                }
                firstDraw();
                if (isShown() && getWindowVisibility() == VISIBLE) postInvalidateOnAnimation();
            } catch (RuntimeException | OutOfMemoryError e) {
                post(GifViewer.this::failed);
            }
        }
    }

    private static int[] videoSize(File file) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    int width = format.getInteger(MediaFormat.KEY_WIDTH);
                    int height = format.getInteger(MediaFormat.KEY_HEIGHT);
                    checkSize(width, height);
                    return new int[] {width, height};
                }
            }
            throw new IOException("No video track");
        } finally {
            extractor.release();
        }
    }

    private void showVideo(File file, int width, int height) {
        if (closed) return;
        try {
            videoFile = file;
            videoWidth = width;
            videoHeight = height;
            texture = new TextureView(getContext());
            texture.setOpaque(false);
            texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int w, int h) {
                    if (closed) return;
                    main.removeCallbacks(timeout);
                    if (getWindowVisibility() == VISIBLE)
                        main.postDelayed(timeout, START_TIMEOUT_MS);
                    fitVideo(w, h);
                    try {
                        releasePlayer();
                        player = new MediaPlayer();
                        MediaPlayer current = player;
                        Surface target = new Surface(surface);
                        try { current.setSurface(target); } finally { target.release(); }
                        current.setOnPreparedListener(mp -> {
                            if (closed || player != mp) return;
                            try {
                                int width = mp.getVideoWidth(), height = mp.getVideoHeight();
                                if (width > 0 && height > 0) {
                                    checkSize(width, height);
                                    videoWidth = width;
                                    videoHeight = height;
                                    fitVideo(texture.getWidth(), texture.getHeight());
                                }
                                mp.setVolume(0f, 0f);
                                mp.setLooping(true);
                                videoPrepared = true;
                                updateVideoPlayback(getWindowVisibility());
                            } catch (Exception e) {
                                failed();
                            }
                        });
                        current.setOnErrorListener((mp, what, extra) -> {
                            if (!closed && player == mp) failed();
                            return true;
                        });
                        current.setDataSource(videoFile.getAbsolutePath());
                        current.prepareAsync();
                    } catch (Exception e) {
                        failed();
                    }
                }
                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int w, int h) {
                    if (!closed) fitVideo(w, h);
                }
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                    main.removeCallbacks(timeout);
                    releasePlayer();
                    if (!closed && getWindowVisibility() == VISIBLE)
                        main.postDelayed(timeout, START_TIMEOUT_MS);
                    return true;
                }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {
                    if (!closed && videoStarted) markDisplayed();
                }
            });
            addView(texture, new FrameLayout.LayoutParams(-1, -1));
        } catch (RuntimeException e) { failed(); }
    }

    private void fitVideo(int width, int height) {
        if (texture == null || width <= 0 || height <= 0 || videoWidth <= 0 || videoHeight <= 0)
            return;
        float scale = Math.min((float) width / videoWidth, (float) height / videoHeight);
        Matrix matrix = new Matrix();
        matrix.setScale(videoWidth * scale / width, videoHeight * scale / height,
                width / 2f, height / 2f);
        texture.setTransform(matrix);
    }

    private void releasePlayer() {
        videoPrepared = false;
        videoStarted = false;
        if (player == null) return;
        player.setOnPreparedListener(null);
        player.setOnErrorListener(null);
        player.release();
        player = null;
    }

    private void failed() {
        if (closed) return;
        Runnable callback = failure;
        close();
        if (callback != null) callback.run();
    }

    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        if (loading != null) {
            loading.cancel(true);
            loading = null;
            DECODER.purge();
        }
        releasePlayer();
        if (texture != null) {
            texture.setSurfaceTextureListener(null);
            texture = null;
        }
        if (drawable instanceof Animatable) ((Animatable) drawable).stop();
        drawable = null;
        if (movieView != null) {
            movieView.movie = null;
            movieView = null;
        }
        removeAllViews();
        videoFile = null;
        displayed = null;
        failure = null;
    }
}
