package io.rustics.gram;

import android.view.MotionEvent;
import android.view.ViewConfiguration;

/** Classifies completed single-finger touches independently of ListView's delayed clicks. */
final class QuickTap {
    private final int timeout, longPress;
    private final float doubleSlopSquared, touchSlopSquared;
    private boolean tracking, pending, first;
    private long downAt, upAt, firstUp, firstMessage, firstGeneration;
    private float downX, downY, firstX, firstY;

    QuickTap(ViewConfiguration config) {
        this(ViewConfiguration.getDoubleTapTimeout(), config.getScaledDoubleTapSlop(),
                config.getScaledTouchSlop(), ViewConfiguration.getLongPressTimeout());
    }

    QuickTap(int timeout, int doubleSlop, int touchSlop, int longPress) {
        this.timeout = timeout;
        this.longPress = longPress;
        doubleSlopSquared = (float) doubleSlop * doubleSlop;
        touchSlopSquared = (float) touchSlop * touchSlop;
    }

    void reset() {
        tracking = pending = first = false;
    }

    long rebind() {
        // A refresh may replace the view under the finger. Only a fully
        // completed first touch can carry over to an unchanged message.
        if (tracking || pending) reset();
        return first ? firstMessage : 0;
    }

    void observe(MotionEvent e) {
        int action = e.getActionMasked();
        if (e.getPointerCount() != 1) {
            reset();
            return;
        }
        float x = e.getRawX(), y = e.getRawY();
        long time = e.getEventTime();
        if (action == MotionEvent.ACTION_DOWN) {
            // An unclaimed UP means the previous gesture never became a click.
            if (pending || tracking) reset();
            tracking = true;
            downAt = time;
            downX = x;
            downY = y;
            return;
        }
        if (!tracking || (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP)
                || time < downAt || time - downAt >= longPress
                || distanceSquared(x, y, downX, downY) > touchSlopSquared) {
            reset();
            return;
        }
        if (action == MotionEvent.ACTION_UP) {
            tracking = false;
            pending = true;
            upAt = time;
        }
    }

    /** Called once on UP after excluding interactive elements. */
    boolean click(long messageId, long generation) {
        if (!pending) {
            reset();
            return false;
        }
        pending = false;
        long gap = downAt - firstUp;
        if (first && firstMessage == messageId && firstGeneration == generation
                && gap >= 0 && gap <= timeout
                && distanceSquared(downX, downY, firstX, firstY) <= doubleSlopSquared) {
            first = false;
            return true;
        }
        first = true;
        firstMessage = messageId;
        firstGeneration = generation;
        firstUp = upAt;
        firstX = downX;
        firstY = downY;
        return false;
    }

    private static float distanceSquared(float x, float y, float otherX, float otherY) {
        float dx = x - otherX, dy = y - otherY;
        return dx * dx + dy * dy;
    }
}
