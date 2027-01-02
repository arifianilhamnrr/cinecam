package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Size;
import android.view.View;
import android.widget.Toast;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import id.ginkgo.cinezoom.GalleryActivity;
import id.ginkgo.cinezoom.camera.Camera2Engine;
import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.model.DeviceCameras;
import id.ginkgo.cinezoom.model.MediaItem;
import id.ginkgo.cinezoom.view.CameraScreenView;
import id.ginkgo.cinezoom.view.CaptureConfirmView;
import id.ginkgo.cinezoom.view.GlassDialog;
import id.ginkgo.cinezoom.view.ScreenActions;

/**
 * Turns user actions into model changes, engine commands and redraws. This is the hub of
 * the camera screen; the specialised controllers do the work for their own feature.
 */
public final class ScreenController implements ScreenActions, CameraSession.Listener {
    private final Activity activity;
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private ScreenPresenter presenter;
    private BokehController bokeh;
    private LutController luts;
    private LivePhotoController livePhoto;
    private PhotoController photo;
    private RecordingController recording;
    private PanoramaController panorama;
    private DoubleExposureController doubleExposure;
    private ScanController scanner;
    private SettingsController settingsSheet;
    private boolean restoringMode = false;
    private CaptureIntent captureIntent = CaptureIntent.none();
    private Uri pendingConfirmUri = null;
    /** Fixed focus lenses the user has been told about. */
    private final Set<String> fixedFocusTold = new HashSet<>();

    public ScreenController(Activity activity, AppSettings settings) {
        this.activity = activity;
        this.settings = settings;
        this.state = new CameraState(settings);
        this.view = new CameraScreenView(activity, settings, this);
        this.session = new CameraSession(activity, settings, state, view);
        presenter = new ScreenPresenter(settings, state, view, session);
        bokeh = new BokehController(settings, state, view);
        luts = new LutController(activity, settings, view, session);
        livePhoto = new LivePhotoController(activity, settings, state, view, session);
        doubleExposure = new DoubleExposureController(settings, state, view, session);
        photo = new PhotoController(activity, settings, state, view, session, livePhoto, luts, doubleExposure);
        FinishingController finishing = new FinishingController(activity, view);
        finishing.setOnSaved(this::refreshThumbnail);
        recording = new RecordingController(activity, settings, state, view, session, livePhoto, finishing);
        panorama = new PanoramaController(activity, settings, state, view, session, luts);
        panorama.setOnSaved(this::refreshThumbnail);
        recording.setOnSaved(this::onVideoSaved);
        scanner = new ScanController(activity, settings, state, view, session);
        settingsSheet = new SettingsController(activity, state, view, session, livePhoto, presenter, scanner);
        session.connect(bokeh, livePhoto, luts, this);
        view.setCaptureConfirmListener(new CaptureConfirmView.Listener() {
            @Override
            public void onRetake() {
                discardPendingConfirm();
            }

            @Override
            public void onConfirm() {
                confirmPendingCapture();
            }
        });
    }

    public CameraScreenView view() { return view; }
    public CameraState state() { return state; }
    public CameraSession session() { return session; }

    /** First render, after the view was attached to the activity. */
    public void start() {
        view.renderGrid();
        view.renderShutter(state);
        presenter.topBarAndControls();
        luts.renderDrawer();
        luts.applyStack();
        if (!captureIntent.isExternalCapture() && !captureIntent.secure) {
            settingsSheet.checkUpdateQuietly();
        }
    }

    public void restoreLastMode() {
        if (!settings.isRememberLastModeEnabled()) return;
        int saved = settings.getLastCameraMode();
        if (!CaptureMode.isValidIndex(saved) || saved == state.mode().ordinal()) return;
        openInMode(CaptureMode.fromIndex(saved));
    }

