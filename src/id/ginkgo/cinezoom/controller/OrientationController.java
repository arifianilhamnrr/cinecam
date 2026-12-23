package id.ginkgo.cinezoom.controller;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.OrientationEventListener;

import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Follows how the phone is held: rotates the icons and drives the horizon leveler. */
public final class OrientationController {
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final ScreenController screen;
    private final OrientationEventListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Runnable levelerTick = new Runnable() {
        @Override
        public void run() {
            view.setHorizonDegrees(session.gyro().getHorizonDegrees());
            mainHandler.postDelayed(this, 40);
        }
    };

    public OrientationController(Context context, ScreenController screen) {
        this.screen = screen;
        this.state = screen.state();
        this.view = screen.view();
        this.session = screen.session();
        this.listener = new OrientationEventListener(context) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation != ORIENTATION_UNKNOWN) apply(orientation);
            }
        };
    }

    private void apply(int orientation) {
        // Wide hysteresis dead-zones prevent flat-table sideways jitter on zoom pills!
        int snapped = state.deviceRotation();
        if (orientation >= 335 || orientation < 25) snapped = 0;
        else if (orientation >= 65 && orientation < 115) snapped = 90;
        else if (orientation >= 155 && orientation < 205) snapped = 180;
        else if (orientation >= 245 && orientation < 295) snapped = 270;

        if (snapped != state.deviceRotation()) {
            state.setDeviceRotation(snapped);
            float uiRotation = (360 - snapped) % 360;
            if (uiRotation > 180) uiRotation -= 360;
            view.setUiRotation(uiRotation);
            screen.onOrientationChanged();
        }
    }

    public void resume() {
        if (listener.canDetectOrientation()) listener.enable();
        mainHandler.post(levelerTick);
    }

    public void pause() {
        mainHandler.removeCallbacks(levelerTick);
        listener.disable();
    }
}
