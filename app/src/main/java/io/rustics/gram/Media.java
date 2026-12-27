package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.TextureView;
import android.view.Surface;
import android.view.ViewOutlineProvider;
import android.graphics.Outline;
import android.graphics.SurfaceTexture;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;
import com.airbnb.lottie.LottieAnimationView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;

/** Local media viewer. Call show and close on the main thread. */
public final class Media {
    public interface ErrorSink { void error(String text); }
    interface Controls {
        Runnable previous();
        Runnable next();
        Runnable picture();
    }
    private static final long IMAGE_LIMIT = 16L * 1024 * 1024;
    private static final long TGS_LIMIT = 2L * 1024 * 1024;
    static final ExecutorService DECODER = Executors.newSingleThreadExecutor();
    private final Activity activity;
    private final ErrorSink errors;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private MediaPlayer player;
    private MusicControls music;
    private VideoView video;
    private LottieAnimationView animation;
    private ImageView image;
    private GifViewer gifViewer;
    private Future<?> loading;
    private int generation;
    private boolean counted;
    private boolean audible;

    boolean hasAudio(){return audible;}

    public Media(Activity activity, ErrorSink errors) {
        this.activity = activity;
        this.errors = errors;
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + .5f);
    }

    public void show(String kind, String path, String caption, Runnable displayed) {
        show(kind, path, caption, "", "", displayed);
    }
    public void show(String kind, String path, String caption, String title, String performer, Runnable displayed) {
        show(kind,path,caption,title,performer,displayed,null);
    }

    void show(String kind, String path, String caption, String title, String performer,
              Runnable displayed, Controls controls) {
        close();
        File file = path == null ? null : new File(path);
        if (file == null || !file.isFile() || !file.canRead()) {
            errors.error(Texts.get(R.string.ui_file_unavailable));
            return;
        }
        String name = file.getName().toLowerCase(java.util.Locale.ROOT);
        boolean photo = "photo".equals(kind);
        boolean webm = "webm".equals(kind);
        boolean note = "videoNote".equals(kind);
        boolean movie = "video".equals(kind) || note;
        boolean voice = "voice".equals(kind);
        boolean audio = "audio".equals(kind);
        boolean gif = "gif".equals(kind);
        boolean gifVideo = "gifVideo".equals(kind);
        boolean silentLoop = gif || gifVideo || webm;
        boolean sticker = "sticker".equals(kind);
        boolean tgs = "tgs".equals(kind) || sticker && name.endsWith(".tgs");
        boolean webp = "webp".equals(kind) || sticker && name.endsWith(".webp");
        long limit = (tgs || webm) ? TGS_LIMIT : (photo || webp || gif || gifVideo) ? IMAGE_LIMIT : (voice?24L:64L) * 1024 * 1024;
        if ((!photo && !movie && !voice && !audio && !tgs && !webp && !silentLoop) || file.length() > limit) {
            errors.error(Texts.get(R.string.ui_unsupported_format_or_file_too_large));
            return;
        }
        audible=voice || audio || movie;
        if(audible)MusicService.pauseForOtherAudio();
        int token = generation;
        counted = false;
        Runnable count = () -> {
            if (token == generation && !counted && dialog != null && dialog.isShowing()) {
                counted = true;
                if (displayed != null) displayed.run();
            }
        };
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        body.setPadding(dp(16), dp(12), dp(16), dp(12));
        FrameLayout frame = new FrameLayout(activity);
        int screen = activity.getResources().getDisplayMetrics().heightPixels;
        int height = Math.min(dp(320), screen / 2);
        if (photo || "video".equals(kind)) {
            height = Math.min(height, Math.max(dp(96),screen-dp(234)));
        }
        if (audio) {
            if (!performer.isEmpty()) {
                TextView artist = new TextView(activity);
                artist.setText(performer);
                body.addView(artist);
            }
            music = new MusicControls(body, token, count);
        } else {
            body.addView(frame, new LinearLayout.LayoutParams(-1, height));
        }
        if (caption != null && !caption.trim().isEmpty()) {
            TextView label = new TextView(activity);
            label.setText(caption);
            label.setPadding(0, dp(12), 0, 0);
            if (photo || "video".equals(kind)) {
                label.setMaxHeight(Math.max(dp(44),Math.min(dp(112),screen-height-dp(202))));
                label.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance());
            }
            body.addView(label);
        }
        if (silentLoop) {
            gifViewer = new GifViewer(activity);
            frame.addView(gifViewer, new FrameLayout.LayoutParams(-1, -1));
        } else if (photo || webp) {
            image = photo ? new ZoomPhoto(activity) : new ImageView(activity);
            if (photo) image.setContentDescription(Texts.get(R.string.ui_photo));
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            frame.addView(image, new FrameLayout.LayoutParams(-1, -1));
        } else if (tgs) {
            animation = new LottieAnimationView(activity);
            animation.setRepeatCount(-1);
            animation.setCacheComposition(false);
            animation.setFailureListener(error -> fail(token));
            frame.addView(animation, new FrameLayout.LayoutParams(-1, -1));
        } else if (note) {
            int side = Math.min(height, activity.getResources().getDisplayMetrics().widthPixels - dp(80));
            TextureView texture = new TextureView(activity);
            texture.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            texture.setClipToOutline(true);
            frame.addView(texture, new FrameLayout.LayoutParams(side, side, Gravity.CENTER));
            texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                public void onSurfaceTextureAvailable(SurfaceTexture surface, int w, int h) {
                    if (token != generation) return;
                    try {
                        player = new MediaPlayer();
                        Surface target = new Surface(surface);
                        player.setSurface(target);
                        target.release();
                        player.setDataSource(file.getAbsolutePath());
                        player.setOnPreparedListener(mp -> { if(token == generation) { mp.start(); count.run(); } });
                        player.setOnErrorListener((mp, what, extra) -> { fail(token); return true; });
                        player.prepareAsync();
                    } catch (Exception e) { fail(token); }
                }
                public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
                public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
                public void onSurfaceTextureUpdated(SurfaceTexture s) { }
            });
        } else if (movie) {
            video = new VideoView(activity);
            frame.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        } else if (voice) {
            Button toggle = new Button(activity);
            toggle.setText(Texts.get(R.string.ui_pause));
            frame.addView(toggle, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            toggle.setOnClickListener(v -> {
                if (player == null) return;
                try {
                    if (player.isPlaying()) {
                        player.pause();
                        toggle.setText(Texts.get(R.string.ui_play));
                    } else {
                        player.start();
                        toggle.setText(Texts.get(R.string.ui_pause));
                    }
                } catch (IllegalStateException ignored) { }
            });
        }
        if (photo || "video".equals(kind)) addTools(body, controls, token);
        dialog = new AlertDialog.Builder(activity)
                .setTitle(audio ? (title.isEmpty() ? Texts.get(R.string.ui_audio) : title)
                        : gif || gifVideo ? "GIF" : photo ? Texts.get(R.string.ui_photo) : movie ? Texts.get(R.string.ui_video) : voice ? Texts.get(R.string.ui_voice_message) : Texts.get(R.string.ui_sticker))
                .setView(body)
                .setPositiveButton(Texts.get(R.string.ui_close), (d, w) -> close())
                .create();
        dialog.setOnDismissListener(d -> {
            if (dialog == d) close();
        });
        int secure = android.view.WindowManager.LayoutParams.FLAG_SECURE;
        if ((activity.getWindow().getAttributes().flags & secure) != 0 && dialog.getWindow() != null)
            dialog.getWindow().addFlags(secure);
        dialog.show();
        try {
            if (silentLoop) {
                gifViewer.start(file, !gif, count, () -> fail(token));
            } else if (photo || webp || tgs) {
                loading = DECODER.submit(() -> {
                    try {
                        if (tgs) {
                            String json = readTgs(file);
                            main.post(() -> {
                                if (token != generation || animation == null) return;
                                try {
                                    LottieAnimationView view = animation;
                                    view.addLottieOnCompositionLoadedListener(composition -> {
                                        if (token != generation) return;
                                        view.playAnimation();
                                        afterDraw(view, count);
                                    });
                                    view.setAnimationFromJson(json, null);
                                } catch (RuntimeException e) { fail(token); }
                            });
                        } else {
                            Bitmap bitmap = decodeImage(file);
                            main.post(() -> {
                                if (token != generation || image == null) {
                                    bitmap.recycle();
                                    return;
                                }
                                image.setImageBitmap(bitmap);
                                afterDraw(image, count);
                            });
                        }
                    } catch (Exception | OutOfMemoryError e) {
                        main.post(() -> fail(token));
                    }
                });
            } else if (note) {
                // Playback starts after the texture surface becomes available.
            } else if (movie) {
                video.setOnInfoListener((mp, what, extra) -> {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) count.run();
                    return false;
                });
                video.setOnErrorListener((mp, what, extra) -> { fail(token); return true; });
                video.setVideoPath(file.getAbsolutePath());
                video.start();
            } else if (audio) {
                music.prepare(file);
            } else {
                player = new MediaPlayer();
                player.setOnPreparedListener(mp -> {
                    if (token != generation) return;
                    try { mp.start(); count.run(); }
                    catch (IllegalStateException e) { fail(token); }
                });
                player.setOnErrorListener((mp, what, extra) -> { fail(token); return true; });
                player.setDataSource(file.getAbsolutePath());
                player.prepareAsync();
            }
        } catch (Exception e) { fail(token); }
    }
    boolean visible() { return dialog != null && dialog.isShowing(); }

    int videoPosition() {
        return video == null || !visible() ? -1 : Math.max(0, video.getCurrentPosition());
    }

    private void addTools(LinearLayout body, Controls actions, int token) {
        LinearLayout tools = new LinearLayout(activity);
        tools.setGravity(Gravity.CENTER);
        Ui ui = new Ui(activity);
        if (actions != null) {
            tool(ui,tools,R.drawable.ic_album_previous,R.string.viewer_previous,actions.previous(),token);
        }
        if (image instanceof ZoomPhoto) {
            ZoomPhoto zoom = (ZoomPhoto) image;
            tool(ui,tools,R.drawable.ic_photo_zoom_out,R.string.photo_zoom_out,zoom::zoomOut,token);
            tool(ui,tools,R.drawable.ic_photo_zoom_in,R.string.photo_zoom_in,zoom::zoomIn,token);
        }
        if (actions != null) {
            tool(ui,tools,R.drawable.ic_picture,R.string.viewer_picture,actions.picture(),token);
            tool(ui,tools,R.drawable.ic_album_next,R.string.viewer_next,actions.next(),token);
        }
        if (tools.getChildCount() != 0) body.addView(tools,1,new LinearLayout.LayoutParams(-1, dp(48)));
    }

    private void tool(Ui ui,LinearLayout bar,int icon,int desc,Runnable action,int token) {
        if (action == null) return;
        bar.addView(ui.icon(icon, Texts.get(desc), () -> {
            if (token == generation && visible()) action.run();
        }),dp(48),dp(48));
    }

    private final class MusicControls {
        private final int token;
        private final Runnable count;
        private final Button toggle;
        private final SeekBar position;
        private final TextView time;
        private final Runnable refresh = this::refresh;
        private boolean dragging;

        MusicControls(LinearLayout body, int token, Runnable count) {
            this.token = token;
            this.count = count;
            toggle = new Button(activity);
            toggle.setText(Texts.get(R.string.ui_preparing));
            toggle.setEnabled(false);
            toggle.setOnClickListener(v -> {
                if (token != generation || player == null) return;
                try {
                    if (player.isPlaying()) {
                        player.pause();
                        stopped();
                    } else {
                        start();
                    }
                } catch (RuntimeException e) {
                    fail(token);
                }
            });
            body.addView(toggle);

            position = new SeekBar(activity);
            position.setContentDescription(Texts.get(R.string.ui_playback_position));
            position.setEnabled(false);
            position.setMax(0);
            position.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
                @Override public void onStopTrackingTouch(SeekBar bar) {
                    dragging = false;
                    seek(bar.getProgress());
                }
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    time.setText(playbackTime(progress) + " / " + playbackTime(bar.getMax()));
                    if (fromUser && !dragging) seek(progress);
                }
            });
            body.addView(position, new LinearLayout.LayoutParams(-1, -2));
            time = new TextView(activity);
            body.addView(time);
        }

        void prepare(File file) throws IOException {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setOnPreparedListener(mp -> {
                if (token != generation) return;
                try {
                    int duration = Math.max(0, mp.getDuration());
                    position.setMax(duration);
                    position.setEnabled(duration > 0);
                    toggle.setEnabled(true);
                    start();
                } catch (RuntimeException e) {
                    fail(token);
                }
            });
            player.setOnCompletionListener(mp -> {
                if (token != generation) return;
                stopped();
                if (!dragging) position.setProgress(position.getMax());
            });
            player.setOnSeekCompleteListener(mp -> {
                if (token == generation) refresh();
            });
            player.setOnErrorListener((mp, what, extra) -> { fail(token); return true; });
            player.setDataSource(file.getAbsolutePath());
            player.prepareAsync();
        }

        private void start() {
            player.start();
            toggle.setText(Texts.get(R.string.ui_pause));
            count.run();
            refresh();
        }

        private void stopped() {
            main.removeCallbacks(refresh);
            toggle.setText(Texts.get(R.string.ui_play));
        }

        private void seek(int millis) {
            if (token != generation || !position.isEnabled()) return;
            try {
                player.seekTo(millis);
            } catch (RuntimeException e) {
                fail(token);
            }
        }

        private void refresh() {
            main.removeCallbacks(refresh);
            if (token != generation) return;
            try {
                if (!dragging && position.isEnabled()) {
                    int progress = player.getCurrentPosition();
                    position.setProgress(progress);
                    time.setText(playbackTime(progress) + " / " + playbackTime(position.getMax()));
                }
                if (player.isPlaying() && position.isEnabled()) main.postDelayed(refresh, 500);
            } catch (RuntimeException e) {
                fail(token);
            }
        }
    }

    static String playbackTime(int millis) {
        int seconds = millis / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private static Bitmap decodeImage(File file) throws IOException {
        return decodeImage(file,1600);
    }

    static Bitmap decodeImage(File file,int max) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0)
            throw new IOException("Invalid image");
        int sample = 1;
        while (options.outWidth / sample > max || options.outHeight / sample > max)
            sample *= 2;
        options.inSampleSize = sample;
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap result = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        if (result == null) throw new IOException("Invalid image");
        return result;
    }

    private static void afterDraw(View view, Runnable count) {
        class DrawListener implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
            final ViewTreeObserver observer = view.getViewTreeObserver();
            void remove() {
                if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                else view.getViewTreeObserver().removeOnPreDrawListener(this);
                view.removeOnAttachStateChangeListener(this);
            }
            @Override public boolean onPreDraw() {
                if (!view.isShown() || view.getWidth() == 0 || view.getHeight() == 0) return true;
                remove();
                view.post(count);
                return true;
            }
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { remove(); }
        }
        DrawListener listener = new DrawListener();
        listener.observer.addOnPreDrawListener(listener);
        view.addOnAttachStateChangeListener(listener);
        view.invalidate();
    }

    private static String readTgs(File file) throws IOException {
        try (InputStream input = new GZIPInputStream(new FileInputStream(file));
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (output.size() + n > TGS_LIMIT) throw new IOException("TGS too large");
                output.write(buffer, 0, n);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void fail(int token) {
        if (token != generation) return;
        close();
        errors.error(Texts.get(R.string.ui_couldnt_open_the_media_file));
    }

    public Runnable onClosed;
    public void close() {
        audible=false;
        generation++;
        if (music != null) {
            main.removeCallbacks(music.refresh);
            music = null;
        }
        if (loading != null) { loading.cancel(true); loading = null; }
        if (gifViewer != null) { gifViewer.close(); gifViewer = null; }
        if (player != null) {
            player.setOnPreparedListener(null);
            player.setOnErrorListener(null);
            player.setOnCompletionListener(null);
            player.setOnSeekCompleteListener(null);
            player.release();
            player = null;
        }
        if (video != null) {
            video.setOnErrorListener(null);
            video.setOnInfoListener(null);
            video.stopPlayback();
            video = null;
        }
        if (animation != null) {
            animation.cancelAnimation();
            animation = null;
        }
        if (image != null) { image.setImageDrawable(null); image = null; }
        AlertDialog current = dialog;
        dialog = null;
        if (current != null) current.dismiss();
        Runnable listener = onClosed;
        onClosed = null;
        if (listener != null) listener.run();
    }
}