    /** Applies system default-camera, lockscreen, or third-party IMAGE_CAPTURE/VIDEO_CAPTURE intents. */
    public boolean applyCaptureIntent(CaptureIntent intent, boolean fromNewIntent) {
        this.captureIntent = intent != null ? intent : CaptureIntent.none();
        recording.setDurationLimitSec(this.captureIntent.durationLimitSec);
        view.setExternalCaptureChrome(this.captureIntent.isExternalCapture());
        if (this.captureIntent.kind == CaptureIntent.Kind.NONE) return false;

        CaptureMode target = (this.captureIntent.kind == CaptureIntent.Kind.VIDEO_CAMERA
                || this.captureIntent.kind == CaptureIntent.Kind.VIDEO_CAPTURE)
                ? CaptureMode.VIDEO : CaptureMode.PHOTO;
        if (fromNewIntent) {
            view.selectMode(target, false);
            applyMode(target);
        } else {
            openInMode(target);
        }
        return true;
    }

    /** Switches mode directly on launch (e.g. from system camera intents). */
    public void openInMode(CaptureMode target) {
        if (target == null || target == state.mode()) return;
        restoringMode = true;
        try {
            view.selectMode(target, false);
            applyMode(target);
        } finally {
            restoringMode = false;
        }
    }

    // ==================== Lifecycle ====================

    public void onPause() {
        photo.cancelTimer();
        photo.stopWaiting();
        doubleExposure.reset(); // the ghost lives in the GL engine, which goes away
        photo.endScreenFlash();
        view.clearLiveCapturing();
        panorama.stop(); // first: a sweep also sets the recording state
        recording.stopNow();
        livePhoto.stop();
        scanner.stop();
        session.pause();
    }

    /** The phone was turned: a framed Live Photo clip has to be laid out again. */
    public void onOrientationChanged() {
        livePhoto.sync();
    }

    public void onDestroy() {
        luts.shutdown();
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        luts.onActivityResult(requestCode, resultCode, data);
    }

    /** @return true when the back press closed something on this screen. */
    public boolean onBack() {
        if (view.isCaptureConfirmShowing()) {
            discardPendingConfirm();
            return true;
        }
        if (view.dismissDialog()) return true;
        if (view.isSettingsOpen()) {
            view.dismissSettings();
            return true;
        }
        if (photo.isCountingDown()) {
            photo.cancelTimer();
            return true;
        }
        if (view.hasOpenPanel()) {
            view.closePanels();
            return true;
        }
        if (doubleExposure.reset()) return true;
        return false;
    }

    public void refreshThumbnail() {
        if (captureIntent.isExternalCapture()) return;
        new Thread(() -> {
            List<MediaItem> items = MediaStoreHelper.queryCineZoomMedia(activity);
            Bitmap thumbnail = null;
            if (!items.isEmpty()) {
                try {
                    thumbnail = activity.getContentResolver().loadThumbnail(items.get(0).uri, new Size(160, 160), null);
                } catch (Exception ignored) {
                }
            }
            final Bitmap result = thumbnail;
            activity.runOnUiThread(() -> view.setThumbnail(result));
        }).start();
    }

