package id.ginkgo.cinezoom.view;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

/**
 * Smooth iOS-style Pinch-to-Zoom + Double-Tap Zoom + Pan + Swipe-to-Switch Photo Viewer:
 * - Pinch zoom 1.0x .. 5.0x anchored cleanly at the finger focal point
 * - Double-tap smoothly animates 1.0x <-> 2.6x centered on tap point
 * - Single-tap confirmed callback toggles immersive chrome visibility
 * - Horizontal fling callback switches prev/next media ONLY when at 1.0x fit scale
 */
public class ZoomableImageView extends ImageView {

    public interface InteractionListener {
        void onSingleTap();
        void onSwipeNext();
        void onSwipePrev();
        default void onLongPressStart() {}
        default void onLongPressEnd() {}
    }

    private static final float MIN_SCALE = 1.0f;
    private static final float MAX_SCALE = 5.0f;
    private static final float DOUBLE_TAP_SCALE = 2.6f;

    private final Matrix matrix = new Matrix();
    private final float[] mVals = new float[9];

    private float baseScale = 1.0f;
    private float currentZoom = 1.0f; // relative to fit-center baseScale (1.0 .. 5.0)
    private int bmpW = 0;
    private int bmpH = 0;

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;
    private final PointF lastTouch = new PointF();
    private boolean dragging = false;
    private boolean longPressActive = false;
    private ValueAnimator zoomAnimator;
    private InteractionListener listener;

    public ZoomableImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (longPressActive) {
                    longPressActive = false;
                    if (listener != null) listener.onLongPressEnd();
                }
                float factor = detector.getScaleFactor();
                float targetZoom = Math.max(MIN_SCALE, Math.min(MAX_SCALE, currentZoom * factor));
                float applied = targetZoom / Math.max(0.001f, currentZoom);
                currentZoom = targetZoom;
                matrix.postScale(applied, applied, detector.getFocusX(), detector.getFocusY());
                clampTranslation();
                setImageMatrix(matrix);
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) listener.onSingleTap();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                float target = (currentZoom > 1.15f) ? MIN_SCALE : DOUBLE_TAP_SCALE;
                animateZoomTo(target, e.getX(), e.getY());
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (!isZoomed() && !scaleDetector.isInProgress() && listener != null) {
                    longPressActive = true;
                    listener.onLongPressStart();
                }
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (currentZoom > 1.06f || longPressActive) return false;
                if (Math.abs(vx) > Math.abs(vy) * 1.2f && Math.abs(vx) > 260f) {
                    if (vx < 0) {
                        if (listener != null) listener.onSwipeNext();
                        return true;
                    } else if (vx > 0) {
                        if (listener != null) listener.onSwipePrev();
                        return true;
                    }
                }
                return false;
            }
        });
    }

    public void setInteractionListener(InteractionListener listener) {
        this.listener = listener;
    }

    public boolean isZoomed() {
        return currentZoom > 1.05f;
    }

    public void resetZoom() {
        if (zoomAnimator != null) zoomAnimator.cancel();
        currentZoom = 1.0f;
        fitBitmapToView();
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        if (bm != null) {
            bmpW = bm.getWidth();
            bmpH = bm.getHeight();
        } else {
            bmpW = 0;
            bmpH = 0;
        }
        resetZoom();
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        if (drawable != null && drawable.getIntrinsicWidth() > 0 && drawable.getIntrinsicHeight() > 0) {
            bmpW = drawable.getIntrinsicWidth();
            bmpH = drawable.getIntrinsicHeight();
        } else {
            bmpW = 0;
            bmpH = 0;
        }
        resetZoom();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fitBitmapToView();
    }

    private void fitBitmapToView() {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0 || bmpW <= 0 || bmpH <= 0) {
            matrix.reset();
            setImageMatrix(matrix);
            return;
        }
        baseScale = Math.min(vw / (float) bmpW, vh / (float) bmpH);
        currentZoom = 1.0f;
        float scaledW = bmpW * baseScale;
        float scaledH = bmpH * baseScale;
        float dx = (vw - scaledW) * 0.5f;
        float dy = (vh - scaledH) * 0.5f;

        matrix.reset();
        matrix.postScale(baseScale, baseScale);
        matrix.postTranslate(dx, dy);
        setImageMatrix(matrix);
    }

    private void animateZoomTo(float targetZoom, float focusX, float focusY) {
        if (zoomAnimator != null) zoomAnimator.cancel();
        final float startZoom = currentZoom;
        final float clampedTarget = Math.max(MIN_SCALE, Math.min(MAX_SCALE, targetZoom));
        zoomAnimator = ValueAnimator.ofFloat(startZoom, clampedTarget);
        zoomAnimator.setDuration(240);
        zoomAnimator.setInterpolator(new DecelerateInterpolator(2.2f));
        zoomAnimator.addUpdateListener(anim -> {
            float z = (float) anim.getAnimatedValue();
            float ratio = z / Math.max(0.001f, currentZoom);
            currentZoom = z;
            matrix.postScale(ratio, ratio, focusX, focusY);
            clampTranslation();
            setImageMatrix(matrix);
        });
        zoomAnimator.start();
    }

    private void clampTranslation() {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0 || bmpW <= 0 || bmpH <= 0) return;

        matrix.getValues(mVals);
        float scaleX = mVals[Matrix.MSCALE_X];
        float transX = mVals[Matrix.MTRANS_X];
        float transY = mVals[Matrix.MTRANS_Y];

        float contentW = bmpW * scaleX;
        float contentH = bmpH * scaleX;

        float targetX = transX;
        if (contentW <= vw) {
            targetX = (vw - contentW) * 0.5f;
        } else {
            targetX = Math.max(vw - contentW, Math.min(0f, transX));
        }

        float targetY = transY;
        if (contentH <= vh) {
            targetY = (vh - contentH) * 0.5f;
        } else {
            targetY = Math.max(vh - contentH, Math.min(0f, transY));
        }

        if (targetX != transX || targetY != transY) {
            matrix.postTranslate(targetX - transX, targetY - transY);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (bmpW <= 0 || bmpH <= 0) {
            gestureDetector.onTouchEvent(event);
            if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && longPressActive) {
                longPressActive = false;
                if (listener != null) listener.onLongPressEnd();
            }
            return true;
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);

        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && longPressActive) {
            longPressActive = false;
            if (listener != null) listener.onLongPressEnd();
        }

        if (!scaleDetector.isInProgress()) {
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    lastTouch.set(event.getX(), event.getY());
                    dragging = true;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (dragging && !longPressActive && event.getPointerCount() == 1 && currentZoom > 1.02f) {
                        float dx = event.getX() - lastTouch.x;
                        float dy = event.getY() - lastTouch.y;
                        matrix.postTranslate(dx, dy);
                        clampTranslation();
                        setImageMatrix(matrix);
                        lastTouch.set(event.getX(), event.getY());
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_UP:
                    dragging = false;
                    if (currentZoom < 1.02f) {
                        fitBitmapToView();
                    }
                    break;
            }
        } else {
            dragging = false;
        }
        return true;
    }
}
