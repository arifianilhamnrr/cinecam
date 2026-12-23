package id.ginkgo.cinezoom.controller;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.media.LivePhotoBuffer;
import id.ginkgo.cinezoom.media.watermark.VideoOverlay;
import id.ginkgo.cinezoom.media.watermark.Watermarks;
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
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String look = "";

    /** Keeps the exposure data on the clip's frame current. */
    private final Runnable refreshOverlay = new Runnable() {
        @Override
        public void run() {
            GlVideoEngine gl = session.gl();
            if (gl == null || !buffer.isRunning() || !settings.isLeicaWatermarkEnabled()) return;
            VideoOverlay overlay = renderOverlay(settings.getPhotoAspectRatio());
            gl.setEncoderOverlay(overlay.bitmap, overlay.content);
            mainHandler.postDelayed(this, 1000L);
        }
    };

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
        // The clip is framed like the still, which depends on style and on how the phone is held
        String wanted = aspect + (settings.isLeicaWatermarkEnabled()
                ? " " + settings.getWatermarkStyle() + " " + hint() : "");
        if (buffer.isRunning() && !wanted.equals(look)) stop();
        if (buffer.isRunning()) return;
        boolean wantAudio = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        try {
            VideoOverlay overlay = settings.isLeicaWatermarkEnabled() ? renderOverlay(aspect) : null;
            int[] size = overlay != null
                    ? new int[]{overlay.bitmap.getWidth(), overlay.bitmap.getHeight()}
                    : LivePhotoBuffer.sizeFor(aspect);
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
                if (overlay != null) {
                    gl.setEncoderOverlay(overlay.bitmap, overlay.content);
                    mainHandler.postDelayed(refreshOverlay, 1000L);
                }
            }
        } catch (Exception e) {
            buffer.stop();
        }
    }

    /** Player rotation the clip will get: landscape shots are stored portrait and turned. */
    private int hint() {
        int rotation = state.deviceRotation();
        return (rotation == 90 || rotation == 270) ? rotation : 0;
    }

    /** The photo watermark, laid out for how the clip will be seen, then turned for storage. */
    private VideoOverlay renderOverlay(int aspect) {
        int[] portrait = LivePhotoBuffer.sizeFor(aspect);
        int hint = hint();
        boolean sideways = hint != 0;
        return VideoOverlay.create(Watermarks.of(settings.getWatermarkStyle()),
                        WatermarkSource.now(settings, state, session),
                        sideways ? portrait[1] : portrait[0], sideways ? portrait[0] : portrait[1])
                .counterRotated(hint)
                .aligned();
    }

    public void stop() {
        mainHandler.removeCallbacks(refreshOverlay);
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
        LivePhotoBuffer.CaptureTicket ticket = buffer.triggerCapture(deviceRotation);
        view.showLiveCapturing(LivePhotoBuffer.POST_SHUTTER_MS + 160L);
        return ticket;
    }
}
