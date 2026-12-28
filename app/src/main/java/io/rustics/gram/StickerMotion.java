package io.rustics.gram;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.airbnb.lottie.LottieComposition;
import com.airbnb.lottie.LottieCompositionFactory;
import com.airbnb.lottie.LottieDrawable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** One inline player. Its owner admits at most one video player at a time. */
final class StickerMotion extends FrameLayout {
    interface Failure { void failed(StickerMotion motion); }
    private LottieDrawable animation;
    private MediaPlayer player;
    private Surface surface;
    private TextureView texture;
    private ImageView cover;
    private int videoWidth, videoHeight;
    private boolean stopped;
    private final Runnable firstFrameTimeout = this::fail;
    private final Failure failed;

    StickerMotion(Context context, Failure failed) {
        super(context);
        this.failed = failed;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    static LottieComposition readTgs(String path) {
        try {
            File file = new File(path);
            if (!file.isFile() || file.length() <= 0 || file.length() > 262144) return null;
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream in = new GZIPInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (data.size() + n > 512 * 1024) return null;
                    data.write(buffer, 0, n);
                }
            }
            LottieComposition composition = LottieCompositionFactory.fromJsonStringSync(
                    new String(data.toByteArray(), StandardCharsets.UTF_8), null).getValue();
            if (composition == null || composition.getBounds().width() <= 0 ||
                    composition.getBounds().height() <= 0 || composition.getBounds().width() > 4096 ||
                    composition.getBounds().height() > 4096 || composition.getDuration() <= 0 ||
                    composition.getDuration() > 30000) return null;
            return composition;
        } catch (Exception ignored) {
            return null;
        }
    }

    static Bitmap poster(LottieComposition composition, int edge) {
        if (composition == null) return null;
        LottieDrawable drawable = new LottieDrawable();
        drawable.setComposition(composition);
        drawable.setBounds(0, 0, edge, edge);
        Bitmap bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        int[] pixels = new int[edge * edge];
        for (float progress : new float[]{0f, .2f, .5f, .8f}) {
            bitmap.eraseColor(0);
            drawable.setProgress(progress);
            drawable.draw(canvas);
            bitmap.getPixels(pixels, 0, edge, 0, 0, edge, edge);
            for (int pixel : pixels) if ((pixel >>> 24) != 0) return bitmap;
        }
        bitmap.recycle();
        return null;
    }

    void playTgs(LottieComposition composition) {
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        animation = new LottieDrawable();
        animation.setComposition(composition);
        animation.setRepeatMode(LottieDrawable.RESTART);
        animation.setRepeatCount(ValueAnimator.INFINITE);
        image.setImageDrawable(animation);
        addView(image, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        animation.setVisible(true, false);
        animation.playAnimation();
    }

    static boolean validWebm(String path) {
        android.media.MediaMetadataRetriever video = new android.media.MediaMetadataRetriever();
        try {
            File file = new File(path);
            if (!file.isFile() || file.length() <= 0 || file.length() > 262144) return false;
            video.setDataSource(path);
            int width = Integer.parseInt(video.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(video.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            String duration = video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            return width > 0 && height > 0 && width <= 1024 && height <= 1024 &&
                    (duration == null || Long.parseLong(duration) <= 30000);
        } catch (RuntimeException ignored) {
            return false;
        } finally {
            try { video.release(); } catch (Exception ignored) {}
        }
    }

    void playWebm(String path, Bitmap poster) {
        File file = new File(path);
        if (!file.isFile() || file.length() <= 0 || file.length() > 262144) {
            fail();
            return;
        }
        postDelayed(firstFrameTimeout, 10000);
        texture = new TextureView(getContext());
        texture.setOpaque(false);
        texture.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture source, int width, int height) {
                if (stopped) return;
                try {
                    surface = new Surface(source);
                    MediaPlayer current = new MediaPlayer();
                    player = current;
                    current.setSurface(surface);
                    current.setVolume(0f, 0f);
                    current.setLooping(true);
                    current.setDataSource(path);
                    current.setOnPreparedListener(mp -> {
                        if (!stopped && player == mp) {
                            try { mp.start(); } catch (RuntimeException e) { fail(); }
                        }
                    });
                    current.setOnVideoSizeChangedListener((mp, w, h) -> {
                        if (!stopped && player == mp) {
                            videoWidth = w; videoHeight = h;
                            fitVideo();
                        }
                    });
                    current.setOnInfoListener((mp, what, extra) -> {
                        if (!stopped && player == mp && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START)
                            reveal();
                        return false;
                    });
                    current.setOnErrorListener((mp, what, extra) -> {
                        if (!stopped && player == mp) fail();
                        return true;
                    });
                    current.prepareAsync();
                } catch (Exception e) {
                    fail();
                }
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture source, int width, int height) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture source) {
                releaseVideo();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture source) { reveal(); }
        });
        addView(texture, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (poster != null) {
            cover = new ImageView(getContext());
            cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
            cover.setImageBitmap(poster);
            cover.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(cover, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
    }

    private void reveal() {
        if (!stopped && cover != null) {
            removeCallbacks(firstFrameTimeout);
            cover.setVisibility(INVISIBLE);
            cover = null;
        }
    }

    private void fitVideo() {
        if (texture == null || videoWidth <= 0 || videoHeight <= 0 ||
                texture.getWidth() <= 0 || texture.getHeight() <= 0) return;
        float videoAspect = (float) videoWidth / videoHeight;
        float viewAspect = (float) texture.getWidth() / texture.getHeight();
        Matrix transform = new Matrix();
        transform.setScale(Math.min(1f, videoAspect / viewAspect),
                Math.min(1f, viewAspect / videoAspect), texture.getWidth() / 2f, texture.getHeight() / 2f);
        texture.setTransform(transform);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        post(this::fitVideo);
    }

    private void fail() {
        if (!stopped) {
            stop();
            post(() -> failed.failed(this));
        }
    }

    private void releaseVideo() {
        if (player != null) {
            player.setOnPreparedListener(null);
            player.setOnInfoListener(null);
            player.setOnVideoSizeChangedListener(null);
            player.setOnErrorListener(null);
            player.release();
            player = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
    }

    void stop() {
        stopped = true;
        removeCallbacks(firstFrameTimeout);
        if (animation != null) {
            animation.cancelAnimation();
            animation = null;
        }
        releaseVideo();
        removeAllViews();
        texture = null;
        cover = null;
    }
}
