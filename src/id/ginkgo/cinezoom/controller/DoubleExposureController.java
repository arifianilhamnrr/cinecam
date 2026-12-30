package id.ginkgo.cinezoom.controller;

import android.os.SystemClock;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.media.DoubleExposure;
import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.view.CameraScreenView;

/**
 * Two shots in one picture: after the first, its ghost stays in the viewfinder, blended the
 * way the saved photo will be, to line up the second.
 */
public final class DoubleExposureController {
    /** A shot that never came back stops blocking the shutter after this long. */
    private static final long GIVE_UP_MS = 10_000L;

    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private DoubleExposure exposure = new DoubleExposure();
    private long pendingSince = 0L;

    public DoubleExposureController(AppSettings settings, CameraState state, CameraScreenView view,
                                    CameraSession session) {
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
    }

    private boolean active() {
        return state.mode() == CaptureMode.DOUBLE_EXPOSURE;
    }

    /** True while a shot is still being processed; its order relative to the next matters. */
    public boolean isBusy() {
        return active() && pendingSince != 0L && SystemClock.uptimeMillis() - pendingSince < GIVE_UP_MS;
    }

    /** Marks a photo as part of the double exposure. */
    public void prepare(PhotoPostProcessor.PhotoMeta meta) {
        if (!active()) return;
        pendingSince = SystemClock.uptimeMillis();
        meta.doubleExposure = exposure;
        meta.exposureBlend = settings.getExposureBlend();
        // An unmirrored selfie turns the other way than what the viewfinder shows
        boolean opposite = state.isFront() && !settings.isMirrorFrontPhotoEnabled();
        meta.exposureTurn = opposite ? -state.deviceRotation() : state.deviceRotation();
    }

    /** The sensor started exposing: keep what the viewfinder shows as the ghost. */
    public void onShutterFired() {
        GlVideoEngine gl = session.gl();
        if (active() && pendingSince != 0L && !exposure.hasFirst() && gl != null) {
            gl.captureGhost(settings.getExposureBlend());
        }
    }

    public void onPhotoSaved() {
        if (!active()) return;
        pendingSince = 0L;
        if (!exposure.hasFirst()) clearGhost();
        render();
    }

    public void onFailure() {
        onPhotoSaved();
    }

    public void selectBlend(int index) {
        settings.setExposureBlend(index);
        GlVideoEngine gl = session.gl();
        if (gl != null) gl.setGhostBlend(settings.getExposureBlend());
    }

    /** @return true when there was a first picture to throw away. */
    public boolean reset() {
        boolean had = exposure.hasFirst();
        exposure.clear();
        // A shot still being processed must not turn up in the next attempt
        exposure = new DoubleExposure();
        pendingSince = 0L;
        clearGhost();
        render();
        return had;
    }

    private void clearGhost() {
        GlVideoEngine gl = session.gl();
        if (gl != null) gl.clearGhost();
    }

    public void render() {
        view.renderDoubleExposure(active(), exposure.hasFirst());
    }
}
