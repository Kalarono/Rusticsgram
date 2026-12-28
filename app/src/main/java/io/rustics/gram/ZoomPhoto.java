package io.rustics.gram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;

/** Zooms the displayed drawable without decoding or copying the underlying image. */
@android.annotation.SuppressLint("AppCompatCustomView") // Platform Material theme, no AppCompat drawable tint.
final class ZoomPhoto extends ImageView {
    private static final float MIN_ZOOM = 1f;
    private static final float MAX_ZOOM = 4f;
    private static final float STEP = 1.5f;

    private float zoom = MIN_ZOOM;
    private float offsetX;
    private float offsetY;
    private float lastX;
    private float lastY;
    private int activePointer = -1;
    private boolean multiTouch;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector taps;

    ZoomPhoto(Context context) {
        super(context);
        setScaleType(ScaleType.FIT_CENTER);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoomAt(zoom * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }

            @Override public void onScaleEnd(ScaleGestureDetector detector) {
                announceChange();
            }
        });
        scaleDetector.setQuickScaleEnabled(false);
        taps = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }

            @Override public boolean onDoubleTap(MotionEvent event) {
                if (zoom > MIN_ZOOM) resetZoom();
                else {
                    zoomAt(2f, event.getX(), event.getY());
                    announceChange();
                }
                return true;
            }

            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                return performClick();
            }
        });
    }

    float zoomScale() { return zoom; }

    void zoomIn() {
        zoomAt(zoom * STEP, centerX(), centerY());
        announceChange();
    }

    void zoomOut() {
        zoomAt(zoom / STEP, centerX(), centerY());
        announceChange();
    }

    void resetZoom() {
        zoom = MIN_ZOOM;
        offsetX = offsetY = 0f;
        invalidate();
        announceChange();
    }

    private void clearZoom() {
        zoom = MIN_ZOOM;
        offsetX = offsetY = 0f;
        activePointer = -1;
        multiTouch = false;
        invalidate();
    }

    private float centerX() { return (getPaddingLeft() + getWidth() - getPaddingRight()) / 2f; }
    private float centerY() { return (getPaddingTop() + getHeight() - getPaddingBottom()) / 2f; }

    private void zoomAt(float requested, float focusX, float focusY) {
        if (getDrawable() == null || Float.isNaN(requested) || Float.isInfinite(requested) || requested <= 0f) return;
        float next = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, requested));
        float ratio = next / zoom;
        offsetX = focusX - centerX() - ratio * (focusX - centerX() - offsetX);
        offsetY = focusY - centerY() - ratio * (focusY - centerY() - offsetY);
        zoom = next;
        clampOffsets();
        invalidate();
    }

    private void clampOffsets() {
        Drawable drawable = getDrawable();
        float width = Math.max(0, getWidth() - getPaddingLeft() - getPaddingRight());
        float height = Math.max(0, getHeight() - getPaddingTop() - getPaddingBottom());
        float imageWidth = width;
        float imageHeight = height;
        if (drawable != null && drawable.getIntrinsicWidth() > 0 && drawable.getIntrinsicHeight() > 0) {
            float fit = Math.min(width / drawable.getIntrinsicWidth(), height / drawable.getIntrinsicHeight());
            imageWidth = drawable.getIntrinsicWidth() * fit;
            imageHeight = drawable.getIntrinsicHeight() * fit;
        }
        float maxX = Math.max(0f, (imageWidth * zoom - width) / 2f);
        float maxY = Math.max(0f, (imageHeight * zoom - height) / 2f);
        offsetX = Math.max(-maxX, Math.min(maxX, offsetX));
        offsetY = Math.max(-maxY, Math.min(maxY, offsetY));
    }

    @Override protected void onDraw(Canvas canvas) {
        if (zoom == MIN_ZOOM) {
            super.onDraw(canvas);
            return;
        }
        int save = canvas.save();
        canvas.clipRect(getPaddingLeft(), getPaddingTop(),
                getWidth() - getPaddingRight(), getHeight() - getPaddingBottom());
        canvas.translate(offsetX, offsetY);
        canvas.scale(zoom, zoom, centerX(), centerY());
        super.onDraw(canvas);
        canvas.restoreToCount(save);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) clearZoom();
    }

    @Override public void setImageDrawable(Drawable drawable) {
        if (drawable != getDrawable()) clearZoom();
        super.setImageDrawable(drawable);
    }

    @Override public void setImageBitmap(Bitmap bitmap) {
        clearZoom();
        super.setImageBitmap(bitmap);
    }

    @Override public void setImageResource(int resId) {
        clearZoom();
        super.setImageResource(resId);
    }

    @Override public void setImageURI(Uri uri) {
        clearZoom();
        super.setImageURI(uri);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            activePointer = event.getPointerId(0);
            lastX = event.getX();
            lastY = event.getY();
            multiTouch = false;
            if (zoom > MIN_ZOOM && getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            multiTouch = true;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        }
        scaleDetector.onTouchEvent(event);
        taps.onTouchEvent(event);
        if (action == MotionEvent.ACTION_MOVE && !scaleDetector.isInProgress()) {
            int index = event.findPointerIndex(activePointer);
            if (index >= 0) {
                float x = event.getX(index), y = event.getY(index);
                if (zoom > MIN_ZOOM && !multiTouch) {
                    offsetX += x - lastX;
                    offsetY += y - lastY;
                    clampOffsets();
                    invalidate();
                }
                lastX = x;
                lastY = y;
            }
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            int lifted = event.getActionIndex();
            int remaining = lifted == 0 ? 1 : 0;
            if (remaining < event.getPointerCount()) {
                activePointer = event.getPointerId(remaining);
                lastX = event.getX(remaining);
                lastY = event.getY(remaining);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            activePointer = -1;
            multiTouch = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_EQUALS:
            case KeyEvent.KEYCODE_NUMPAD_ADD:
                zoomIn();
                return true;
            case KeyEvent.KEYCODE_MINUS:
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                zoomOut();
                return true;
            case KeyEvent.KEYCODE_0:
            case KeyEvent.KEYCODE_NUMPAD_0:
                resetZoom();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    private void announceChange() {
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (getDrawable() == null) return;
        if (zoom < MAX_ZOOM) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                R.id.photo_zoom_in, getResources().getText(R.string.photo_zoom_in)));
        if (zoom > MIN_ZOOM) {
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                    R.id.photo_zoom_out, getResources().getText(R.string.photo_zoom_out)));
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                    R.id.photo_zoom_reset, getResources().getText(R.string.photo_zoom_reset)));
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (getDrawable() != null) {
            if (action == R.id.photo_zoom_in) { zoomIn(); return true; }
            if (action == R.id.photo_zoom_out) { zoomOut(); return true; }
            if (action == R.id.photo_zoom_reset) { resetZoom(); return true; }
        }
        return super.performAccessibilityAction(action, args);
    }
}