    private void showExternalConfirm(Uri uri, boolean isVideo) {
        if (uri == null || activity.isFinishing()) return;
        pendingConfirmUri = uri;
        new Thread(() -> {
            Bitmap preview = null;
            try {
                preview = activity.getContentResolver().loadThumbnail(uri, new Size(1080, 1920), null);
            } catch (Exception ignored) {
            }
            final Bitmap bmp = preview;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || pendingConfirmUri != uri) return;
                view.showCaptureConfirm(bmp, isVideo ? "Video siap dikirim" : "Foto siap dikirim");
            });
        }, "CineZoomConfirmPreview").start();
    }

    private void discardPendingConfirm() {
        Uri toDelete = pendingConfirmUri;
        pendingConfirmUri = null;
        view.hideCaptureConfirm();
        if (toDelete != null) {
            new Thread(() -> {
                try {
                    activity.getContentResolver().delete(toDelete, null, null);
                } catch (Exception ignored) {
                }
            }).start();
        }
    }

    private void confirmPendingCapture() {
        Uri uri = pendingConfirmUri;
        if (uri == null) return;
        view.setCaptureConfirmSending();
        captureIntent.deliverResult(activity, uri, err -> {
            view.hideCaptureConfirm();
            pendingConfirmUri = null;
            toast(err);
        });
    }

    private void onVideoSaved(Uri uri) {
        presenter.topBar();
        refreshThumbnail();
        if (uri != null && captureIntent.isVideoCapture()) {
            showExternalConfirm(uri, true);
        }
    }

    // ==================== CameraSession.Listener ====================

    @Override
    public void onPipelineOpened() {
        presenter.topBar();
    }

    @Override
    public void onCameraReconfigured() {
        presenter.all();
        scanner.sync();
    }

    @Override
    public void onFailure(String message) {
        photo.onCameraError();
        doubleExposure.onFailure();
        toast(message);
    }

    @Override
    public void onShutterFired() {
        doubleExposure.onShutterFired();
        photo.onShutterFired();
    }

    @Override
    public void onPhotoSaved(Uri uri, boolean isRaw) {
        refreshThumbnail();
        if (!isRaw) {
            photo.onPhotoSaved();
            doubleExposure.onPhotoSaved();
            if (uri != null && captureIntent.isPhotoCapture()) {
                showExternalConfirm(uri, false);
            }
        }
    }

    @Override
    public boolean onShutterHeld() {
        if (captureIntent.isExternalCapture() || view.isCaptureConfirmShowing()
                || view.isDialogOpen() || view.isSettingsOpen() || state.isRecording()) {
            return false;
        }
        view.closePanels();
        return photo.startSeries();
    }

    @Override
    public void onShutterReleased() {
        photo.stopSeries();
    }

    @Override
    public void onSeriesShot(int count) {
        photo.onSeriesShot(count);
    }

    @Override
    public void onSeriesEnded() {
        photo.onSeriesEnded();
    }

    @Override
    public void onSeriesPhotoDone() {
        photo.onSeriesPhotoDone();
        refreshThumbnail();
    }

    @Override
    public void onPhotoSkipped() {
        photo.onPhotoSaved(); // nothing more to wait for
        doubleExposure.onFailure();
    }

    // ==================== Modes and shutter ====================

    @Override
    public void onShutter() {
        if (view.isDialogOpen() || view.isCaptureConfirmShowing()) return; // volume keys
        view.pressShutterHaptic();
        view.closePanels();
        if (state.isStillMode()) {
            photo.onShutter();
        } else if (state.isPanorama()) {
            panorama.toggle();
        } else {
            recording.toggle();
        }
    }

    @Override
    public void onModeSelected(int modeIndex) {
        if (captureIntent.isExternalCapture()) return;
        applyMode(CaptureMode.fromIndex(modeIndex));
    }

    /** Swipe on the viewfinder. */
    public boolean stepMode(int direction) {
        if (captureIntent.isExternalCapture() || view.isCaptureConfirmShowing()) return false;
        int next = state.mode().ordinal() + direction;
        if (state.isRecording() || !CaptureMode.isValidIndex(next)) return false;
        view.selectMode(CaptureMode.fromIndex(next), true);
        applyMode(CaptureMode.fromIndex(next));
        return true;
    }

    private void applyMode(CaptureMode mode) {
        if (state.isRecording()) return;
        if (!restoringMode && !captureIntent.isExternalCapture()) settings.setLastCameraMode(mode.ordinal());
        photo.cancelTimer();
        view.closePanels();
        CaptureMode previous = state.mode();
        state.setMode(mode);

        view.setRackFocusBadge(false);
        if (!mode.usesBokeh()) view.focus().updateCinematicFaceBracket(false, 0.5f, 0.45f, 0.2f, 0.2f);
        bokeh.apply(session.gl());
        if (session.camera() != null) session.camera().setCinematicMode(mode.usesBokeh());
        view.renderFraming(state);
        view.renderShutter(state);
        view.renderPanoramaGuide(state.isPanorama());
        doubleExposure.reset();
        presenter.topBarAndControls();

        boolean needReopen = previous.isStill() != mode.isStill()
                || (previous == CaptureMode.SLOMO) != (mode == CaptureMode.SLOMO)
                || (previous == CaptureMode.MACRO) != (mode == CaptureMode.MACRO)
                || (previous == CaptureMode.PANORAMA) != (mode == CaptureMode.PANORAMA)
                || ((previous == CaptureMode.TIMELAPSE) != (mode == CaptureMode.TIMELAPSE)
                        && settings.getVideoResolution() == AppSettings.RES_4K);
        if (restoringMode) return; // no pipeline yet; opening it will use this mode
        scanner.sync();
        if (needReopen) {
            session.reopen();
        } else {
            livePhoto.sync();
            view.scheduleGlassSync();
        }
    }

    @Override
    public void onFlipCamera() {
        DeviceCameras cameras = state.cameras();
        if (state.isPanorama() || cameras == null || cameras.front == null) return;
        if (state.isDualCamActive()) {
            view.animateFlipButton();
            session.toggleDualCamSwap();
            return;
        }
        if (state.isRecording()) {
            if (state.mode() == CaptureMode.VIDEO && settings.isFlipCameraWhileRecordingEnabled()) {
                view.animateFlipButton();
                session.flipWhileRecording();
            }
            return;
        }
        view.animateFlipButton();
        state.flipCamera();
        session.reopen();
    }

    @Override
    public void onOpenGallery() {
        if (state.isRecording() || captureIntent.isExternalCapture()) return;
        if (captureIntent.secure) {
            KeyguardManager km = (KeyguardManager) activity.getSystemService(Activity.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                toast("Buka kunci layar dulu untuk melihat galeri");
                return;
            }
        }
        activity.startActivity(new Intent(activity, GalleryActivity.class));
    }

    // ==================== Panels ====================

    @Override
    public void onFormatPill() {
        if (state.isRecording() || state.isPanorama()) return;
        if (state.isStillMode() || state.mode() == CaptureMode.SLOMO || state.mode() == CaptureMode.TIMELAPSE) {
            onControlsToggle();
            return;
        }
        view.toggleQuickSettings();
        presenter.quickSettings();
    }

    @Override
    public void onApertureToggle() {
        view.toggleApertureDrawer();
    }

    @Override
    public void onControlsToggle() {
        if (state.isRecording()) return;
        view.toggleControls();
        if (view.isControlsOpen()) peaking(false);
        presenter.topBarAndControls();
    }

    @Override
    public void onLutToggle() {
        if (state.isRecording()) return;
        luts.toggleDrawer();
        peaking(false);
    }

    @Override
    public void onSettings() {
        photo.cancelTimer();
        view.closePanels();
        settingsSheet.show();
    }

    @Override
    public void onProToggle() {
        view.toggleProDrawer();
        if (!view.isProOpen()) peaking(false);
        presenter.controls();
    }

    @Override
    public void onLayoutChanged() {
        view.scheduleGlassSync();
    }

    // ==================== Toggles ====================

    @Override
    public void onFlashCycle() {
        int next = (settings.getFlashMode() + 1) % (state.isStillMode() ? 3 : 2);
        settings.setFlashMode(next);
        if (session.camera() != null) session.camera().setFlashMode(next);
        presenter.topBarAndControls();
    }

    @Override
    public void onTimerCycle() {
        int current = settings.getPhotoTimerSeconds();
        settings.setPhotoTimerSeconds(current == 0 ? 3 : (current == 3 ? 5 : (current == 5 ? 10 : 0)));
        presenter.topBarAndControls();
    }

    @Override
    public void onAspectOrResolutionToggle() {
        if (state.isPanorama()) {
            toast("Panorama memakai resolusi tetap");
            return;
        }
        if (!state.isStillMode()) {
            onResolutionSelected(state.isEffective4K() ? AppSettings.RES_1080P : AppSettings.RES_4K);
            return;
        }
        settings.setPhotoAspectRatio((settings.getPhotoAspectRatio() + 1) % 3);
        view.renderFraming(state);
        livePhoto.sync();
        presenter.topBarAndControls();
    }

    @Override
    public void onGridToggle() {
        settings.setGridEnabled(!settings.isGridEnabled());
        view.renderGrid();
        presenter.controls();
    }

    @Override
    public void onLevelToggle() {
        settings.setLevelerEnabled(!settings.isLevelerEnabled());
        view.renderGrid();
        presenter.controls();
    }

    @Override
    public void onLivePhotoToggle() {
        if (state.isRecording() || !state.isStillMode()) return;
        boolean next = !settings.isLivePhotoEnabled();
        settings.setLivePhotoEnabled(next);
        presenter.topBar();
        livePhoto.sync();
        toast(next ? "Live Photo Aktif" : "Live Photo Nonaktif");
    }

    @Override
    public void onDualCamLayoutToggle() {
        if (!state.isDualCamActive()) return;
        int next = settings.getDualCamLayout() == AppSettings.DUAL_CAM_SPLIT
                ? AppSettings.DUAL_CAM_PIP
                : AppSettings.DUAL_CAM_SPLIT;
        settings.setDualCamLayout(next);
        session.applyDualCamDisplay();
        presenter.topBar();
        view.scheduleGlassSync();
    }

    // ==================== Picture and video format ====================

    @Override
    public void onStyleSelected(int style) {
        settings.setLeicaFilter(style);
        if (session.gl() != null) session.gl().setLeicaFilter(style);
        presenter.controls();
    }

    @Override
    public void onApertureChanged(float fStop) {
        bokeh.setFStop(session.gl(), fStop);
        view.setFStop(fStop);
    }

    @Override
    public void onSlowMoSelected(int factor) {
        settings.setSlowMoFactor(factor);
        presenter.topBarAndControls();
    }

    @Override
    public void onTimeLapseSelected(int speed) {
        settings.setTimeLapseSpeed(speed);
        presenter.topBarAndControls();
    }

    @Override
    public void onExposureBlendSelected(int blend) {
        doubleExposure.selectBlend(blend);
        presenter.topBarAndControls();
    }

    @Override
    public void onDoubleExposureReset() {
        doubleExposure.reset();
    }

    @Override
    public void onDialogChanged() {
        scanner.sync();
    }

    @Override
    public void onOpenCode() {
        scanner.openCurrent();
    }

    @Override
    public void onCodeDetails() {
        scanner.showCurrentDetails();
    }

    @Override
    public void onZoomSpeedSelected(int speed) {
        settings.setZoomSpeed(speed);
        session.zoom().setZoomSpeedMode(speed);
        presenter.all();
    }

    @Override
    public void onResolutionSelected(int resolution) {
        if (resolution == AppSettings.RES_4K) {
            if (!state.supports4K()) {
                toast("Kamera ini hanya mendukung 1080p");
                return;
            }
            settings.setVideoResolution(AppSettings.RES_4K);
            if (settings.getVideoFps() == AppSettings.FPS_60) {
                settings.setVideoFps(AppSettings.FPS_30);
                toast("4K aktif di 30 fps");
            }
        } else {
            settings.setVideoResolution(AppSettings.RES_1080P);
        }
        presenter.all();
        session.reopen();
    }

    @Override
    public void onFpsSelected(int fps) {
        if (fps == AppSettings.FPS_60) {
            if (!state.supports60Fps()) {
                toast("60 fps tidak didukung pada kamera ini");
                return;
            }
            if (settings.getVideoResolution() == AppSettings.RES_4K) {
                settings.setVideoResolution(AppSettings.RES_1080P);
                toast("60 fps aktif di 1080p");
            }
        }
        settings.setVideoFps(fps);
        presenter.all();
        session.reopen();
    }

    @Override
    public void onStabilizationSelected(int mode) {
        if (mode == AppSettings.STAB_HW_EIS) {
            CameraProfile p = state.selectedProfile();
            if (p == null || !p.supportsHardwareEis) {
                toast("HW EIS tidak tersedia di HP ini");
                return;
            }
        }
        settings.setStabilizationMode(mode);
        session.applyGyroEis();
        if (session.camera() != null) session.camera().setHardwareEis(mode == AppSettings.STAB_HW_EIS);
        presenter.quickSettings();
        presenter.topBar();
    }

    // ==================== Focus, zoom, LUTs ====================

    @Override
    public void onUnlockAeAf() {
        if (session.camera() != null) session.camera().setAeAfLock(false);
        view.setAeAfLockBadge(false);
        view.focus().hide();
    }

    @Override
    public void onReleaseTapFocus() {
        bokeh.releaseTap(session.gl());
        recording.noteSubject();
    }

    /** Tap (focus) or long press (focus and lock) on the viewfinder. */
    public void focusAt(float x, float y, boolean lock) {
        // Exposure stays locked for the whole sweep
        if (state.isPanorama() && state.isRecording()) return;
        Camera2Engine camera = session.camera();
        android.graphics.RectF frame = view.previewFrameRect();
        if (camera == null || frame.width() <= 0f || frame.height() <= 0f) return;
        if (x < frame.left || x > frame.right || y < frame.top || y > frame.bottom) return;
        float nx = (x - frame.left) / frame.width();
        float ny = (y - frame.top) / frame.height();
        camera.triggerTapFocus(nx, ny, session.gpuZoom(), lock);
        bokeh.selectByTap(session.gl(), nx, ny);
        recording.noteSubject();

        CameraProfile p = state.selectedProfile();
        if (p != null && p.minFocusDistance <= 0f && fixedFocusTold.add(p.cameraId)) {
            toast("Lensa ini fokusnya tetap, tap hanya mengatur exposure");
        }
        float normEv = 0f;
        if (p != null && p.evRange.getUpper() > 0) {
            normEv = camera.getEvIndex() / (float) p.evRange.getUpper();
        }
        view.focus().showFocus(x, y, lock, normEv);
        view.setAeAfLockBadge(lock);
    }

    @Override
    public void onZoomPreset(float zoom) {
        session.zoom().tapPresetZoom(zoom);
    }

    @Override
    public void onZoomDragged(float zoom) {
        session.zoom().dragToZoom(zoom);
    }

    @Override
    public void onIsoChanged(Integer iso) {
        if (session.camera() != null) session.camera().setManualIso(iso);
    }

    @Override
    public void onShutterChanged(Long shutterNs) {
        if (session.camera() != null) session.camera().setManualShutterNs(shutterNs);
    }

    @Override
    public void onWbKelvinChanged(Integer kelvin) {
        if (session.camera() != null) session.camera().setManualWbKelvin(kelvin);
    }

    @Override
    public void onFocusChanged(Float diopters, boolean adjustingNow) {
        if (session.camera() != null) session.camera().setManualFocusDiopters(diopters);
        peaking(adjustingNow && diopters != null && settings.isFocusPeakingEnabled());
    }

    @Override
    public void onLutStackChanged(String lut1Id, int intensity1, String lut2Id, int intensity2) {
        luts.select(lut1Id, intensity1, lut2Id, intensity2);
    }

    @Override
    public void onImportLut() {
        luts.pickCubeFile();
    }

    @Override
    public void onDeleteLut(LutManager.LutEntry entry) {
        view.dialog("Hapus LUT Custom?")
                .message("Hapus file LUT \"" + entry.name + "\" dari aplikasi?")
                .button("Hapus", GlassDialog.Style.DANGER, () -> luts.delete(entry))
                .button("Batal", GlassDialog.Style.PLAIN, null)
                .show();
    }

    private void peaking(boolean active) {
        GlVideoEngine gl = session.gl();
        if (gl != null) gl.setFocusPeakingActive(active);
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }
}
