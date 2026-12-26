package id.ginkgo.cinezoom.controller;

import android.content.Context;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Viewfinder touches: tap to focus, long press to lock, swipe modes, pinch zoom, EV drag. */
public final class GestureController {
    private final ScreenController screen;
    private final CameraScreenView view;
    private final float density;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private boolean draggingEv = false;
    private float evDragStartY = 0f;
    private float evDragStartX = 0f;
    private int evDragStartIndex = 0;

    public GestureController(Context context, ScreenController screen) {
        this.screen = screen;
        this.view = screen.view();
        this.density = context.getResources().getDisplayMetrics().density;
        attach(context, view.viewfinder());
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private void attach(Context context, View surfaceView) {
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (!screen.state().isFront() && !screen.state().isPanorama()) {
                    screen.session().zoom().scaleByFactor(detector.getScaleFactor());
                }
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (view.hasOpenPanel()) {
                    view.closePanels();
                    return true;
                }
                screen.focusAt(e.getX(), e.getY(), false);
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                view.closePanels();
                surfaceView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                screen.focusAt(e.getX(), e.getY(), true);
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (screen.state().isRecording() || e1 == null || e2 == null || draggingEv) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > Math.abs(dy) * 1.4f && Math.abs(dx) > dp(52) && Math.abs(velocityX) > 220f
                        && screen.stepMode(dx < 0 ? 1 : -1)) {
                    surfaceView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    return true;
                }
                return false;
            }
        });

        surfaceView.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            if (!scaleDetector.isInProgress()) gestureDetector.onTouchEvent(event);
            if (event.getPointerCount() == 1 && view.focus().isReticleVisible() && !scaleDetector.isInProgress()) {
                dragExposure(event);
            }
            return true;
        });
    }

    private void dragExposure(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                draggingEv = false;
                evDragStartY = event.getY();
                evDragStartX = event.getX();
                evDragStartIndex = screen.session().camera() != null ? screen.session().camera().getEvIndex() : 0;
                break;
            case MotionEvent.ACTION_MOVE:
                // Project the drag onto the user's "up" axis (follows landscape rotation)
                double theta = Math.toRadians(view.uiRotation());
                float dy = (float) ((event.getX() - evDragStartX) * Math.sin(theta)
                        + (evDragStartY - event.getY()) * Math.cos(theta));
                if (Math.abs(dy) > dp(14)) draggingEv = true;
                if (draggingEv && screen.session().camera() != null) {
                    CameraProfile p = screen.state().selectedProfile();
                    if (p != null) {
                        int span = Math.max(1, p.evRange.getUpper() - p.evRange.getLower());
                        int delta = Math.round((dy / dp(140)) * (span * 0.5f));
                        int target = Math.max(p.evRange.getLower(),
                                Math.min(p.evRange.getUpper(), evDragStartIndex + delta));
                        screen.session().camera().setEvIndex(target);
                        view.focus().updateEvNormalized(target / (float) Math.max(1, Math.abs(p.evRange.getUpper())));
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                draggingEv = false;
                break;
        }
    }
}
