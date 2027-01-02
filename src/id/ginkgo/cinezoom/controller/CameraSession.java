package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Toast;

import id.ginkgo.cinezoom.camera.Camera2Engine;
import id.ginkgo.cinezoom.camera.CameraDiscovery;
import id.ginkgo.cinezoom.camera.CameraHealthStore;
import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.gl.GyroStabilizer;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.model.DeviceCameras;
import id.ginkgo.cinezoom.model.DeviceQuirks;
import id.ginkgo.cinezoom.model.LensRole;
import id.ginkgo.cinezoom.model.SceneWatch;
import id.ginkgo.cinezoom.model.ZoomLensSelector;
import id.ginkgo.cinezoom.model.ZoomPlan;
import id.ginkgo.cinezoom.segmentation.Segmenters;
import id.ginkgo.cinezoom.view.CameraScreenView;

/**
 * Owns the camera pipeline (discovery, Camera2, OpenGL, zoom) and reopens it so that it
 * matches the current {@link CameraState} and {@link AppSettings}.
 */
public final class CameraSession implements Camera2Engine.Callback, SmoothZoomController.Listener {

    /** Notifications for the rest of the screen, delivered on the main thread. */
    public interface Listener {
        void onPipelineOpened();
        void onCameraReconfigured();
        void onShutterFired();
        void onFailure(String message);
        void onPhotoSaved(Uri uri, boolean isRaw);
        void onPhotoSkipped();
        void onSeriesShot(int count);
        void onSeriesPhotoDone();
        void onSeriesEnded();
    }

    private final Activity activity;
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final DeviceQuirks quirks = CameraDiscovery.currentQuirks();
    private final CameraHealthStore health;
    private final GyroStabilizer gyro;
    private final SmoothZoomController zoom;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private BokehController bokeh;
    private LivePhotoController livePhoto;
    private LutController luts;
    private Listener listener;

    private GlVideoEngine gl;
    private Camera2Engine camera;
    /** The GL engine's input surfaces, kept so a new camera engine can attach to them. */
    private volatile Surface cameraSurface;
    private volatile Surface secondaryCameraSurface;
    private boolean surfaceReady = false;
    private float viewAspect = 9f / 16f;

    public CameraSession(Activity activity, AppSettings settings, CameraState state, CameraScreenView view) {
        this.activity = activity;
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.health = new CameraHealthStore(activity);
        this.gyro = new GyroStabilizer(activity);
        this.zoom = new SmoothZoomController(this);
        this.zoom.setDeliveredZoomSource(() -> (gl != null && !state.useGpuZoomOnMain()) ? gl.getDeliveredIspZoom() : 1.0f);
        view.setGlassSink(shapes -> {
            if (gl != null) gl.setGlassShapes(shapes);
        });
        view.setFrameSink(rect -> {
            if (rect.width() > 0f && rect.height() > 0f) {
                viewAspect = rect.width() / rect.height();
                if (camera != null) camera.setViewAspect(viewAspect);
                if (gl != null) {
                    gl.setPreviewFrameRect(
                            Math.round(rect.left),
                            Math.round(rect.top),
                            Math.round(rect.width()),
                            Math.round(rect.height()));
                }
            }
        });
        bindViewfinder(view.viewfinder());
    }

    public void connect(BokehController bokeh, LivePhotoController livePhoto, LutController luts,
                        Listener listener) {
        this.bokeh = bokeh;
        this.livePhoto = livePhoto;
        this.luts = luts;
        this.listener = listener;
    }

