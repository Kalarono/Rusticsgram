package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.ImageView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowMediaExtractor;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.shadows.ShadowLooper;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class GifViewerTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    // Two 1x1 frames with distinct palette indexes and a looping extension.
    private File animation() throws Exception {
        String hex = "47494638396101000100800000ffffff000000"
                + "21ff0b4e45545343415045322e300301000000"
                + "21f904000a0000002c0000000001000100000202440100"
                + "21f904000a0000002c00000000010001000002024c01003b";
        File file = files.newFile("animation");
        try (FileOutputStream out = new FileOutputStream(file)) {
            for (int i = 0; i < hex.length(); i += 2)
                out.write(Integer.parseInt(hex.substring(i, i + 2), 16));
        }
        return file;
    }

    private boolean containsText(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (containsText(group.getChildAt(i), text)) return true;
        }
        return false;
    }

    private TextureView findTexture(View view) {
        if (view instanceof TextureView) return (TextureView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextureView texture = findTexture(group.getChildAt(i));
                if (texture != null) return texture;
            }
        }
        return null;
    }

    private Drawable findAnimation(View view) {
        if (view instanceof ImageView && ((ImageView) view).getDrawable() instanceof AnimatedImageDrawable)
            return ((ImageView) view).getDrawable();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Drawable animation = findAnimation(group.getChildAt(i));
                if (animation != null) return animation;
            }
        }
        return null;
    }

    @Test public void opensExtensionlessGifWithTitleAndCaption() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        ArrayList<String> errors = new ArrayList<>();
        Media media = new Media(activity, errors::add);
        media.show("gif", animation().getAbsolutePath(), "A caption", null);
        try {
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(errors.toString(), errors.isEmpty());
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            assertTrue(containsText(dialog.getWindow().getDecorView(), "GIF"));
            assertTrue(containsText(dialog.getWindow().getDecorView(), "A caption"));
        } finally {
            media.close();
        }
    }

    @Test public void rejectsOversizedGifAndVideoBeforeOpening() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        ArrayList<String> errors = new ArrayList<>();
        Media media = new Media(activity, errors::add);
        File file = files.newFile("too-large");
        try (RandomAccessFile output = new RandomAccessFile(file, "rw")) {
            output.setLength(16L * 1024 * 1024 + 1);
        }
        try {
            media.show("gif", file.getAbsolutePath(), "", null);
            media.show("gifVideo", file.getAbsolutePath(), "", null);
            assertEquals(2, errors.size());
        } finally {
            media.close();
        }
    }

    @Test public void rejectsOversizedCanvasWithoutCountingAView() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        ArrayList<String> errors = new ArrayList<>();
        Media media = new Media(activity, errors::add);
        File file = files.newFile("large-canvas");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[] {'G', 'I', 'F', '8', '9', 'a', -1, -1, 1, 0});
        }
        int[] displayed = {0};
        try {
            media.show("gif", file.getAbsolutePath(), "", () -> displayed[0]++);
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (errors.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
                ShadowLooper.idleMainLooper();
            }
            assertEquals(1, errors.size());
            assertEquals(0, displayed[0]);
        } finally {
            media.close();
        }
    }

    @Test public void videoAnimationUsesGifTitle() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        ArrayList<String> errors = new ArrayList<>();
        Media media = new Media(activity, errors::add);
        File file = files.newFile("video-without-extension");
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(1); }
        try {
            media.show("gifVideo", file.getAbsolutePath(), "Video caption", null);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            assertTrue(containsText(dialog.getWindow().getDecorView(), "GIF"));
            assertTrue(containsText(dialog.getWindow().getDecorView(), "Video caption"));
        } finally {
            media.close();
        }
    }

    @Test
    @Config(sdk = 34)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void reopensWhileOldDecodeIsPendingAndCountsOnlyTheDrawnGif() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        ArrayList<String> errors = new ArrayList<>();
        Media media = new Media(activity, errors::add);
        File invalid = files.newFile("invalid");
        try (FileOutputStream out = new FileOutputStream(invalid)) { out.write(1); }
        File valid = animation();
        int[] oldDisplayed = {0}, newDisplayed = {0};
        Bitmap bitmap = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888);
        try {
            media.show("gif", invalid.getAbsolutePath(), "Old", () -> oldDisplayed[0]++);
            // Let the decoder post its failure while the main looper remains paused.
            Thread.sleep(100);
            media.show("gif", valid.getAbsolutePath(), "New", () -> newDisplayed[0]++);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            View decor = dialog.getWindow().getDecorView();
            int width = View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY);
            int height = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY);
            long deadline = System.nanoTime() + 8_000_000_000L;
            while (newDisplayed[0] == 0 && errors.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
                ShadowLooper.idleMainLooper();
                decor.measure(width, height);
                decor.layout(0, 0, 360, 720);
                decor.draw(new Canvas(bitmap));
                ShadowLooper.idleMainLooper();
            }
            assertEquals(errors.toString(), 1, newDisplayed[0]);
            assertEquals(0, oldDisplayed[0]);
            assertTrue(dialog.isShowing());
            assertTrue(containsText(decor, "New"));
            AnimatedImageDrawable animation = (AnimatedImageDrawable) findAnimation(decor);
            assertNotNull(animation);
            assertEquals(AnimatedImageDrawable.REPEAT_INFINITE, animation.getRepeatCount());
            ShadowLooper.idleMainLooper();
            assertEquals(1, newDisplayed[0]);
        } finally {
            media.close();
            bitmap.recycle();
        }
    }

    @Test public void videoLoopIsMutedAndNeverRequestsAudioFocus() throws Exception {
        silentLoop("gifVideo","video/avc");
    }

    @Test @Config(sdk=34)
    public void openingAWebmStickerDoesNotInterruptMusic() throws Exception {
        silentLoop("webm","video/x-vnd.on2.vp9");
    }

    private void silentLoop(String kind,String mime) throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().visible().get();
        ArrayList<String> errors = new ArrayList<>();
        Media media = new Media(activity, errors::add);
        File file = files.newFile("video");
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(1); }
        // Supply platform metadata and player behavior through Robolectric's media shadows.
        DataSource source = DataSource.toDataSource(file.getAbsolutePath());
        ShadowMediaExtractor.addTrack(source, MediaFormat.createVideoFormat(mime, 2, 2),
                new byte[0]);
        ShadowMediaPlayer.addMediaInfo(source, new ShadowMediaPlayer.MediaInfo(60_000, 0));
        MediaPlayer[] player = {null};
        ShadowMediaPlayer[] shadow = {null};
        ShadowMediaPlayer.setCreateListener((mp, s) -> { player[0] = mp; shadow[0] = s; });
        SurfaceTexture surface = new SurfaceTexture(0);
        int[] displayed = {0};
        try {
            media.show(kind, file.getAbsolutePath(), "", () -> displayed[0]++);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            TextureView texture = null;
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (texture == null && errors.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
                ShadowLooper.idleMainLooper();
                texture = findTexture(dialog.getWindow().getDecorView());
            }
            assertEquals(errors.toString(), 0, errors.size());
            assertNotNull(texture);
            assertFalse(texture.isOpaque());
            assertTrue(texture.getParent() instanceof GifViewer);
            GifViewer viewer = (GifViewer) texture.getParent();
            Object originalAttachInfo = ReflectionHelpers.getField(viewer, "mAttachInfo");
            Object attachInfo = originalAttachInfo != null ? originalAttachInfo
                    : ReflectionHelpers.getField(activity.getWindow().getDecorView(), "mAttachInfo");
            assertNotNull(attachInfo);
            if (originalAttachInfo == null) ReflectionHelpers.setField(viewer, "mAttachInfo", attachInfo);
            int originalVisibility = ReflectionHelpers.getField(attachInfo, "mWindowVisibility");
            // Robolectric's dialog root can remain GONE even after Activity.visible().
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE);
            try {
                TextureView.SurfaceTextureListener listener = texture.getSurfaceTextureListener();
                assertNotNull(listener);
                listener.onSurfaceTextureAvailable(surface, 100, 100);
                ShadowLooper.idleMainLooper();
                assertNotNull(player[0]);
                StringBuilder details = new StringBuilder("state=").append(shadow[0].getState())
                        .append(", visibility=").append(viewer.getWindowVisibility())
                        .append(", errors=").append(errors);
                assertTrue(details.toString(), player[0].isPlaying());
                assertTrue(player[0].isLooping());
                assertEquals(0f, shadow[0].getLeftVolume(), 0f);
                assertEquals(0f, shadow[0].getRightVolume(), 0f);
                ShadowAudioManager audio = Shadow.extract(activity.getSystemService(Context.AUDIO_SERVICE));
                assertNull(audio.getLastAudioFocusRequest());
                assertEquals(0, displayed[0]);
                listener.onSurfaceTextureUpdated(surface);
                listener.onSurfaceTextureUpdated(surface);
                assertEquals(1, displayed[0]);
                ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.GONE);
                viewer.dispatchWindowVisibilityChanged(View.GONE);
                assertFalse(player[0].isPlaying());
                ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE);
                viewer.dispatchWindowVisibilityChanged(View.VISIBLE);
                assertTrue(player[0].isPlaying());
            } finally {
                ReflectionHelpers.setField(attachInfo, "mWindowVisibility", originalVisibility);
                if (originalAttachInfo == null) ReflectionHelpers.setField(viewer, "mAttachInfo", null);
            }
            media.close();
            assertEquals(ShadowMediaPlayer.State.END, shadow[0].getState());
        } finally {
            media.close();
            surface.release();
            ShadowMediaPlayer.setCreateListener(null);
            ShadowMediaPlayer.resetStaticState();
            ShadowMediaExtractor.reset();
        }
    }
}
