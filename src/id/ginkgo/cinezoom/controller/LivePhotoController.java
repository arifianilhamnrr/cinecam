package id.ginkgo.cinezoom.controller;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.view.Surface;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.media.LivePhotoBuffer;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Runs the rolling Live Photo buffer while it is wanted. */
public final class LivePhotoController {
    private final Context context;
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final LivePhotoBuffer buffer;
    private String look = "";

    public LivePhotoController(Context context, AppSettings settings, CameraState state,
                               CameraScreenView view, CameraSession session) {
        this.context = context;
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
        this.buffer = new LivePhotoBuffer(context);
    }

    /** Starts or stops the buffer so that it matches the current screen. */
    public void sync() {
        GlVideoEngine gl = session.gl();
        boolean shouldRun = state.mode().allowsLivePhoto()
                && !state.isRecording()
                && settings.isLivePhotoEnabled()
                && gl != null
                && session.isSurfaceReady()
                && !view.isSettingsOpen();
        if (!shouldRun) {
            stop();
            return;
        }
        int aspect = settings.getPhotoAspectRatio();
        String wanted = String.valueOf(aspect);
        if (buffer.isRunning() && !wanted.equals(look)) stop();
        if (buffer.isRunning()) return;
        boolean wantAudio = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        try {
            int[] size = LivePhotoBuffer.sizeFor(aspect);
            Surface surface = buffer.start(wantAudio, aspect, size[0], size[1]);
            if (surface != null) {
                gl.attachEncoderSurface(
                        surface,
                        buffer.getActualWidth(),
                        buffer.getActualHeight(),
                        30,
                        buffer.getStartEpochNs(),
                        1,
                        1.0f,
                        buffer.isLandscapeRotated(),
                        false,
                        1,
                        1.0f,
                        buffer::drainVideo);
                look = wanted;
            }
        } catch (Exception e) {
            buffer.stop();
        }
    }

    public void stop() {
        if (!buffer.isRunning()) return;
        GlVideoEngine gl = session.gl();
        if (gl != null) {
            gl.detachEncoderSurfaceSync(buffer::stop);
        } else {
            buffer.stop();
        }
    }

    /** A ticket for the clip around this shutter press, or null when Live Photo is off. */
    public LivePhotoBuffer.CaptureTicket trigger(int deviceRotation) {
        if (!state.mode().allowsLivePhoto() || !settings.isLivePhotoEnabled() || !buffer.isRunning()) return null;
        LivePhotoBuffer.CaptureTicket ticket = buffer.triggerCapture(deviceRotation,
                session.gl() != null ? session.gl().frameDelayNs() : 0L);
        view.showLiveCapturing(LivePhotoBuffer.POST_SHUTTER_MS + 160L);
        return ticket;
    }
}
