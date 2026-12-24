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
        void onPhotoSaved(boolean isRaw);
        void onPhotoSkipped();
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
    /** The GL engine's input surface, kept so a new camera engine can attach to it. */
    private volatile Surface cameraSurface;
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
        view.setGlassSink(shapes -> {
            if (gl != null) gl.setGlassShapes(shapes);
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
                if (height > 0) {
                    viewAspect = width / (float) height;
                    if (camera != null) camera.setViewAspect(viewAspect);
                }
                if (gl != null) {
                    gl.setPreviewSurface(holder.getSurface(), width, height);
                    view.scheduleGlassSync();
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
        gl.setFaceListener(bokeh::onDetectedFace);
        final SceneWatch scene = camera.sceneWatch();
        gl.setSceneListener((small, patch) -> scene.add(small, patch, gyro.isCalm()));
        gl.start((st, surface) -> {
            cameraSurface = surface;
            if (camera != null) camera.setPreviewSurface(surface);
            surfaceReady = true;
            mainHandler.post(() -> {
                SurfaceView surfaceView = view.viewfinder();
                SurfaceHolder holder = surfaceView.getHolder();
                if (gl != null && holder.getSurface() != null && holder.getSurface().isValid()) {
                    gl.setPreviewSurface(holder.getSurface(), surfaceView.getWidth(), surfaceView.getHeight());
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
        engine.setViewAspect(viewAspect);
        if (gyro.hasGyroscope()) engine.setMotionSource(gyro::turned);
        engine.setFrameTimingListener(new Camera2Engine.FrameTimingListener() {
            @Override
            public void onFrameTiming(long exposureNs, long readoutNs, float equivalentFocalMm, float zoom) {
                gyro.setCameraTiming(exposureNs, readoutNs, equivalentFocalMm, zoom);
            }

            @Override
            public void onFrameFocus(long timestampNs, float focalMm, float diopters, boolean calibrated) {
                gyro.setFocus(timestampNs, focalMm, diopters, calibrated);
            }
        });
        if (cameraSurface != null) engine.setPreviewSurface(cameraSurface);
        return engine;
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
        camera.openCamera(
                p,
                still,
                localZoom,
                state.effectiveVideoFps(),
                use4K,
                slowMo,
                hwEis,
                plainLens && settings.isRawPhotoEnabled(),
                plainLens && settings.isHighRes48MpEnabled(),
                pano ? AppSettings.FLASH_OFF : settings.getFlashMode()
        );
        view.renderFraming(state);
        view.renderBokehHint(state);
        livePhoto.sync();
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
            boolean wasAux = state.lens() != LensRole.MAIN;
            boolean aux = lens != LensRole.MAIN;
            state.setLens(lens);
            CameraProfile target = cameras.profileFor(lens);
            if (gl != null) {
                gl.beginLensTransition(globalZoom, wasAux);
                gl.setAuxLensZoomState(aux, state.zoomPlan().baseZoom(lens));
            }
            // Keep auxiliary (and 4K main) lenses at 1.0x so the GPU zooms without ISP stutter
            camera.swapLens(target, (aux || gpuMain) ? 1.0f : lensZoomRatio);
            view.pro().configureFromProfile(target);
        } else if (state.lens() == LensRole.MAIN && !gpuMain) {
            camera.setZoomRatio(lensZoomRatio);
        }
    }

    // ==================== Camera2Engine.Callback (camera thread) ====================

    @Override
    public void onCameraOpened(CameraProfile profile, Size previewSize) {
        if (gl != null) {
            gl.updateCameraGeometry(
                    previewSize.getWidth(),
                    previewSize.getHeight(),
                    profile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT);
        }
        mainHandler.post(() -> {
            view.pro().configureFromProfile(profile);
            listener.onCameraReconfigured();
        });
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
        mainHandler.post(() -> listener.onPhotoSaved(isRaw));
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
