package io.rustics.gram;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ZoomPhotoTest {
    private ZoomPhoto photo() {
        ZoomPhoto view = new ZoomPhoto(RuntimeEnvironment.getApplication());
        view.layout(0, 0, 200, 200);
        Bitmap bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.RED);
        view.setImageBitmap(bitmap);
        return view;
    }

    private void touch(ImageView view, long time, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(1000, time, action, x, y, 0);
        try { view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    private void pointers(ImageView view, long time, int action, float x1, float x2) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        for (int i = 0; i < 2; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = i == 0 ? x1 : x2;
            coords[i].y = 100;
            coords[i].pressure = 1;
            coords[i].size = 1;
        }
        MotionEvent event = MotionEvent.obtain(1000, time, action, 2, props, coords,
                0, 0, 1, 1, 0, 0, 0, 0);
        try { view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    @Test public void fitsAndResetsWhenImageOrSizeChanges() throws Exception {
        ZoomPhoto view = photo();
        assertEquals(ImageView.ScaleType.FIT_CENTER, view.getScaleType());
        assertEquals(1f, view.zoomScale(), .01f);
        view.zoomIn();
        assertTrue(view.zoomScale() > 1f);
        view.setImageBitmap(Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888));
        assertEquals(1f, view.zoomScale(), .01f);
        view.zoomIn();
        view.layout(0, 0, 240, 200);
        assertEquals(1f, view.zoomScale(), .01f);
    }

    @Test public void pinchAndDoubleTapRespectLimits() throws Exception {
        ZoomPhoto view = photo();
        touch(view, 1000, MotionEvent.ACTION_DOWN, 60, 100);
        pointers(view, 1010, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 60, 140);
        pointers(view, 1030, MotionEvent.ACTION_MOVE, 40, 160);
        pointers(view, 1050, MotionEvent.ACTION_MOVE, 10, 190);
        pointers(view, 1060, MotionEvent.ACTION_MOVE, 0, 200);
        assertTrue(view.zoomScale() > 1f);
        pointers(view, 1070, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 200);
        touch(view, 1080, MotionEvent.ACTION_CANCEL, 0, 100);
        for (int i = 0; i < 20; i++) view.zoomIn();
        assertEquals(4f, view.zoomScale(), .01f);
        for (int i = 0; i < 20; i++) view.zoomOut();
        assertEquals(1f, view.zoomScale(), .01f);
        touch(view, 2000, MotionEvent.ACTION_DOWN, 100, 100);
        touch(view, 2040, MotionEvent.ACTION_UP, 100, 100);
        touch(view, 2150, MotionEvent.ACTION_DOWN, 100, 100);
        touch(view, 2190, MotionEvent.ACTION_UP, 100, 100);
        assertTrue(view.zoomScale() > 1f);
        touch(view, 2600, MotionEvent.ACTION_DOWN, 100, 100);
        touch(view, 2640, MotionEvent.ACTION_UP, 100, 100);
        touch(view, 2750, MotionEvent.ACTION_DOWN, 100, 100);
        touch(view, 2790, MotionEvent.ACTION_UP, 100, 100);
        assertEquals(1f, view.zoomScale(), .01f);
    }

    @Test public void keyboardAndAccessibilityExposeZoomActions() throws Exception {
        ZoomPhoto view = photo();
        assertTrue(view.isFocusable());
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_PLUS, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PLUS)));
        assertTrue(view.zoomScale() > 1f);
        assertTrue(view.onKeyDown(KeyEvent.KEYCODE_MINUS, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MINUS)));
        AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
        assertTrue(info.getActionList().stream().anyMatch(a -> a.getId() == R.id.photo_zoom_in));
        assertTrue(view.performAccessibilityAction(R.id.photo_zoom_in, null));
        assertTrue(view.zoomScale() > 1f);
        assertTrue(view.performAccessibilityAction(R.id.photo_zoom_reset, null));
        assertEquals(1f, view.zoomScale(), .01f);
        info.recycle();
    }

    @Test public void panCannotExposeSpaceBeyondImageEdges() throws Exception {
        ZoomPhoto view = photo();
        view.zoomIn();
        touch(view, 3000, MotionEvent.ACTION_DOWN, 100, 100);
        touch(view, 3020, MotionEvent.ACTION_MOVE, 1000, 100);
        touch(view, 3040, MotionEvent.ACTION_UP, 1000, 100);
        Bitmap result = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(result));
        assertEquals(Color.RED, result.getPixel(1, 100));
        assertEquals(Color.RED, result.getPixel(198, 100));
    }

    @Test public void doubleTapKeepsTheTappedPointInPlace() {
        ZoomPhoto view = photo();
        Bitmap image = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.RED);
        for (int y = 0; y < 100; y++)
            for (int x = 100; x < 200; x++) image.setPixel(x, y, Color.BLUE);
        view.setImageBitmap(image);
        touch(view, 1000, MotionEvent.ACTION_DOWN, 150, 100);
        touch(view, 1040, MotionEvent.ACTION_UP, 150, 100);
        touch(view, 1150, MotionEvent.ACTION_DOWN, 150, 100);
        touch(view, 1190, MotionEvent.ACTION_UP, 150, 100);
        Bitmap result = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(result));
        assertEquals(Color.RED, result.getPixel(40, 100));
        assertEquals(Color.BLUE, result.getPixel(60, 100));
    }
}
