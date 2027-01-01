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
import java.util.function.Consumer;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.gl.VideoFinisher;
import id.ginkgo.cinezoom.media.VideoRecorder;
import id.ginkgo.cinezoom.media.watermark.VideoOverlay;
import id.ginkgo.cinezoom.media.watermark.WatermarkInfo;
import id.ginkgo.cinezoom.media.watermark.WatermarkRenderer;
import id.ginkgo.cinezoom.media.watermark.Watermarks;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.model.TapTrack;
import id.ginkgo.cinezoom.util.ProcessingNotifier;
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
    private Consumer<Uri> onSaved;
    private final FinishingController finishing;
    private int durationLimitSec = 0;
    /** Taps of the running recording when it will be finished afterwards, else null. */
    private TapTrack taps;
    private float finishingFStop;
    private int stampHint;
    private boolean finishingMirrored;
    private float finishingAspect;

    private long startUptimeMs = 0L;
    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (!state.isRecording()) return;
            long sec = (SystemClock.uptimeMillis() - startUptimeMs) / 1000L;
            String prefix = state.mode() == CaptureMode.TIMELAPSE ? "LAPSE "
                    : (state.mode() == CaptureMode.SLOMO ? "SLO-MO " : "REC  ");
            view.setRecordingTime(String.format(Locale.US, "%s%02d:%02d", prefix, sec / 60, sec % 60));
            if (durationLimitSec > 0 && sec >= durationLimitSec) {
                stop();
                return;
            }
            mainHandler.postDelayed(this, 250);
        }
    };

    public RecordingController(Activity activity, AppSettings settings, CameraState state,
                               CameraScreenView view, CameraSession session, LivePhotoController livePhoto,
                               FinishingController finishing) {
        this.finishing = finishing;
        this.activity = activity;
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
        this.livePhoto = livePhoto;
        this.recorder = new VideoRecorder(activity);
    }

    public void setOnSaved(Consumer<Uri> onSaved) {
        this.onSaved = onSaved;
    }

    public void setDurationLimitSec(int seconds) {
        this.durationLimitSec = Math.max(0, seconds);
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

            taps = null;
            if (state.mode() == CaptureMode.CINEMATIC && settings.isFinishingEnabled()) {
                taps = new TapTrack();
                taps.add(0L, state.subject());
                finishingFStop = settings.getCinematicFStop();
                finishingMirrored = state.isFront() && settings.isMirrorFrontPhotoEnabled();
                finishingAspect = session.viewAspect();
            }
            gl.setCleanRecording(taps != null);
            // Stamped live, unless the finishing pass will redo the frames and stamp them then
            stampHint = orientHint;
            if (taps == null) {
                VideoOverlay overlay = renderStamp(recorder.getActualWidth(), recorder.getActualHeight(), stampHint);
                if (overlay != null) gl.setEncoderOverlay(overlay.bitmap, overlay.content);
            }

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

    /**
     * The video watermark for a recording, turned for storage; null when it is off.
     *
     * @param hint player rotation from how the phone is held
     */
    private VideoOverlay renderStamp(int encodedW, int encodedH, int hint) {
        WatermarkRenderer renderer = Watermarks.video(settings.getVideoStamp());
        if (renderer == null) return null;
        int portraitW = Math.min(encodedW, encodedH);
        int portraitH = Math.max(encodedW, encodedH);
        boolean sideways = hint != 0;
        return VideoOverlay.create(renderer, WatermarkSource.now(settings, state, session),
                        sideways ? portraitH : portraitW, sideways ? portraitW : portraitH)
                .counterRotated(hint);
    }

    /** Call when the tapped subject changes, so the finishing pass can follow. */
    public void noteSubject() {
        if (taps != null && state.isRecording()) {
            taps.add((SystemClock.uptimeMillis() - startUptimeMs) * 1000L, state.subject());
        }
    }

    /** Hands the saved clip to the finishing pass if it was recorded for it. */
    private void finish(Uri saved, TapTrack track) {
        if (saved == null || track == null) return;
        // The finished file is turned by the player as a whole, stamp included
        WatermarkRenderer renderer = Watermarks.video(settings.getVideoStamp());
        WatermarkInfo caption = renderer != null ? WatermarkSource.now(settings, state, session) : null;
        VideoFinisher.Job job = new VideoFinisher.Job(saved, track, finishingAspect, finishingMirrored,
                finishingFStop, renderer, caption);
        mainHandler.post(() -> finishing.finishVideo(job));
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

        final TapTrack track = taps;
        taps = null;
        ProcessingNotifier.showVideoProcessing(activity, "Menyimpan video…", -1);
        GlVideoEngine gl = session.gl();
        if (gl == null) {
            Uri saved = recorder.stop();
            if (saved != null && track != null) {
                finish(saved, track);
            } else {
                ProcessingNotifier.clearVideoProcessing(activity);
            }
            if (onSaved != null) onSaved.accept(saved);
            return;
        }
        gl.detachEncoderSurface(() -> {
            Uri saved = recorder.stop();
            mainHandler.post(() -> {
                if (saved != null && track != null) {
                    finish(saved, track);
                } else {
                    ProcessingNotifier.clearVideoProcessing(activity);
                }
                if (onSaved != null) onSaved.accept(saved);
            });
        });
    }

    /** Used when the activity pauses: the file must be closed before the engines go away. */
    public void stopNow() {
        if (!state.isRecording()) return;
        leaveRecordingState();
        final TapTrack track = taps;
        taps = null;
        ProcessingNotifier.showVideoProcessing(activity, "Menyimpan video…", -1);
        GlVideoEngine gl = session.gl();
        if (gl != null) {
            gl.detachEncoderSurfaceSync(() -> {
                Uri saved = recorder.stop();
                if (saved != null && track != null) {
                    finish(saved, track);
                } else {
                    ProcessingNotifier.clearVideoProcessing(activity);
                }
            });
        } else {
            Uri saved = recorder.stop();
            if (saved != null && track != null) {
                finish(saved, track);
            } else {
                ProcessingNotifier.clearVideoProcessing(activity);
            }
        }
    }
}