    public GlVideoEngine gl() { return gl; }
    public Camera2Engine camera() { return camera; }
    public SmoothZoomController zoom() { return zoom; }
    public GyroStabilizer gyro() { return gyro; }
    public DeviceQuirks quirks() { return quirks; }
    public CameraHealthStore health() { return health; }
    public boolean isSurfaceReady() { return surfaceReady; }
    public boolean isDualLensLive() { return camera != null && camera.isDualLensReady(); }
    public boolean isDualCamSupported() {
        return state.supportsDualCam() && health.getDualCamStatus() != CameraHealthStore.DUAL_FAILED;
    }
    public void resetDualLens() {
        health.setDualLensStatus(CameraHealthStore.DUAL_UNKNOWN);
        if (camera != null) camera.resetDualLensRejection();
    }
    /** Switches the gyroscope stabilizer to what the mode and the settings ask for. */
    public void applyGyroEis() {
        boolean active = !state.isStillMode() && !state.isPanorama() && state.mode() != CaptureMode.SLOMO
                && settings.getStabilizationMode() == AppSettings.STAB_GYRO_EIS;
        gyro.setEisActive(active);
        if (camera != null) camera.setGyroEis(gyro.isEisActive());
    }

    /** How much the GL engine, rather than the camera, magnifies the picture right now. */
    public float gpuZoom() {
        if (state.isFront() || state.usesMacroLens()) return 1f;
        float current = zoom.getCurrentGlobalZoom();
        if (state.lens() != LensRole.MAIN) return Math.max(1f, current / state.zoomPlan().baseZoom(state.lens()));
        return state.useGpuZoomOnMain() ? Math.max(1f, current) : 1f;
    }

    /** Width / height of the viewfinder. */
    public float viewAspect() { return viewAspect; }

