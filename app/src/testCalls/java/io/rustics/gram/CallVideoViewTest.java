package io.rustics.gram;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Looper;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CallVideoViewTest {
    private static byte[] grayFrame() {
        return new byte[] {16, 80, (byte) 145, (byte) 235, (byte) 128, (byte) 128};
    }

    private static Bitmap draw(CallVideoView view, int width, int height) {
        view.layout(0, 0, width, height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }

    private static void offer(CallVideoView view, byte[] frame, int width, int height, int rotation)
            throws Exception {
        Thread thread = new Thread(() -> view.offer(frame, width, height, rotation));
        thread.start();
        thread.join(1000);
        assertFalse("offer must return without waiting for conversion", thread.isAlive());
    }

    private static void awaitPixel(CallVideoView view, int x, int y, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        int actual;
        do {
            org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
            actual = Color.red(draw(view, 2, 2).getPixel(x, y));
            if (Math.abs(actual - expected) <= 2) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        assertEquals(expected, actual, 2);
    }

    @Test public void rendersRotatedIncomingPixels() throws Exception {
        CallVideoView view = new CallVideoView(RuntimeEnvironment.getApplication());
        try {
            offer(view, grayFrame(), 2, 2, 90);
            awaitPixel(view, 0, 0, 150);
            Bitmap bitmap = draw(view, 2, 2);
            assertEquals(150, Color.red(bitmap.getPixel(0, 0)), 2);
            assertEquals(74, Color.red(bitmap.getPixel(1, 1)), 2);
            offer(view, grayFrame(), 2, 2, 180);
            awaitPixel(view, 0, 0, 255);
            offer(view, grayFrame(), 2, 2, 270);
            awaitPixel(view, 0, 0, 74);
            offer(view, grayFrame(), 2, 2, 0);
            awaitPixel(view, 1, 1, 255);
        } finally {
            view.close();
        }
    }

    @Test public void clearAndCloseKeepLateFramesOffScreen() throws Exception {
        CallVideoView view = new CallVideoView(RuntimeEnvironment.getApplication());
        offer(view, grayFrame(), 2, 2, 0);
        awaitPixel(view, 1, 1, 255);
        offer(view, grayFrame(), 2, 2, 90);
        view.clear();
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertEquals(Color.BLACK, draw(view, 2, 2).getPixel(1, 1));
        offer(view, grayFrame(), 2, 2, 0);
        awaitPixel(view, 1, 1, 255);
        view.close();
        offer(view, grayFrame(), 2, 2, 0);
        org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
        assertEquals(Color.BLACK, draw(view, 2, 2).getPixel(1, 1));
    }

    @Test public void rejectsInvalidFramesAndKeepsBlackBackground() throws Exception {
        CallVideoView view = new CallVideoView(RuntimeEnvironment.getApplication());
        try {
            offer(view, new byte[2], 2, 2, 0);
            offer(view, new byte[6], Integer.MAX_VALUE, Integer.MAX_VALUE, 0);
            offer(view, grayFrame(), 2, 2, 45);
            org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
            assertEquals(Color.BLACK, draw(view, 2, 2).getPixel(0, 0));
        } finally {
            view.close();
        }
    }

    @Test public void rendersOddSizedChromaAndLetterboxes() throws Exception {
        CallVideoView view = new CallVideoView(RuntimeEnvironment.getApplication());
        try {
            // Three luminance samples share two chroma samples.
            byte[] frame = {81, 81, 41, 90, (byte) 240, (byte) 240, 110};
            offer(view, frame, 3, 1, 0);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            int pixel;
            do {
                org.robolectric.shadows.ShadowLooper.shadowMainLooper().idle();
                pixel = draw(view, 3, 1).getPixel(0, 0);
                if (Color.red(pixel) > 250) break;
                Thread.sleep(5);
            } while (System.nanoTime() < deadline);
            assertTrue(Color.red(pixel) > 250);
            Bitmap natural = draw(view, 3, 1);
            assertTrue(Color.blue(natural.getPixel(2, 0)) > 250);
            Bitmap fitted = draw(view, 6, 4);
            assertEquals(Color.BLACK, fitted.getPixel(2, 0));
            assertEquals(Color.BLACK, fitted.getPixel(2, 3));
            assertTrue(Color.red(fitted.getPixel(0, 1)) > 250);
        } finally {
            view.close();
        }
    }}
