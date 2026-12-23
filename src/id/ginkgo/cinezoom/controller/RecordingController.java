package id.ginkgo.cinezoom.controller;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import android.widget.Toast;

import java.util.Locale;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.media.VideoRecorder;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Video, slo-mo and time-lapse recording. */
public final class RecordingController {
    private final Activity activity;
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final LivePhotoController livePhoto;
    private final VideoRecorder recorder;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable onSaved;

    private long startUptimeMs = 0L;
    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (!state.isRecording()) return;
            long sec = (SystemClock.uptimeMillis() - startUptimeMs) / 1000L;
            String prefix = state.mode() == CaptureMode.TIMELAPSE ? "LAPSE "
                    : (state.mode() == CaptureMode.SLOMO ? "SLO-MO " : "REC  ");
            view.setRecordingTime(String.format(Locale.US, "%s%02d:%02d", prefix, sec / 60, sec % 60));
            mainHandler.postDelayed(this, 250);
        }
    };

    public RecordingController(Activity activity, AppSettings settings, CameraState state,
                               CameraScreenView view, CameraSession session, LivePhotoController livePhoto) {
        this.activity = activity;
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
        this.livePhoto = livePhoto;
        this.recorder = new VideoRecorder(activity);
    }

    public void setOnSaved(Runnable onSaved) {
        this.onSaved = onSaved;
    }

    public void toggle() {
        if (state.isRecording()) {
            stop();
        } else {
            start();
        }
    }

    public void start() {
        GlVideoEngine gl = session.gl();
        if (state.isRecording() || gl == null || state.cameras() == null) return;
        livePhoto.stop();
        CameraProfile p = state.selectedProfile();
        if (p == null) return;

        boolean slowMo = state.mode() == CaptureMode.SLOMO;
        boolean timeLapse = state.mode() == CaptureMode.TIMELAPSE;
        int captureFps = session.camera() != null ? session.camera().getActiveCaptureFps() : 30;
        boolean realHighSpeed = slowMo && captureFps >= 60;

        // Per-camera 4K: front camera stays 1080p if unsupported; rear keeps a 4K container on every lens
        boolean use4K = state.isEffective4K();

        int recW, recH;
        if (realHighSpeed && p.bestSlowMoSize != null && p.bestSlowMoSize.getWidth() <= 1300) {
            recW = 720;
            recH = 1280;
        } else if (use4K) {
            recW = 2160;
            recH = 3840;
        } else {
            recW = 1080;
            recH = 1920;
        }

        int playbackFps = state.effectiveVideoFps();
        int rotation = state.deviceRotation();
        int orientHint = (rotation == 90 || rotation == 270) ? rotation : 0;
        boolean wantAudio = !slowMo && !timeLapse
                && activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

        int tlStride = timeLapse ? settings.getTimeLapseSpeed() : 1;
        int slowFactor = settings.getSlowMoFactor();
        float sloScale = (slowMo && !realHighSpeed) ? (float) slowFactor : 1.0f;

        int hsFrameSkip = 1;
        float hsPtsMul = 1.0f;
        if (realHighSpeed) {
            hsFrameSkip = Math.max(1, Math.round(captureFps / (30.0f * slowFactor)));
            hsPtsMul = Math.max(1.0f, (30.0f * slowFactor * hsFrameSkip) / (float) captureFps);
        }

        try {
            Surface surface = recorder.start(recW, recH, playbackFps, settings.getVideoCodec(), orientHint, wantAudio);
            gl.attachEncoderSurface(surface, recorder.getActualWidth(), recorder.getActualHeight(), playbackFps,
                    recorder.getRecordStartNs(), tlStride, sloScale,
                    recorder.isLandscapeRotated(), realHighSpeed, hsFrameSkip, hsPtsMul,
                    () -> recorder.drainVideo(false));

            state.setRecording(true);
            startUptimeMs = SystemClock.uptimeMillis();

            if (!settings.isAutoSwitchLensWhileRecording() && !state.isFront()) {
                session.zoom().setSingleLensLock(true, state.lens());
            }

            // Clean recording chrome: only shutter, zoom and the timer remain
            view.closePanels();
            if (view.isProOpen()) {
                view.closeProDrawer();
                gl.setFocusPeakingActive(false);
            }
            view.setRecordingChrome(true, state);
            mainHandler.post(timerTick);
            view.renderShutter(state);
            view.scheduleGlassSync();
        } catch (Exception e) {
            Toast.makeText(activity, "Gagal mulai rekam: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void leaveRecordingState() {
        state.setRecording(false);
        mainHandler.removeCallbacks(timerTick);
        view.setRecordingChrome(false, state);
        session.zoom().setSingleLensLock(false, state.lens());
        view.renderShutter(state);
    }

    public void stop() {
        if (!state.isRecording()) return;
        leaveRecordingState();
        view.scheduleGlassSync();

        GlVideoEngine gl = session.gl();
        if (gl == null) {
            recorder.stop();
            return;
        }
        gl.detachEncoderSurface(() -> {
            Uri saved = recorder.stop();
            mainHandler.post(() -> {
                if (onSaved != null) onSaved.run();
                if (saved == null) return;
                String kind = state.mode() == CaptureMode.TIMELAPSE ? "Time-Lapse"
                        : (state.mode() == CaptureMode.SLOMO ? "Slo-Mo" : "Video");
                Toast.makeText(activity, kind + " tersimpan di DCIM/CineZoom", Toast.LENGTH_SHORT).show();
            });
        });
    }

    /** Used when the activity pauses: the file must be closed before the engines go away. */
    public void stopNow() {
        if (!state.isRecording()) return;
        leaveRecordingState();
        GlVideoEngine gl = session.gl();
        if (gl != null) {
            gl.detachEncoderSurfaceSync(() -> recorder.stop());
        } else {
            recorder.stop();
        }
    }
}
