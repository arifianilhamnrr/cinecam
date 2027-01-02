package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;

import id.ginkgo.cinezoom.camera.Camera2Engine;
import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.model.LensRole;
import id.ginkgo.cinezoom.model.OrientationMath;
import id.ginkgo.cinezoom.model.SubjectState;
import id.ginkgo.cinezoom.util.ProcessingNotifier;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Still photos: self timer, selfie screen flash, and the options for post-processing. */
public final class PhotoController {
    private static final long PAUSE_NOTIF_SAFETY_MS = 15_000L;

    private final Activity activity;
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final LivePhotoController livePhoto;
    private final LutController luts;
    private final DoubleExposureController doubleExposure;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int timerRemainingSec = 0;
    private final Runnable countdownTick = new Runnable() {
        @Override
        public void run() {
            if (timerRemainingSec <= 0) {
                view.hideCountdown();
                capture();
                return;
            }
            view.showCountdown(timerRemainingSec);
            timerRemainingSec--;
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private int pendingFinishing = 0;
    /** Photos of a series that are taken but not finished. */
    private int pendingSeries = 0;
    private boolean seriesRunning = false;
    private boolean screenFlashActive = false;
    private float previousBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    private final Runnable endFlashRunnable = this::endScreenFlash;
    private final Runnable clearStaleNotification = this::clearStalePhotoNotification;

    private void clearStalePhotoNotification() {
        pendingFinishing = 0;
        pendingSeries = 0;
        seriesRunning = false;
        ProcessingNotifier.clearPhotoProcessing(activity);
    }

    public PhotoController(Activity activity, AppSettings settings, CameraState state, CameraScreenView view,
                           CameraSession session, LivePhotoController livePhoto, LutController luts,
                           DoubleExposureController doubleExposure) {
        this.doubleExposure = doubleExposure;
        this.activity = activity;
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
        this.livePhoto = livePhoto;
        this.luts = luts;
    }

    public boolean isCountingDown() {
        return timerRemainingSec > 0;
    }

    public void onShutter() {
        if (timerRemainingSec > 0 || view.isCountdownVisible()) {
            cancelTimer();
            return;
        }
        int timerSec = settings.getPhotoTimerSeconds();
        if (timerSec > 0) {
            timerRemainingSec = timerSec;
            mainHandler.post(countdownTick);
        } else {
            capture();
        }
    }

    public void cancelTimer() {
        mainHandler.removeCallbacks(countdownTick);
        timerRemainingSec = 0;
        view.hideCountdown();
    }

    public void onShutterFired() {
        if (screenFlashActive) {
            mainHandler.removeCallbacks(endFlashRunnable);
            mainHandler.postDelayed(endFlashRunnable, 180L);
        } else {
            view.blinkShutter();
        }
    }

    /** A processed photo reached the gallery. */
    public void onPhotoSaved() {
        if (pendingFinishing > 0) pendingFinishing--;
        if (pendingFinishing == 0 && pendingSeries == 0) {
            mainHandler.removeCallbacks(clearStaleNotification);
            ProcessingNotifier.clearPhotoProcessing(activity);
        }
    }

    /** Capture or processing failed: nothing more will arrive. */
    public void onCameraError() {
        mainHandler.removeCallbacks(clearStaleNotification);
        pendingFinishing = 0;
        pendingSeries = 0;
        seriesRunning = false;
        ProcessingNotifier.clearPhotoProcessing(activity);
    }

    /**
     * Called when leaving the camera screen. Background photo development keeps running and its
     * status bar notification stays up like GCam until saved, guarded by a safety timeout in case
     * an unstarted capture was aborted when the camera closed.
     */
    public void stopWaiting() {
        seriesRunning = false;
        if (pendingFinishing > 0 || pendingSeries > 0) {
            mainHandler.removeCallbacks(clearStaleNotification);
            mainHandler.postDelayed(clearStaleNotification, PAUSE_NOTIF_SAFETY_MS);
        }
    }

    /** @return true when photos are now taken until {@link #stopSeries} */
    public boolean startSeries() {
        Camera2Engine camera = session.camera();
        boolean possible = state.mode() == CaptureMode.PHOTO || state.mode() == CaptureMode.MACRO;
        if (!possible || camera == null || view.isCountdownVisible()) return false;
        PhotoPostProcessor.PhotoMeta meta = buildMeta();
        meta.multiFrame = false; // speed is what counts here
        seriesRunning = true;
        camera.startSeries(state.deviceRotation(), meta);
        return true;
    }

    public void stopSeries() {
        if (session.camera() != null) session.camera().stopSeries();
    }

    public void onSeriesShot(int count) {
        mainHandler.removeCallbacks(clearStaleNotification);
        pendingSeries++;
        view.tickShutter();
        ProcessingNotifier.showPhotoProcessing(activity, "Foto beruntun · " + count);
    }

    public void onSeriesEnded() {
        seriesRunning = false;
        showSeriesProgress();
    }

    public void onSeriesPhotoDone() {
        if (pendingSeries > 0) {
            pendingSeries--;
            if (!seriesRunning) showSeriesProgress();
        }
    }

    private void showSeriesProgress() {
        if (pendingSeries > 0) {
            ProcessingNotifier.showPhotoProcessing(activity, "Menyimpan " + pendingSeries + " foto…");
        } else if (pendingFinishing == 0) {
            mainHandler.removeCallbacks(clearStaleNotification);
            ProcessingNotifier.clearPhotoProcessing(activity);
        }
    }

    private void startScreenFlash() {
        screenFlashActive = true;
        WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
        previousBrightness = lp.screenBrightness;
        lp.screenBrightness = 1.0f;
        activity.getWindow().setAttributes(lp);
        view.showScreenFlash();
        mainHandler.removeCallbacks(endFlashRunnable);
        mainHandler.postDelayed(endFlashRunnable, 1200L);
    }

    public void endScreenFlash() {
        mainHandler.removeCallbacks(endFlashRunnable);
        if (!screenFlashActive) return;
        screenFlashActive = false;
        WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
        lp.screenBrightness = previousBrightness;
        activity.getWindow().setAttributes(lp);
        view.hideScreenFlash();
    }

    private PhotoPostProcessor.PhotoMeta buildMeta() {
        PhotoPostProcessor.PhotoMeta meta = new PhotoPostProcessor.PhotoMeta();
        LensRole lens = state.lens();
        CameraProfile profile = state.selectedProfile();
        if (profile != null) meta.equivalentFocalMm = profile.equivalentFocalMm;
        if (!state.isFront() && !state.usesMacroLens() && lens != LensRole.MAIN) {
            float base = state.zoomPlan().baseZoom(lens);
            float zoom = session.zoom().getCurrentGlobalZoom();
            meta.digitalCropZoom = Math.max(1.0f, zoom / Math.max(0.4f, base));
            if (lens == LensRole.ULTRAWIDE) {
                meta.isUltrawide = true;
                meta.auxColorGain = session.gl() != null
                        ? session.gl().getAuxColorGain()
                        : new float[]{
                                id.ginkgo.cinezoom.model.HdrBalanceMath.DEFAULT_UW_R,
                                id.ginkgo.cinezoom.model.HdrBalanceMath.DEFAULT_UW_G,
                                id.ginkgo.cinezoom.model.HdrBalanceMath.DEFAULT_UW_B
                        };
            }
        }
        meta.portraitBokeh = state.mode() == id.ginkgo.cinezoom.model.CaptureMode.PORTRAIT;
        meta.portraitFStop = settings.getCinematicFStop();
        SubjectState subject = state.subject();
        meta.subjectNormX = subject.x();
        meta.subjectNormY = subject.y();
        meta.subjectNormW = subject.width();
        meta.subjectNormH = subject.height();
        meta.isFaceTracked = subject.isFace();
        meta.manualSubjectTapped = subject.isManual();
        meta.leicaFilter = settings.getLeicaFilter();
        meta.composedLutRgba = luts.composed();
        meta.leicaWatermark = settings.isLeicaWatermarkEnabled();
        meta.watermarkStyle = settings.getWatermarkStyle();
        meta.finishing = settings.isFinishingEnabled() && meta.portraitBokeh;
        // The light of a flash, or of the bright screen, does not last for a whole burst
        meta.multiFrame = settings.isMultiFrameEnabled()
                && state.mode() != id.ginkgo.cinezoom.model.CaptureMode.DOUBLE_EXPOSURE
                && settings.getFlashMode() != AppSettings.FLASH_ON;
        meta.flipFront = OrientationMath.needsMirrorFlip(settings.isMirrorFrontPhotoEnabled(), session.quirks());
        meta.mirrorClip = state.isFront() && settings.isMirrorFrontPhotoEnabled();
        meta.photoAspectRatio = settings.getPhotoAspectRatio();
        return meta;
    }

    private void capture() {
        Camera2Engine camera = session.camera();
        if (camera == null || doubleExposure.isBusy()) return;
        final PhotoPostProcessor.PhotoMeta meta = buildMeta();
        doubleExposure.prepare(meta);
        final int rotation = state.deviceRotation();
        meta.livePhotoTicket = livePhoto.trigger(rotation);
        mainHandler.removeCallbacks(clearStaleNotification);
        pendingFinishing++;
        String detail;
        if (meta.multiFrame) {
            detail = "Menggabungkan Detail+…";
        } else if (meta.finishing || meta.portraitBokeh) {
            detail = "Memproses efek potret…";
        } else if (meta.doubleExposure != null) {
            detail = "Memproses double exposure…";
        } else {
            detail = "Menyimpan foto…";
        }
        ProcessingNotifier.showPhotoProcessing(activity, detail);

        if (state.isFront() && settings.getFlashMode() == AppSettings.FLASH_ON) {
            startScreenFlash();
            mainHandler.postDelayed(() -> {
                Camera2Engine current = session.camera();
                if (current != null) {
                    current.capturePhoto(rotation, meta);
                } else {
                    endScreenFlash();
                    onPhotoSaved();
                }
            }, 260L);
        } else {
            camera.capturePhoto(rotation, meta);
        }
    }
}