    private void bindViewfinder(SurfaceView surfaceView) {
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                if (gl != null) {
                    gl.setPreviewSurface(holder.getSurface(), surfaceView.getWidth(), surfaceView.getHeight());
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (gl != null) {
                    gl.setPreviewSurface(holder.getSurface(), width, height);
                    view.syncPreviewFrame(true);
                    view.scheduleGlassSync();
                } else if (height > 0) {
                    viewAspect = width / (float) height;
                    if (camera != null) camera.setViewAspect(viewAspect);
                }
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (gl != null) gl.setPreviewSurface(null, 0, 0);
            }
        });
    }

    // ==================== Lifecycle ====================

    public void resume() {
        gyro.start();
    }

    /** Creates the engines, or reopens the camera when they are still alive. */
    public void openOrResume() {
        if (gl == null) {
            open();
        } else if (surfaceReady) {
            reopen();
        }
    }

    public void pause() {
        zoom.stop();
        zoom.setInstantUwSwapReady(false);
        gyro.stop();
        if (camera != null) {
            camera.stop();
            camera = null;
        }
        if (gl != null) {
            gl.release();
            gl = null;
            surfaceReady = false;
            cameraSurface = null;
            secondaryCameraSurface = null;
        }
    }

    public void open() {
        // Cameras do not change while the app runs, so they are only probed once
        DeviceCameras cameras = state.cameras() != null ? state.cameras() : discover();
        if (cameras.main == null) {
            Toast.makeText(activity, "Tidak ada kamera yang terdeteksi", Toast.LENGTH_LONG).show();
            return;
        }
        state.setCameras(cameras);
        if (!isDualCamSupported() && settings.isDualCamEnabled()) {
            settings.setDualCamEnabled(false);
        }

        if (settings.getStabilizationMode() == AppSettings.STAB_HW_EIS && !cameras.main.supportsHardwareEis) {
            settings.setStabilizationMode(gyro.hasGyroscope() ? AppSettings.STAB_GYRO_EIS : AppSettings.STAB_OFF);
        }

        ZoomPlan plan = state.zoomPlan();
        zoom.configure(plan);
        zoom.setZoomSpeedMode(settings.getZoomSpeed());
        view.configureZoom(plan, true);
        view.pro().configureFromProfile(cameras.main);
        listener.onPipelineOpened();

        camera = newCamera();
        final Context appContext = activity.getApplicationContext();
        gl = new GlVideoEngine(gyro, () -> Segmenters.create(appContext, false));
        gl.setSubjectListener(bokeh::onSubjectPresence);
        gl.setFrontPreviewMirror(settings.isMirrorFrontPhotoEnabled());
        gl.setHdrBalanceEnabled(settings.isHdrBalanceEnabled());
        gl.setHdrExposureListener(evStops -> {
            Camera2Engine cam = camera;
            if (cam != null) cam.setAutoHdrEvStops(evStops);
        });
        gl.setFaceListener(bokeh::onDetectedFace);
        final SceneWatch scene = camera.sceneWatch();
        gl.setSceneListener((small, patch, place) -> scene.add(small, patch, place, gyro.isCalm()));
        gl.start((st, surface) -> {
            cameraSurface = surface;
            secondaryCameraSurface = gl != null ? gl.getSecondaryCameraSurface() : null;
            if (camera != null) {
                camera.setPreviewSurface(surface);
                camera.setSecondaryPreviewSurface(secondaryCameraSurface);
            }
            surfaceReady = true;
            mainHandler.post(() -> {
                SurfaceView surfaceView = view.viewfinder();
                SurfaceHolder holder = surfaceView.getHolder();
                if (gl != null && holder.getSurface() != null && holder.getSurface().isValid()) {
                    gl.setPreviewSurface(holder.getSurface(), surfaceView.getWidth(), surfaceView.getHeight());
                    view.syncPreviewFrame(true);
                }
                reopen();
                view.scheduleGlassSync();
            });
        });
    }

    private DeviceCameras discover() {
        return new CameraDiscovery(activity, health, quirks).discover();
    }

    /** Reads the cameras again, e.g. after the self test, and reopens. */
    public void rediscover() {
        DeviceCameras cameras = discover();
        if (cameras.main == null) return;
        state.setCameras(cameras);
        state.setLens(LensRole.MAIN);
        reopen();
    }

    private Camera2Engine newCamera() {
        Camera2Engine engine = new Camera2Engine(activity, this, quirks);
        engine.start();
        engine.setFrontPreviewMirrored(settings.isMirrorFrontPhotoEnabled());
        engine.setHdrBalanceEnabled(settings.isHdrBalanceEnabled());
        engine.setViewAspect(viewAspect);
        if (gyro.hasGyroscope()) engine.setMotionSource(gyro::turned);
        engine.setFrameTimingListener(gyro::setCameraTiming);
        if (cameraSurface != null) engine.setPreviewSurface(cameraSurface);
        if (secondaryCameraSurface != null) engine.setSecondaryPreviewSurface(secondaryCameraSurface);
        return engine;
    }

    /** Applies the HDR & Highlight/WB Balance toggle live to both Camera2 and OpenGL. */
    public void applyHdrBalance() {
        boolean enabled = settings.isHdrBalanceEnabled();
        if (gl != null) gl.setHdrBalanceEnabled(enabled);
        if (camera != null) camera.setHdrBalanceEnabled(enabled);
    }

    /** Releases only the camera, so that the self test can open every ID. */
    public void closeCamera() {
        if (camera != null) {
            camera.stop();
            camera = null;
        }
    }

    public void setFrontPreviewMirror(boolean mirror) {
        if (gl != null) gl.setFrontPreviewMirror(mirror);
        if (camera != null) camera.setFrontPreviewMirrored(mirror);
    }

    /** Applies mode, lens, format and picture settings to the pipeline. */
    public void reopen() {
        if (state.cameras() == null || gl == null) {
            open();
            return;
        }
        if (camera == null) camera = newCamera();
        DeviceCameras cameras = state.cameras();
        boolean front = state.isFront();
        boolean macroLens = state.usesMacroLens();
        boolean macro = state.mode() == CaptureMode.MACRO;
        boolean pano = state.isPanorama();

        ZoomPlan plan = state.zoomPlan();
        zoom.configure(plan);
        view.configureZoom(plan, !(front || macroLens || pano));

        float initGlobal;
        if (front || macroLens || pano) {
            initGlobal = 1.0f;
        } else if (macro) {
            // Main-lens macro fallback uses 2.0x magnification for close-up detail
            initGlobal = Math.min(cameras.main.maxZoomRatio, 2.0f);
        } else if (state.lens() != LensRole.MAIN) {
            initGlobal = plan.baseZoom(state.lens());
        } else {
            float current = zoom.getCurrentGlobalZoom();
            initGlobal = plan.ultrawideZoom > 0f ? Math.max(1.0f, current) : Math.max(plan.min, current);
        }
        if (!front && !macro) {
            state.setLens(ZoomLensSelector.select(plan, state.lens(), initGlobal, initGlobal));
        }
        CameraProfile p = state.selectedProfile();
        if (p == null) return;
        LensRole lens = state.lens();
        boolean auxLens = !front && !macro && lens != LensRole.MAIN;

        zoom.setActiveLens(lens);
        zoom.snapToZoom(initGlobal);
        boolean gpuMain = state.useGpuZoomOnMain();
        // Keep auxiliary (and 4K main) lenses at native 1.0x while the GL engine drives the zoom
        float localZoom = (auxLens || gpuMain) ? 1.0f : plan.localZoom(LensRole.MAIN, initGlobal);

        boolean still = state.isStillMode();
        boolean slowMo = state.mode() == CaptureMode.SLOMO;
        int stabMode = settings.getStabilizationMode();
        boolean hwEis = !still && !slowMo && !pano && stabMode == AppSettings.STAB_HW_EIS && p.supportsHardwareEis;
        applyGyroEis();
        boolean bokehActive = state.isBokehMode();
        gl.setAuxLensZoomState(auxLens, plan.baseZoom(lens));
        gl.setGpuZoomForMain(gpuMain);
        gl.setLiveGlobalZoom(initGlobal);
        bokeh.apply(gl);
        gl.setLeicaFilter(settings.getLeicaFilter());
        gl.setComposedLutRgba(luts.composed());
        gl.setLiquidGlassTint(settings.getLiquidGlassTint());
        gl.setAppliedIspGlobalZoom(initGlobal);
        camera.setCinematicMode(bokehActive);
        if (!bokehActive) view.focus().updateCinematicFaceBracket(false, 0.5f, 0.45f, 0.2f, 0.2f);

        // Open a real 4K stream when 4K is active and the current lens supports it
        boolean use4K = state.isEffective4K() && p.supports4KVideo && !auxLens;
        boolean plainLens = !macroLens;
        boolean wantRaw = plainLens && settings.isRawPhotoEnabled();
        boolean want48 = plainLens && settings.isHighRes48MpEnabled();
        int effFps = state.effectiveVideoFps();
        boolean dualCam = state.isDualCamActive();
        CameraProfile companion = null;
        boolean keepCompanionAcrossSwap = false;
        if (dualCam) {
            companion = cameras.front;
            keepCompanionAcrossSwap = true;
        } else {
            boolean dualAllowed = !front && !macro && !pano && !slowMo && !use4K
                    && effFps <= 30 && !wantRaw && !want48
                    && settings.isDualLensSmoothEnabled()
                    && cameras.main != null && cameras.ultrawide != null
                    && health.getDualLensStatus() != CameraHealthStore.DUAL_FAILED
                    && (lens == LensRole.MAIN || lens == LensRole.ULTRAWIDE);
            if (dualAllowed) {
                companion = (lens == LensRole.ULTRAWIDE) ? cameras.main : cameras.ultrawide;
            }
        }
        zoom.setInstantUwSwapReady(false);
        camera.closeSync();
        Surface[] freshSurfaces = gl.recreateCameraSurfacesSync();
        if (freshSurfaces != null && freshSurfaces.length >= 2) {
            cameraSurface = freshSurfaces[0];
            secondaryCameraSurface = freshSurfaces[1];
            camera.setPreviewSurface(cameraSurface);
            camera.setSecondaryPreviewSurface(secondaryCameraSurface);
        } else {
            gl.resetActiveSlot(0);
        }
        applyDualCamDisplay();
        camera.setDualLensCompanion(companion, keepCompanionAcrossSwap);
        camera.openCamera(
                p,
                still,
                localZoom,
                effFps,
                use4K,
                slowMo,
                hwEis,
                wantRaw,
                want48,
                pano ? AppSettings.FLASH_OFF : settings.getFlashMode()
        );
        view.renderFraming(state);
        view.renderBokehHint(state);
        livePhoto.sync();
        view.scheduleGlassSync();
    }

    /** Pushes the current Dual Cam layout (Off / Bubble PiP / Split Atas-Bawah) and swap state to OpenGL. */
    public void applyDualCamDisplay() {
        if (gl == null) return;
        if (!state.isDualCamActive()) {
            gl.setDualCamMode(GlVideoEngine.DUAL_CAM_OFF, false);
            return;
        }
        int glMode = settings.getDualCamLayout() == AppSettings.DUAL_CAM_SPLIT
                ? GlVideoEngine.DUAL_CAM_SPLIT
                : GlVideoEngine.DUAL_CAM_PIP;
        gl.setDualCamMode(glMode, state.isDualCamSwapped());
    }

    /** Swaps which camera is main/bottom vs bubble/top in Dual Cam Video (instant 0ms, works mid-recording). */
    public void toggleDualCamSwap() {
        if (!state.isDualCamActive()) return;
        state.toggleDualCamSwap();
        applyDualCamDisplay();
    }

    /**
     * Smoothly flips Rear <-> Front in the middle of a single continuous Video MP4 recording
     * without stopping the MediaCodec encoder or recreating GL surfaces.
     */
    public void flipWhileRecording() {
        DeviceCameras cameras = state.cameras();
        if (camera == null || gl == null || cameras == null || cameras.front == null || state.isDualCamActive()) {
            return;
        }
        boolean wasFront = state.isFront();
        boolean wasAux = !wasFront && state.lens() != LensRole.MAIN;
        float prevZoom = zoom.getCurrentGlobalZoom();

        state.flipCamera();
        boolean nowFront = state.isFront();
        CameraProfile target = state.selectedProfile();
        if (target == null) return;

        ZoomPlan plan = state.zoomPlan();
        zoom.configure(plan);
        zoom.setActiveLens(LensRole.MAIN);
        zoom.snapToZoom(1.0f);
        zoom.setInstantUwSwapReady(false);
        view.configureZoom(plan, !nowFront);
        view.setZoom(1.0f);
        if (!settings.isAutoSwitchLensWhileRecording() && !nowFront) {
            zoom.setSingleLensLock(true, LensRole.MAIN);
        } else {
            zoom.setSingleLensLock(false, LensRole.MAIN);
        }

        gl.beginLensTransition(prevZoom, wasAux);
        gl.setAuxLensZoomState(false, 1.0f);
        gl.setGpuZoomForMain(state.useGpuZoomOnMain());
        gl.setLiveGlobalZoom(1.0f);
        gl.setAppliedIspGlobalZoom(1.0f);

        // Restore Rear Main+UW companion when flipping back to Rear at 1080p <=30fps; drop it on Front
        CameraProfile companion = null;
        if (!nowFront && !state.isEffective4K() && state.effectiveVideoFps() <= 30
                && settings.isDualLensSmoothEnabled()
                && cameras.main != null && cameras.ultrawide != null
                && health.getDualLensStatus() != CameraHealthStore.DUAL_FAILED) {
            companion = cameras.ultrawide;
        }
        camera.setDualLensCompanion(companion, false);
        camera.swapLens(target, 1.0f);
        view.pro().configureFromProfile(target);
        view.scheduleGlassSync();
    }

    // ==================== SmoothZoomController.Listener ====================

    @Override
    public void onZoomUpdated(float globalZoom, LensRole lens, float lensZoomRatio) {
        view.setZoom(globalZoom);
        DeviceCameras cameras = state.cameras();
        if (state.isFront() || camera == null || cameras == null || state.usesMacroLens()) return;

        boolean gpuMain = state.useGpuZoomOnMain();
        if (gl != null) {
            gl.setGpuZoomForMain(gpuMain);
            gl.setLiveGlobalZoom(globalZoom);
        }

        if (state.mode() != CaptureMode.MACRO && lens != state.lens()) {
            LensRole prevLens = state.lens();
            boolean wasAux = prevLens != LensRole.MAIN;
            boolean aux = lens != LensRole.MAIN;
            state.setLens(lens);
            CameraProfile target = cameras.profileFor(lens);
            if (target != null) {
                gyro.setActiveLensFocal(target.equivalentFocalMm, (aux || gpuMain) ? 1.0f : lensZoomRatio);
            }
            int standbySlot = target != null ? camera.getStandbyGlSlot(target.cameraId) : -1;
            if (gl != null) {
                if (standbySlot >= 0) {
                    gl.switchActiveSlot(standbySlot, globalZoom,
                            wasAux, state.zoomPlan().baseZoom(prevLens),
                            aux, state.zoomPlan().baseZoom(lens));
                } else {
                    gl.beginLensTransition(globalZoom, wasAux);
                    gl.setAuxLensZoomState(aux, state.zoomPlan().baseZoom(lens));
                }
            }
            // Keep auxiliary (and 4K main) lenses at 1.0x so the GPU zooms without ISP stutter
            camera.swapLens(target, (aux || gpuMain) ? 1.0f : lensZoomRatio);
            view.pro().configureFromProfile(target);
        } else if (state.lens() == LensRole.MAIN && !gpuMain) {
            float delivered = (gl != null) ? gl.getDeliveredIspZoom() : 1.0f;
            boolean zoomingOut = lensZoomRatio < delivered - 0.04f;
            boolean deepZoom = lensZoomRatio > delivered * 2.25f;
            boolean settled = !zoom.isAnimating() && !zoom.isUserDragging();
            // Let GPU render silky 60fps floating-point zoom during 1x <-> 2x motion without spamming
            // Camera2 setRepeatingRequest, then lock crisp native ISP zoom once settled (or on zoom-out/deep zoom).
            if (settled || deepZoom) {
                camera.setZoomRatio(lensZoomRatio);
            } else if (zoomingOut) {
                float targetIsp = zoom.isUserDragging()
                        ? lensZoomRatio
                        : Math.max(1.0f, zoom.getTargetGlobalZoom());
                camera.setZoomRatio(targetIsp);
            }
        }
    }

    @Override
    public void onMainIspTarget(float targetMainIspZoom) {
        if (state.isFront() || camera == null || state.usesMacroLens()) return;
        if (state.lens() == LensRole.MAIN && !state.useGpuZoomOnMain()) {
            camera.setZoomRatio(Math.max(1.0f, targetMainIspZoom));
        }
    }

    // ==================== Camera2Engine.Callback (camera thread) ====================

    @Override
    public void onCameraOpened(CameraProfile profile, Size previewSize) {
        if (gl != null) {
            int slot = camera != null ? camera.getActiveGlSlot() : 0;
            gl.ensureActiveSlot(slot);
            gl.updateSlotGeometry(slot,
                    previewSize.getWidth(),
                    previewSize.getHeight(),
                    profile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT);
        }
        mainHandler.post(() -> {
            view.pro().configureFromProfile(profile);
            listener.onCameraReconfigured();
        });
    }

    @Override
    public void onSecondaryCameraOpened(CameraProfile profile, Size previewSize, int glSlot) {
        if (gl != null && previewSize != null) {
            boolean isFront = profile != null && profile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT;
            gl.updateSlotGeometry(glSlot, previewSize.getWidth(), previewSize.getHeight(), isFront);
        }
    }

    @Override
    public void onDualLensStateChanged(boolean active, String standbyCameraId, String failureReason) {
        if (state.isDualCamActive()) {
            if (!active && failureReason != null && !failureReason.isEmpty()) {
                health.setDualCamStatus(CameraHealthStore.DUAL_FAILED);
                settings.setDualCamEnabled(false);
                state.resetDualCamSwap();
            } else if (active) {
                health.setDualCamStatus(CameraHealthStore.DUAL_PASSED);
            }
            mainHandler.post(() -> {
                zoom.setInstantUwSwapReady(false);
                if (!active && failureReason != null && !failureReason.isEmpty()) {
                    applyDualCamDisplay();
                    listener.onCameraReconfigured();
                    Toast.makeText(activity, "Dual Cam tidak didukung HP ini, otomatis dinonaktifkan", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        if (active) {
            health.setDualLensStatus(CameraHealthStore.DUAL_PASSED);
        }
        mainHandler.post(() -> zoom.setInstantUwSwapReady(active));
    }

    @Override
    public void onInstantSwapCompleted(CameraProfile profile, int glSlot, Size previewSize, float appliedLocalZoom) {
        if (gl != null && profile != null) {
            gl.setAppliedIspGlobalZoom(appliedLocalZoom * baseZoomOf(profile));
        }
        mainHandler.post(() -> {
            if (profile != null) view.pro().configureFromProfile(profile);
            listener.onCameraReconfigured();
            zoom.notifyLensSwapSettled();
        });
    }

    @Override
    public void onFrameIspZoomDelivered(CameraProfile profile, long sensorTimestampNs, float actualLocalZoom) {
        if (gl == null || profile == null) return;
        gl.recordFrameIspZoom(sensorTimestampNs, actualLocalZoom * baseZoomOf(profile));
    }

    private float baseZoomOf(CameraProfile profile) {
        DeviceCameras cameras = state.cameras();
        if (cameras == null || profile == null) return 1.0f;
        if (cameras.ultrawide != null && profile.cameraId.equals(cameras.ultrawide.cameraId)) {
            return cameras.ultrawideZoom;
        }
        if (cameras.tele != null && profile.cameraId.equals(cameras.tele.cameraId)) return cameras.teleZoom;
        return 1.0f;
    }

    @Override
    public void onFirstFrameAfterSwap(float appliedLocalZoom) {
        if (gl != null) {
            DeviceCameras cameras = state.cameras();
            float base = (cameras != null && state.lens() != LensRole.MAIN)
                    ? baseZoomOf(cameras.profileFor(state.lens())) : 1.0f;
            gl.setAppliedIspGlobalZoom(appliedLocalZoom * base);
            gl.notifyNewLensReady();
        }
        mainHandler.post(zoom::notifyLensSwapSettled);
    }

    @Override
    public void onIspZoomApplied(CameraProfile profile, float appliedLocalZoom) {
        if (gl == null || profile == null) return;
        gl.setAppliedIspGlobalZoom(appliedLocalZoom * baseZoomOf(profile));
    }

    @Override
    public void onCinematicFaceDetected(boolean hasFace, float normX, float normY, float normW, float normH) {
        bokeh.onCameraFace(gl, hasFace, normX, normY, normW, normH);
    }

    @Override
    public void onPhotoShutterFired() {
        mainHandler.post(listener::onShutterFired);
    }

    @Override
    public void onPhotoSaved(Uri uri, boolean isRaw) {
        mainHandler.post(() -> listener.onPhotoSaved(uri, isRaw));
    }

    @Override
    public void onSeriesShot(int count) {
        mainHandler.post(() -> listener.onSeriesShot(count));
    }

    @Override
    public void onSeriesPhotoDone(Uri uri) {
        mainHandler.post(listener::onSeriesPhotoDone);
    }

    @Override
    public void onSeriesEnded(int count) {
        mainHandler.post(listener::onSeriesEnded);
    }

    @Override
    public void onPhotoSkipped() {
        mainHandler.post(listener::onPhotoSkipped);
    }

    @Override
    public void onCameraError(String message) {
        mainHandler.post(() -> listener.onFailure(message));
    }

    @Override
    public void onCameraUnusable(String cameraId) {
        mainHandler.post(() -> {
            DeviceCameras cameras = state.cameras();
            if (cameras == null || cameraId == null) return;
            // Only auxiliary lenses can be dropped; without main or front there is nothing to show.
            if (cameraId.equals(cameras.main.cameraId)
                    || (cameras.front != null && cameraId.equals(cameras.front.cameraId))
                    || health.hasFailed(cameraId)) {
                return;
            }
            health.markSessionFailure(cameraId);
            rediscover();
        });
    }
}
