package io.rustics.gram;

import android.view.MotionEvent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 23)
public class QuickTapTest {
    private final QuickTap taps = new QuickTap(300, 100, 8, 500);

    private void event(long down, long time, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(down, time, action, x, y, 0);
        try {
            taps.observe(e);
        } finally {
            e.recycle();
        }
    }

    private void touch(long time, float x, float y) {
        event(time, time, MotionEvent.ACTION_DOWN, x, y);
        event(time, time + 30, MotionEvent.ACTION_UP, x, y);
    }

    @Test public void pairsOnceAndConsumesEachUp() {
        touch(100, 10, 10);
        assertFalse(taps.click(1, 2));
        touch(200, 15, 10);
        assertTrue(taps.click(1, 2));
        touch(260, 15, 10);
        assertFalse(taps.click(1, 2));
        assertFalse(taps.click(1, 2));
    }

    @Test public void requiresSameMessageGenerationTimeAndDistance() {
        touch(100, 0, 0);
        assertFalse(taps.click(1, 2));
        touch(200, 0, 0);
        assertFalse(taps.click(3, 2));
        touch(300, 0, 0);
        assertFalse(taps.click(3, 4));
        touch(700, 0, 0);
        assertFalse(taps.click(3, 4));
        touch(800, 101, 0);
        assertFalse(taps.click(3, 4));
        touch(900, 102, 0);
        assertTrue(taps.click(3, 4));
    }

    @Test public void missedClickCannotBridgeTwoTaps() {
        touch(100, 0, 0);
        assertFalse(taps.click(1, 2));
        touch(170, 0, 0);
        touch(240, 0, 0);
        assertFalse(taps.click(1, 2));
    }

    @Test public void invalidGesturesAndKeyboardBreakThePair() {
        int[] actions = {MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN};
        for (int action : actions) {
            taps.reset();
            touch(100, 0, 0);
            assertFalse(taps.click(1, 2));
            event(170, 170, MotionEvent.ACTION_DOWN, 0, 0);
            event(170, 180, action, 0, 0);
            event(170, 190, MotionEvent.ACTION_UP, 0, 0);
            touch(240, 0, 0);
            assertFalse(taps.click(1, 2));
        }
        taps.reset();
        touch(100, 0, 0);
        assertFalse(taps.click(1, 2));
        assertFalse(taps.click(1, 2));
        touch(200, 0, 0);
        assertFalse(taps.click(1, 2));
    }

    @Test public void movementLongPressAndResetBreakThePair() {
        touch(100, 0, 0);
        assertFalse(taps.click(1, 2));
        event(170, 170, MotionEvent.ACTION_DOWN, 0, 0);
        event(170, 180, MotionEvent.ACTION_MOVE, 9, 0);
        event(170, 190, MotionEvent.ACTION_UP, 0, 0);
        assertFalse(taps.click(1, 2));
        touch(240, 0, 0);
        assertFalse(taps.click(1, 2));
        event(300, 300, MotionEvent.ACTION_DOWN, 0, 0);
        event(300, 800, MotionEvent.ACTION_UP, 0, 0);
        assertFalse(taps.click(1, 2));
        touch(900, 0, 0);
        assertFalse(taps.click(1, 2));
        taps.reset();
        touch(1000, 0, 0);
        assertFalse(taps.click(1, 2));
    }
}
