package id.ginkgo.cinezoom.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.DngCreator;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.Face;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.RggbChannelVector;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.media.SeriesStore;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CoordinateMapper;
import id.ginkgo.cinezoom.model.DeviceQuirks;
import id.ginkgo.cinezoom.model.FocusKeeper;
import id.ginkgo.cinezoom.model.OrientationMath;
import id.ginkgo.cinezoom.model.SceneWatch;
import id.ginkgo.cinezoom.model.TapFocusPolicy;

/**
 * Full Camera2 controller supporting:
 * - Fast lens swap (0.6x <-> 1x) on a persistent GL SurfaceTexture without dropping recording
 * - True Hardware High-Speed Slow-Motion (CameraConstrainedHighSpeedCaptureSession @ 120/240fps or 60fps)
 * - True 4K UHD (3840x2160) video stream, locked 24/30/60fps, Hardware EIS, native CONTROL_ZOOM_RATIO
 * - Semi-Pro manual controls: ISO, Shutter Speed, WB Kelvin, Manual Focus, EV, AE/AF Lock
 * - Full Photo pipeline: JPEG (12MP / 48MP) + RAW DNG via DngCreator
 */
public class Camera2Engine {
    private static final String TAG = "CineZoom.Camera2";

    public interface Callback {
        void onCameraOpened(CameraProfile profile, Size previewSize);
        void onFirstFrameAfterSwap(float appliedLocalZoom);
        void onIspZoomApplied(CameraProfile profile, float appliedLocalZoom);
        void onCinematicFaceDetected(boolean hasFace, float normX, float normY, float normW, float normH);
        void onPhotoShutterFired();
        void onPhotoSaved(Uri uri, boolean isRaw);
        /** The shutter was pressed while the camera could not take a photo. */
        void onPhotoSkipped();
        /** Another photo of a series was taken; {@code count} so far. */
        void onSeriesShot(int count);
        /** One photo of a series is in the gallery, or could not be saved. */
        void onSeriesPhotoDone(Uri uri);
        void onSeriesEnded(int count);
        void onCameraError(String message);
        /** The camera with this ID could not be opened or configured. */
        void onCameraUnusable(String cameraId);
        /** Called when the standby companion camera has chosen its preview size on {@code glSlot}. */
        default void onSecondaryCameraOpened(CameraProfile profile, Size previewSize, int glSlot) {}
        /** Called when concurrent dual-lens becomes active or drops back to single-lens. */
        default void onDualLensStateChanged(boolean active, String standbyCameraId, String failureReason) {}
        /** Called after an instant 0ms pointer swap between two concurrently streaming lenses. */
        default void onInstantSwapCompleted(CameraProfile profile, int glSlot, Size previewSize, float appliedLocalZoom) {}
        /** Called with the exact SENSOR_TIMESTAMP and applied local zoom of a completed frame. */
        default void onFrameIspZoomDelivered(CameraProfile profile, long sensorTimestampNs, float actualLocalZoom) {}
    }

    private static final class StandbySlot {
        CameraProfile profile;
        CameraCharacteristics chars;
        CameraDevice device;
        CameraCaptureSession session;
        CaptureRequest.Builder builder;
        ImageReader jpegReader;
        Surface surface;
        Size previewSize;
        int glSlot;
        boolean opening;
        boolean ready;
    }

    private static final int CAPTURE_STATE_IDLE = 0;
    private static final int CAPTURE_STATE_WAITING_PRECAPTURE_START = 1;
    private static final int CAPTURE_STATE_WAITING_NON_PRECAPTURE = 2;

    private final Context context;
    private final CameraManager cameraManager;
    private final Callback callback;
    private final DeviceQuirks quirks;
    private volatile boolean frontPreviewMirrored = true;
    /** Width / height of the viewfinder, which shows a center crop of the camera stream. */
    private volatile float viewAspect = 9f / 16f;
    private volatile float streamAspect = 9f / 16f;
    /** Set after a configuration was rejected, to retry with a lighter one. */
    private boolean rawUnsupportedInSession = false;
    private boolean photoStreamUnsupported = false;
    private boolean fourKUnsupportedInSession = false;

    private HandlerThread camThread;
    private Handler camHandler;

    private final Surface[] glSurfaces = new Surface[2];
    private volatile int activeGlSlot = 0;
    private Size activePreviewSize;
    private Surface previewSurface;
    private CameraProfile activeProfile;
    private CameraCharacteristics activeChars;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewBuilder;

    // Concurrent dual-lens standby camera (for zero-delay 0.6x <-> 1x switching on AOSP)
    private CameraProfile companionProfile;
    private StandbySlot standby;
    private volatile String standbyReadyCameraId;
    private volatile int standbyReadyGlSlot = -1;
    private boolean dualLensRejectedByHal = false;
    private boolean keepStandbyAcrossSwap = false;
    private final Runnable openStandbyRunnable = this::openStandbyInternal;

    /** Photos are finished one after the other; two at once could run out of memory. */
    private static final ExecutorService photoWork = Executors.newSingleThreadExecutor(
            work -> new Thread(work, "CineZoomPhotoProc"));
    private static final AtomicInteger burstsInWork = new AtomicInteger();
    private static final int MOST_BURSTS_IN_WORK = 2;

    /** Frames of the burst that is being taken; camera thread only. */
    private static final class Burst {
        final List<byte[]> frames = new ArrayList<>();
        final List<Long> times = new ArrayList<>();
        final PhotoPostProcessor.PhotoMeta meta;
        int expected;

        Burst(PhotoPostProcessor.PhotoMeta meta, int expected) {
            this.meta = meta;
            this.expected = expected;
        }
    }

    private Burst burst;

    /** Photos one after the other while the shutter is held; camera thread only. */
    private static final class Series {
        final PhotoPostProcessor.PhotoMeta meta;
        CaptureRequest request;
        int taken = 0;
        int underWay = 0;
        boolean ending = false;

        Series(PhotoPostProcessor.PhotoMeta meta) {
            this.meta = meta;
        }
    }

    private static final int SERIES_LIMIT = 50;
    /** One is exposed while the last one is being compressed. */
    private static final int SERIES_UNDER_WAY = 2;
    private static final ExecutorService seriesDisk = Executors.newSingleThreadExecutor(
            work -> new Thread(work, "CineZoomSeriesDisk"));
    private static boolean rescued = false;
    private Series series;
    private volatile boolean seriesWanted = false;
    private final Runnable seriesTimeout = this::endSeries;
    /** Frames of a burst that was given up; they may still arrive for a while. */
    private int lateFrames = 0;
    private long lateUntilMs = 0L;
    private int framesToTake = 1;
    private int lastAeState = CaptureResult.CONTROL_AE_STATE_INACTIVE;
    private final Runnable burstTimeout = this::finishBurst;

    private ImageReader jpegReader;
    private ImageReader rawReader;
    private TotalCaptureResult lastStillResult;
    private Image pendingRawImage;
    private int pendingPhotoOrientation = 90;
    private PhotoPostProcessor.PhotoMeta pendingPhotoMeta = new PhotoPostProcessor.PhotoMeta();
    private int captureState = CAPTURE_STATE_IDLE;
    private int precaptureStartFrames = 0;
    private final Runnable precaptureTimeoutRunnable = () -> {
        if (captureState != CAPTURE_STATE_IDLE) {
            Log.w(TAG, "AE precapture timed out, firing still capture");
            fireStillCaptureNow();
        }
    };
    private volatile int lastMeteredIso = 100;
    private volatile long lastMeteredExpNs = 10_000_000L;
    private volatile float lastMeteredAperture = 1.79f;

    private boolean photoMode = false;
    private boolean cinematicMode = false;
    private boolean use4KPreview = false;
    private boolean slowMoHighSpeedRequested = false;
    private boolean activeHighSpeedSession = false;
    private boolean highSpeedFallbackAttempted = false;
    private volatile int activeCaptureFps = 30;
    private boolean rawEnabled = false;
    private boolean highRes48Mp = false;
    private boolean hwEisRequested = false;
    private boolean gyroEis = false;
    private volatile FrameTimingListener frameTiming;
    private int targetFps = 30;
    private int flashMode = AppSettings.FLASH_OFF;
    private boolean torchOn = false;

    // Live zoom & exposure state
    private float currentZoomRatio = 1.0f;
    private int evIndex = 0;
    private boolean hdrBalanceEnabled = true;
    private float autoHdrEvStops = 0.0f;
    private boolean aeAfLocked = false;
    private MeteringRectangle[] focusRegions = null;

    // Tap to focus (camera thread)
    private static final long TAP_SCAN_TIMEOUT_MS = 2000L;
    private static final MeteringRectangle[] WHOLE_PICTURE = {new MeteringRectangle(0, 0, 0, 0, 0)};
    private boolean tapActive = false;
    private boolean tapScanning = false;
    private boolean tapTriggered = false;
    private boolean lockAfterFocus = false;
    private int tapAttempts = 0;
    private long tapScanStartMs = 0L;
    private long tapSettledMs = 0L;
    private float tapLight = Float.NaN;
    private float[] tapOrientation;
    private volatile Supplier<float[]> motionSource;

    // Steady focus (camera thread)
    private final FocusKeeper focusKeeper = new FocusKeeper();
    private final SceneWatch sceneWatch = new SceneWatch();
    private float[] holdOrientation;
    private float holdLight = Float.NaN;
    private MeteringRectangle[] changeRegions;
    /** First frame that knows about the last order to autofocus. */
    private long focusOrderFrame = 0L;
    private long focusOrderMs = 0L;

    // Semi-Pro manual controls (null / <=0 means AUTO)
    private Integer manualIso = null;
    private Long manualShutterNs = null;
    private Integer manualWbKelvin = null;
    private Float manualFocusDiopters = null; // null = Auto AF

    // Swap & clean Android 17 close-before-reopen tracking
    private boolean expectingFirstFrame = false;
    private boolean swapping = false;
    private CameraProfile queuedSwapProfile = null;
    private float queuedSwapZoom = 1.0f;
    private int pendingCloseCount = 0;
    private CameraProfile deferredOpenProfile = null;
    private boolean activeSupportsPerFrameZoom = false;
    private final Runnable deferredOpenFallbackRunnable = new Runnable() {
        @Override
        public void run() {
            if (deferredOpenProfile != null) {
                CameraProfile p = deferredOpenProfile;
                deferredOpenProfile = null;
                pendingCloseCount = 0;
                openCameraDeviceNow(p);
            }
        }
    };

    // Repeating request coalescing + 4K ISP rate limiting (prevents 4K zoom stutter on SD 665)
    private boolean repeatingPending = false;
    private long lastRepeatingMs = 0L;
    private final Runnable applyRepeatingRunnable = new Runnable() {
        @Override
        public void run() {
            repeatingPending = false;
            lastRepeatingMs = android.os.SystemClock.uptimeMillis();
            applyRepeatingNow();
        }
    };

    public Camera2Engine(Context context, Callback callback, DeviceQuirks quirks) {
        this.quirks = quirks;
        this.context = context;
        this.cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.callback = callback;
    }

    public void start() {
        synchronized (Camera2Engine.class) {
            if (!rescued) {
                rescued = true; // before anything new is put there
                photoWork.execute(() -> SeriesStore.rescue(context));
            }
        }
        camThread = new HandlerThread("CineZoomCamera");
        camThread.start();
        camHandler = new Handler(camThread.getLooper());
    }

    /** Synchronously stops repeating and closes active/standby cameras before GL surface recreation. */
    public void closeSync() {
        Handler h = camHandler;
        if (h == null) return;
        final Object lock = new Object();
        boolean posted = h.post(() -> {
            try {
                closeCurrentCameraInternal();
            } finally {
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
        });
        if (posted) {
            synchronized (lock) {
                try {
                    lock.wait(450);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    public void stop() {
        if (camHandler == null) return;
        final Object lock = new Object();
        camHandler.post(() -> {
            closeCurrentCameraInternal();
            synchronized (lock) {
                lock.notifyAll();
            }
        });
        synchronized (lock) {
            try {
                lock.wait(1200);
            } catch (InterruptedException ignored) {
            }
        }
        camThread.quitSafely();
        camThread = null;
        camHandler = null;
    }

    /** Keeps touch and face coordinates in step with how the front preview is drawn. */
    public void setFrontPreviewMirrored(boolean mirrored) {
        frontPreviewMirrored = mirrored;
    }

    /** Hears how every video frame was exposed; needed to match it with the gyroscope. */
    public interface FrameTimingListener {
        void onFrameTiming(long exposureNs, long readoutNs, float equivalentFocalMm, float zoom);
    }

    public void setFrameTimingListener(FrameTimingListener listener) {
        frameTiming = listener;
    }

    /** Tells the camera that the app steadies the video with the gyroscope. */
    public void setGyroEis(boolean enabled) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            if (gyroEis == enabled) return;
            gyroEis = enabled;
            scheduleRepeatingUpdate();
        });
    }

    /** Supplies how far the phone has turned about its x and y axes, or null without gyroscope. */
    public void setMotionSource(Supplier<float[]> source) {
        motionSource = source;
    }

    public void setViewAspect(float aspect) {
        if (aspect > 0f) viewAspect = aspect;
    }

    public void setPreviewSurface(Surface surface) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            this.glSurfaces[0] = surface;
            if (activeGlSlot == 0) this.previewSurface = surface;
        });
    }

    public void setSecondaryPreviewSurface(Surface surface) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            this.glSurfaces[1] = surface;
            if (activeGlSlot == 1) this.previewSurface = surface;
        });
    }

    /** Sets the rear companion lens to keep warm in background (null disables concurrent standby). */
    public void setDualLensCompanion(CameraProfile companion) {
        setDualLensCompanion(companion, false);
    }

    /**
     * Sets a concurrent companion camera (either a rear lens for 0ms zoom handoff, or the front
     * camera for Dual Cam Video). When {@code keepAcrossPrimarySwap} is true, swapping the primary
     * rear lens (e.g. 0.6x <-> 1x) keeps the companion streaming uninterrupted on its GL slot.
     */
    public void setDualLensCompanion(CameraProfile companion, boolean keepAcrossPrimarySwap) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            this.companionProfile = companion;
            this.keepStandbyAcrossSwap = (companion != null) && keepAcrossPrimarySwap;
            if (companion == null) {
                closeStandbyInternal(false, null);
            } else if (standby != null && standby.profile != null
                    && !standby.profile.cameraId.equals(companion.cameraId)) {
                closeStandbyInternal(false, null);
                scheduleOpenStandby();
            } else if (standby == null && !expectingFirstFrame && cameraDevice != null && captureSession != null) {
                scheduleOpenStandby();
            }
        });
    }

    /** Clears a session HAL rejection flag so the user can retry dual-lens after toggling or testing. */
    public void resetDualLensRejection() {
        if (camHandler == null) return;
        camHandler.post(() -> dualLensRejectedByHal = false);
    }

    /** Returns the GL slot (0 or 1) if {@code cameraId} is already streaming in standby, else -1. */
    public int getStandbyGlSlot(String cameraId) {
        if (cameraId != null && cameraId.equals(standbyReadyCameraId)) {
            return standbyReadyGlSlot;
        }
        return -1;
    }

    /** True while a companion lens is concurrently streaming and ready for 0ms handoff. */
    public boolean isDualLensReady() {
        return standbyReadyCameraId != null && standbyReadyGlSlot >= 0;
    }

    public int getActiveGlSlot() {
        return activeGlSlot;
    }

    public void openCamera(CameraProfile profile, boolean isPhotoMode, float initialZoom,
                           int fps, boolean use4K, boolean hwEis, boolean raw, boolean hiRes48, int flash) {
        openCamera(profile, isPhotoMode, initialZoom, fps, use4K, false, hwEis, raw, hiRes48, flash);
    }

    public void openCamera(CameraProfile profile, boolean isPhotoMode, float initialZoom,
                           int fps, boolean use4K, boolean slowMoHighSpeed,
                           boolean hwEis, boolean raw, boolean hiRes48, int flash) {
        if (camHandler == null || profile == null) return;
        camHandler.post(() -> {
            this.photoMode = isPhotoMode;
            this.slowMoHighSpeedRequested = slowMoHighSpeed && !isPhotoMode;
            this.highSpeedFallbackAttempted = false;
            this.rawUnsupportedInSession = false;
            this.fourKUnsupportedInSession = false;
            this.dualLensRejectedByHal = false;
            this.use4KPreview = use4K && !isPhotoMode && !this.slowMoHighSpeedRequested;
            this.currentZoomRatio = clampZoomForProfile(profile, initialZoom);
            this.targetFps = fps;
            this.hwEisRequested = hwEis;
            this.rawEnabled = raw && profile.supportsRaw;
            this.highRes48Mp = hiRes48 && profile.supportsHighResPhoto();
            this.flashMode = flash;
            this.torchOn = !isPhotoMode && (flash == AppSettings.FLASH_ON);
            this.expectingFirstFrame = true;
            this.activeGlSlot = 0;
            this.previewSurface = glSurfaces[0];
            openCameraInternal(profile, false);
        });
    }

    public int getActiveCaptureFps() {
        return activeCaptureFps;
    }

    /** Sensitivity and exposure the camera last metered, for photo captions. */
    public int meteredIso() {
        return lastMeteredIso;
    }

    public long meteredExposureNs() {
        return lastMeteredExpNs;
    }

    public boolean isHighSpeedSessionActive() {
        return activeHighSpeedSession;
    }

    /** Fast lens swap during active preview or active recording (0ms when standby lens is live!) */
    public void swapLens(CameraProfile newProfile, float initialZoom) {
        if (camHandler == null || newProfile == null) return;
        camHandler.post(() -> {
            if (activeProfile != null && activeProfile.cameraId.equals(newProfile.cameraId) && !swapping) {
                setZoomRatio(initialZoom);
                if (callback != null) callback.onFirstFrameAfterSwap(currentZoomRatio);
                return;
            }
            if (!swapping && standby != null && standby.ready
                    && standby.device != null && standby.session != null
                    && standby.profile != null && standby.profile.cameraId.equals(newProfile.cameraId)) {
                promoteStandbyInternal(initialZoom);
                return;
            }
            if (swapping) {
                queuedSwapProfile = newProfile;
                queuedSwapZoom = initialZoom;
                return;
            }
            swapping = true;
            this.highSpeedFallbackAttempted = false;
            this.currentZoomRatio = clampZoomForProfile(newProfile, initialZoom);
            this.expectingFirstFrame = true;
            boolean keepStandby = keepStandbyAcrossSwap
                    && standby != null && standby.profile != null
                    && !standby.profile.cameraId.equals(newProfile.cameraId);
            openCameraInternal(newProfile, keepStandby);
        });
    }

    public void setZoomRatio(float ratio) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            if (activeProfile == null) return;
            float clamped = clampZoomForProfile(activeProfile, ratio);
            if (Math.abs(clamped - currentZoomRatio) < 0.002f) return;
            currentZoomRatio = clamped;
            scheduleRepeatingUpdate();
        });
    }

    public void setEvIndex(int ev) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            if (activeProfile == null) return;
            evIndex = Math.max(activeProfile.evRange.getLower(), Math.min(activeProfile.evRange.getUpper(), ev));
            scheduleRepeatingUpdate();
        });
    }

    public int getEvIndex() {
        return evIndex;
    }

    /** Enables or disables automatic highlight-protect EV trim (yields whenever manual EV/tap-AE is active). */
    public void setHdrBalanceEnabled(boolean enabled) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            if (hdrBalanceEnabled == enabled) return;
            hdrBalanceEnabled = enabled;
            if (!enabled) autoHdrEvStops = 0f;
            scheduleRepeatingUpdate();
            refreshStandbyExposure();
        });
    }

    /**
     * Updates the smooth highlight-protect EV trim (in stops <= 0) from the live GL highlight meter.
     * Only touches the Camera2 repeating request when the integer EV step actually changes.
     */
    public void setAutoHdrEvStops(float evStops) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            int prevStep = computeAutoHdrEvStep(activeProfile);
            autoHdrEvStops = Math.max(-1.6f, Math.min(0f, evStops));
            int nextStep = computeAutoHdrEvStep(activeProfile);
            if (nextStep != prevStep) {
                scheduleRepeatingUpdate();
            }
            refreshStandbyExposure();
        });
    }

    private int computeAutoHdrEvStep(CameraProfile p) {
        if (!hdrBalanceEnabled || p == null || isFront(p)) return 0;
        if (evIndex != 0 || aeAfLocked || focusRegions != null) return 0;
        if (manualIso != null || manualShutterNs != null) return 0;
        float stepSize = p.evStep > 0.01f ? p.evStep : (1f / 6f);
        float stops = autoHdrEvStops;
        if (isUltrawideProfile(p)) {
            stops = Math.min(stops, id.ginkgo.cinezoom.model.HdrBalanceMath.UW_BASE_EV);
        }
        return Math.round(stops / stepSize);
    }

    private void refreshStandbyExposure() {
        StandbySlot s = standby;
        if (s == null || !s.ready || s.session == null || s.builder == null || s.profile == null) return;
        if (isFront(s.profile)) return;
        int targetEv = computeAutoHdrEvStep(s.profile);
        int clamped = Math.max(s.profile.evRange.getLower(), Math.min(s.profile.evRange.getUpper(), targetEv));
        Integer cur = s.builder.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION);
        if (cur != null && cur == clamped) return;
        try {
            s.builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clamped);
            s.session.setRepeatingRequest(s.builder.build(), null, camHandler);
        } catch (Exception ignored) {
        }
    }

    public void setTorch(boolean on) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            torchOn = on;
            scheduleRepeatingUpdate();
        });
    }

    public void setFlashMode(int mode) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            flashMode = mode;
            if (!photoMode) {
                torchOn = (mode == AppSettings.FLASH_ON);
            }
            scheduleRepeatingUpdate();
        });
    }

    public void setCinematicMode(boolean enabled) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            cinematicMode = enabled;
            scheduleRepeatingUpdate();
        });
    }

    public void setHardwareEis(boolean enabled) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            hwEisRequested = enabled;
            scheduleRepeatingUpdate();
        });
    }

    public void setManualIso(Integer iso) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            manualIso = iso;
            scheduleRepeatingUpdate();
        });
    }

    public void setManualShutterNs(Long shutterNs) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            manualShutterNs = shutterNs;
            scheduleRepeatingUpdate();
        });
    }

    public void setManualWbKelvin(Integer kelvin) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            manualWbKelvin = kelvin;
            scheduleRepeatingUpdate();
        });
    }

    public void setManualFocusDiopters(Float diopters) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            manualFocusDiopters = diopters;
            forgetTapFocus();
            scheduleRepeatingUpdate();
        });
    }

    public void resetManualControls() {
        if (camHandler == null) return;
        camHandler.post(() -> {
            manualIso = null;
            manualShutterNs = null;
            manualWbKelvin = null;
            manualFocusDiopters = null;
            evIndex = 0;
            aeAfLocked = false;
            forgetTapFocus();
            scheduleRepeatingUpdate();
        });
    }

    public void setAeAfLock(boolean locked) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            aeAfLocked = locked;
            if (!locked) endTapFocus();
            scheduleRepeatingUpdate();
        });
    }

    /**
     * Focuses and meters on a point of the viewfinder, and stays there until the scene changes.
     *
     * @param gpuZoom   how much the GL engine magnifies the camera stream right now
     * @param lockAfter keep focus and exposure until {@link #setAeAfLock} releases them
     */
    public void triggerTapFocus(float normX, float normY, float gpuZoom, boolean lockAfter) {
        if (camHandler == null) return;
        camHandler.post(() -> {
            if (activeChars == null || previewBuilder == null || captureSession == null || activeProfile == null) return;
            Rect activeRect = activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (activeRect == null) return;

            // viewfinder -> camera stream -> whole sensor, both of which are cropped
            float zoom = Math.max(1f, gpuZoom);
            float[] stream = CoordinateMapper.cropToFull(0.5f + (normX - 0.5f) / zoom, 0.5f + (normY - 0.5f) / zoom,
                    viewAspect, streamAspect);
            float[] upright = CoordinateMapper.cropToFull(stream[0], stream[1], streamAspect,
                    uprightAspect(activeRect));
            float[] sensor = CoordinateMapper.previewToSensor(upright[0], upright[1],
                    activeProfile.sensorOrientation, isMirrored(activeProfile));

            // Regions follow CONTROL_ZOOM_RATIO by themselves, but not a crop region
            Rect area = activeProfile.supportsZoomRatio ? activeRect : zoomCrop(activeRect);
            int cx = area.left + (int) (sensor[0] * area.width());
            int cy = area.top + (int) (sensor[1] * area.height());
            int halfW = (int) (area.width() / 12 / zoom);
            int halfH = (int) (area.height() / 12 / zoom);
            Rect r = new Rect(
                    Math.max(area.left, cx - halfW),
                    Math.max(area.top, cy - halfH),
                    Math.min(area.right, cx + halfW),
                    Math.min(area.bottom, cy + halfH)
            );
            if (r.width() <= 0 || r.height() <= 0) return;

            focusRegions = new MeteringRectangle[]{new MeteringRectangle(r, 900)};
            manualFocusDiopters = null; // return to AF on tap
            aeAfLocked = false; // let exposure meter the new point before any lock
            lockAfterFocus = lockAfter;
            tapActive = true;
            tapAttempts = 0;
            startTapScan();
        });
    }

    private boolean canScanFocus() {
        return activeProfile.minFocusDistance > 0f
                && supports(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, CameraMetadata.CONTROL_AF_MODE_AUTO);
    }

    /**
     * One full search for the tapped point. This needs AF mode AUTO: in the continuous modes a
     * trigger only freezes the lens where it is.
     */
    private void startTapScan() {
        tapAttempts++;
        tapTriggered = false;
        tapScanning = true;
        tapScanStartMs = android.os.SystemClock.uptimeMillis();
        try {
            if (canScanFocus()) {
                sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, null);
                applyRepeatingNow(); // AUTO mode and the new regions
                sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_START, new CameraCaptureSession.CaptureCallback() {
                    @Override
                    public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request,
                                                   TotalCaptureResult result) {
                        tapTriggered = true; // focus states before this belong to the last search
                    }
                });
            } else {
                applyRepeatingNow(); // fixed lens: only exposure can follow the tap
            }
        } catch (Exception e) {
            Log.w(TAG, "Tap focus failed", e);
            tapScanning = false;
        }
    }

    private void sendAfTrigger(int trigger, CameraCaptureSession.CaptureCallback done) throws CameraAccessException {
        configureBuilder(previewBuilder, false);
        previewBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, trigger);
        try {
            if (activeHighSpeedSession && captureSession instanceof CameraConstrainedHighSpeedCaptureSession) {
                CameraConstrainedHighSpeedCaptureSession hs = (CameraConstrainedHighSpeedCaptureSession) captureSession;
                hs.captureBurst(hs.createHighSpeedRequestList(previewBuilder.build()), done, camHandler);
            } else {
                captureSession.capture(previewBuilder.build(), done, camHandler);
            }
        } finally {
            previewBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
        }
    }

    /** Follows the search, applies a requested lock, and later hands back to autofocus. */
    private void processTapFocus(TotalCaptureResult result) {
        if (!tapActive) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (tapScanning) {
            Integer state = tapTriggered ? result.get(CaptureResult.CONTROL_AF_STATE) : null;
            boolean focused = state != null && state == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED;
            boolean missed = state != null && state == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED;
            // A fixed lens has nothing to search; just let exposure settle
            boolean timeout = now - tapScanStartMs > (canScanFocus() ? TAP_SCAN_TIMEOUT_MS : 700L);
            // Contrast autofocus often misses on the first try
            if (missed && tapAttempts < 2) {
                startTapScan();
                return;
            }
            if (!focused && !missed && !timeout) return;
            tapScanning = false;
            tapSettledMs = now;
            sceneWatch.begin();
            tapLight = Float.NaN;
            tapOrientation = motionSource != null ? motionSource.get() : null;
            if (lockAfterFocus) {
                aeAfLocked = true;
                scheduleRepeatingUpdate();
            }
            return;
        }
        if (aeAfLocked) return;

        float light = lightLevel();
        // Exposure needs a moment to settle on the new point before it can serve as reference
        if (now - tapSettledMs < 1000L || Float.isNaN(tapLight)) tapLight = light;
        if (TapFocusPolicy.shouldRelease(now - tapSettledMs, turnedSince(tapOrientation), light - tapLight,
                sceneWatch.hasChanged())) {
            endTapFocus();
        }
    }

    // Where the phone pointed during the last second or so
    private static final long PAN_WINDOW_MS = 1200L;
    private static final float PAN_RADIANS = 0.03f;
    private final java.util.ArrayDeque<float[]> pointed = new java.util.ArrayDeque<>();

    /** True when the phone was turned noticeably within the last moments. */
    private boolean justPanned(long nowMs) {
        float[] at = motionSource != null ? motionSource.get() : null;
        if (at == null) return false;
        float seconds = nowMs % 1_000_000L / 1000f;
        pointed.addLast(new float[]{at[0], at[1], seconds});
        while (!pointed.isEmpty() && (seconds - pointed.peekFirst()[2] > PAN_WINDOW_MS / 1000f
                || seconds < pointed.peekFirst()[2])) {
            pointed.removeFirst();
        }
        for (float[] p : pointed) {
            if (Math.hypot(at[0] - p[0], at[1] - p[1]) > PAN_RADIANS) return true;
        }
        return false;
    }

    /** Rotation of the phone since a moment in radians, NaN without a gyroscope. */
    private float turnedSince(float[] orientation) {
        float[] at = motionSource != null ? motionSource.get() : null;
        if (at == null || orientation == null) return Float.NaN;
        return (float) Math.hypot(at[0] - orientation[0], at[1] - orientation[1]);
    }

    /** Lets the {@link FocusKeeper} decide when the lens may move, and carries it out. */
    private void keepFocusSteady(TotalCaptureResult result) {
        if (!photoMode || activeProfile == null || tapActive || manualFocusDiopters != null || activeHighSpeedSession
                || activeProfile.minFocusDistance <= 0f || burst != null || series != null) {
            return;
        }
        Integer mode = result.get(CaptureResult.CONTROL_AF_MODE);
        Integer state = result.get(CaptureResult.CONTROL_AF_STATE);
        if (focusOrderFrame == Long.MAX_VALUE
                && android.os.SystemClock.uptimeMillis() - focusOrderMs > 1000L) {
            focusOrderFrame = 0L; // the order got lost
        }
        // Frames from before the last change of mode say nothing about it
        if (mode == null || state == null || mode != wantedAfMode()
                || result.getFrameNumber() < focusOrderFrame) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        float light = lightLevel();
        if (Float.isNaN(holdLight)) holdLight = light;
        boolean wasHolding = focusKeeper.isHolding();
        FocusKeeper.Action action = focusKeeper.step(state, aeAfLocked, turnedSince(holdOrientation),
                justPanned(now), light - holdLight, sceneWatch, now);
        if (!wasHolding && focusKeeper.isHolding()) {
            holdOrientation = motionSource != null ? motionSource.get() : null;
            holdLight = light;
        }
        if (action == FocusKeeper.Action.ACCEPT) {
            holdOrientation = motionSource != null ? motionSource.get() : null;
            holdLight = light;
            return;
        }
        if (action == FocusKeeper.Action.NONE) return;
        try {
            switch (action) {
                case FINISH:
                    sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_START, focusOrdered);
                    break;
                case FORCE:
                    // No cancelling before: that makes the lens jump
                    changeRegions = sceneWatch.hasPlaceOfChange() ? regionAround(sceneWatch.placeOfChange()) : null;
                    applyRepeatingNow(); // AUTO mode, at the place of the change
                    sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_START, focusOrdered);
                    break;
                default: // RELEASE
                    changeRegions = sceneWatch.hasPlaceOfChange() ? regionAround(sceneWatch.placeOfChange()) : null;
                    sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, focusOrdered);
                    applyRepeatingNow(); // following again, at the place of the change
                    break;
            }
            focusOrderFrame = Long.MAX_VALUE; // until the order has reached the camera
            focusOrderMs = now;
        } catch (Exception e) {
            Log.w(TAG, "Steady focus failed", e);
        }
    }

    private final CameraCaptureSession.CaptureCallback focusOrdered = new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
            focusOrderFrame = result.getFrameNumber();
        }
    };

    private int wantedAfMode() {
        if (tapActive && canScanFocus() || (photoMode && focusKeeper.isForced() && canScanFocus())) {
            return CameraMetadata.CONTROL_AF_MODE_AUTO;
        }
        if (!photoMode && supports(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES,
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
            return CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO;
        }
        boolean quick = supports(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES,
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        return quick ? CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE : CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO;
    }

    /** A quarter of the picture around a place, drawn a little to the middle, where subjects are. */
    private MeteringRectangle[] regionAround(float[] place) {
        Rect full = activeChars != null ? activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) : null;
        if (full == null || isFront(activeProfile)) return null;
        float x = Math.max(0.25f, Math.min(0.75f, 0.5f + (place[0] - 0.5f) * 0.75f));
        float y = Math.max(0.25f, Math.min(0.75f, 0.5f + (place[1] - 0.5f) * 0.75f));
        float[] upright = CoordinateMapper.cropToFull(x, y, streamAspect, uprightAspect(full));
        float[] sensor = CoordinateMapper.previewToSensor(upright[0], upright[1],
                activeProfile.sensorOrientation, isMirrored(activeProfile));
        Rect area = activeProfile.supportsZoomRatio ? full : zoomCrop(full);
        int halfW = area.width() / 8, halfH = area.height() / 8;
        int cx = area.left + (int) (sensor[0] * area.width());
        int cy = area.top + (int) (sensor[1] * area.height());
        return new MeteringRectangle[]{new MeteringRectangle(new Rect(Math.max(area.left, cx - halfW),
                Math.max(area.top, cy - halfH), Math.min(area.right, cx + halfW),
                Math.min(area.bottom, cy + halfH)), 900)};
    }

    /** Receives small copies of the picture to notice when the scene changes. */
    public SceneWatch sceneWatch() {
        return sceneWatch;
    }

    /** Metered light in stops; only differences mean anything. */
    private float lightLevel() {
        return (float) (Math.log(Math.max(1.0, lastMeteredIso) * Math.max(1.0, lastMeteredExpNs)) / Math.log(2));
    }

    /** Back to continuous autofocus over the whole picture. */
    private void endTapFocus() {
        if (!tapActive) return;
        forgetTapFocus();
        if (captureSession == null || previewBuilder == null || activeProfile == null) return;
        try {
            sendAfTrigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL, null);
        } catch (Exception e) {
            Log.w(TAG, "Releasing tap focus failed", e);
        }
        applyRepeatingNow();
    }

    private void forgetTapFocus() {
        focusKeeper.reset(android.os.SystemClock.uptimeMillis());
        holdLight = Float.NaN;
        changeRegions = null;
        focusOrderFrame = 0L;
        tapActive = false;
        tapScanning = false;
        lockAfterFocus = false;
        focusRegions = null;
    }

    public void capturePhoto(int deviceRotationDeg, PhotoPostProcessor.PhotoMeta postMeta) {
        if (camHandler == null) {
            if (callback != null) callback.onPhotoSkipped();
            return;
        }
        camHandler.post(() -> {
            if (!photoMode || cameraDevice == null || captureSession == null || jpegReader == null || activeProfile == null) {
                if (callback != null) callback.onPhotoSkipped();
                return;
            }
            if (captureState != CAPTURE_STATE_IDLE) {
                if (callback != null) callback.onPhotoSkipped();
                return; // Precapture already in flight
            }
            if (burst != null || series != null) { // the next photo starts when this one has all its frames
                camHandler.postDelayed(() -> capturePhoto(deviceRotationDeg, postMeta), 40L);
                return;
            }
            if (tapScanning && canScanFocus()
                    && android.os.SystemClock.uptimeMillis() - tapScanStartMs < TAP_SCAN_TIMEOUT_MS) {
                // The lens is still moving; the photo would be soft
                camHandler.postDelayed(() -> capturePhoto(deviceRotationDeg, postMeta), 40L);
                return;
            }
            try {
                pendingPhotoOrientation = OrientationMath.jpegOrientation(
                        activeProfile.sensorOrientation, deviceRotationDeg, isFront(activeProfile), quirks);
                pendingPhotoMeta = (postMeta != null) ? postMeta : new PhotoPostProcessor.PhotoMeta();
                pendingPhotoMeta.iso = manualIso != null ? manualIso : lastMeteredIso;
                pendingPhotoMeta.exposureNs = manualShutterNs != null ? manualShutterNs : lastMeteredExpNs;
                pendingPhotoMeta.focalMm = activeProfile.focalLength;
                pendingPhotoMeta.apertureF = lastMeteredAperture;
                pendingPhotoMeta.isFront = activeProfile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT;

                lastStillResult = null;
                if (pendingRawImage != null) {
                    pendingRawImage.close();
                    pendingRawImage = null;
                }

                boolean useManualExposure = !activeHighSpeedSession
                        && (manualIso != null || manualShutterNs != null)
                        && activeProfile.supportsManualSensor;
                boolean wantFlashPrecapture = activeProfile.supportsFlash
                        && !useManualExposure
                        && (flashMode == AppSettings.FLASH_ON || flashMode == AppSettings.FLASH_AUTO)
                        && previewBuilder != null;

                framesToTake = burstLength();
                if (wantFlashPrecapture && framesToTake == 1) {
                    runAePrecaptureSequence();
                } else {
                    fireStillCaptureNow();
                }
            } catch (Exception e) {
                captureState = CAPTURE_STATE_IDLE;
                Log.e(TAG, "capturePhoto failed", e);
                if (callback != null) callback.onCameraError("Gagal memotret: " + e.getMessage());
            }
        });
    }

    /** Takes photos as fast as the camera can until {@link #stopSeries}. */
    public void startSeries(int deviceRotationDeg, PhotoPostProcessor.PhotoMeta meta) {
        seriesWanted = true;
        if (camHandler == null) return;
        camHandler.post(() -> beginSeries(deviceRotationDeg, meta));
    }

    public void stopSeries() {
        seriesWanted = false;
        if (camHandler == null) return;
        camHandler.post(() -> {
            if (series == null) return;
            series.ending = true;
            if (series.underWay == 0) {
                endSeries();
            } else {
                camHandler.postDelayed(seriesTimeout, 3000L);
            }
        });
    }

    private void beginSeries(int deviceRotationDeg, PhotoPostProcessor.PhotoMeta meta) {
        if (!seriesWanted || series != null || !photoMode || cameraDevice == null || captureSession == null
                || jpegReader == null || activeProfile == null) {
            return;
        }
        if (burst != null || captureState != CAPTURE_STATE_IDLE) {
            camHandler.postDelayed(() -> beginSeries(deviceRotationDeg, meta), 40L);
            return;
        }
        try {
            meta.focalMm = activeProfile.focalLength;
            meta.isFront = activeProfile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT;
            CaptureRequest.Builder still = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            still.addTarget(jpegReader.getSurface());
            still.addTarget(previewSurface); // the viewfinder goes on
            configureBuilder(still, true);
            setIfSupported(still, CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST,
                    CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
            setIfSupported(still, CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                    CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
            Integer aeMode = still.get(CaptureRequest.CONTROL_AE_MODE);
            if (aeMode != null && aeMode != CameraMetadata.CONTROL_AE_MODE_OFF) {
                still.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON); // a flash cannot keep up
                still.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF);
            }
            still.set(CaptureRequest.JPEG_ORIENTATION, OrientationMath.jpegOrientation(
                    activeProfile.sensorOrientation, deviceRotationDeg, isFront(activeProfile), quirks));
            still.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
            series = new Series(meta);
            series.request = still.build();
            continueSeries();
        } catch (Exception e) {
            Log.e(TAG, "Series failed to start", e);
            endSeries();
        }
    }

    private void continueSeries() {
        while (series != null && !series.ending && series.underWay < SERIES_UNDER_WAY
                && series.taken + series.underWay < SERIES_LIMIT) {
            try {
                series.underWay++;
                captureSession.capture(series.request, new CameraCaptureSession.CaptureCallback() {
                    @Override
                    public void onCaptureFailed(CameraCaptureSession session, CaptureRequest request, CaptureFailure failure) {
                        if (series == null) return;
                        series.underWay--;
                        series.ending = true;
                        if (series.underWay <= 0) endSeries();
                    }
                }, camHandler);
            } catch (Exception e) {
                Log.w(TAG, "Series stopped", e);
                endSeries();
            }
        }
    }

    private void addSeriesShot(byte[] jpeg, long takenNs) {
        final Series current = series;
        current.underWay--;
        final int number = ++current.taken;
        final PhotoPostProcessor.PhotoMeta meta = current.meta.copy();
        meta.iso = manualIso != null ? manualIso : lastMeteredIso;
        meta.exposureNs = manualShutterNs != null ? manualShutterNs : lastMeteredExpNs;
        meta.apertureF = lastMeteredAperture;
        meta.pressedMs = System.currentTimeMillis();
        meta.seriesNumber = number;
        meta.takenNs = new long[]{takenNs};
        if (callback != null) callback.onSeriesShot(number);
        seriesDisk.execute(() -> {
            try {
                File file = SeriesStore.put(context, jpeg, meta.pressedMs, number);
                photoWork.execute(() -> developFromDisk(file, meta));
            } catch (Exception e) {
                Log.w(TAG, "No room on disk, keeping the photo in memory", e);
                photoWork.execute(() -> developSeriesPhoto(jpeg, meta));
            }
        });
        if (current.taken >= SERIES_LIMIT) current.ending = true;
        if (current.ending && current.underWay <= 0) {
            endSeries();
        } else {
            continueSeries();
        }
    }

    private void developFromDisk(File file, PhotoPostProcessor.PhotoMeta meta) {
        try {
            developSeriesPhoto(Files.readAllBytes(file.toPath()), meta);
            Files.deleteIfExists(file.toPath());
        } catch (Exception e) {
            Log.e(TAG, "A photo of the series is missing", e);
            if (callback != null) callback.onSeriesPhotoDone(null);
        }
    }

    private void developSeriesPhoto(byte[] jpeg, PhotoPostProcessor.PhotoMeta meta) {
        Uri uri = null;
        try {
            uri = PhotoPostProcessor.processAndSave(context, jpeg, meta);
        } catch (Throwable e) {
            Log.e(TAG, "Post-processing a series photo failed", e);
        }
        if (callback != null) callback.onSeriesPhotoDone(uri);
    }

    private void endSeries() {
        if (camHandler != null) camHandler.removeCallbacks(seriesTimeout);
        Series done = series;
        series = null;
        if (done == null) return;
        lateFrames = Math.max(0, done.underWay);
        lateUntilMs = android.os.SystemClock.uptimeMillis() + 3000L;
        if (callback != null) callback.onSeriesEnded(done.taken);
    }

    /** How many frames to merge into the photo; the darker, the more they help. */
    private int burstLength() {
        if (!pendingPhotoMeta.multiFrame || highRes48Mp || burstsInWork.get() >= MOST_BURSTS_IN_WORK) return 1;
        boolean flashWillFire = activeProfile.supportsFlash && (flashMode == AppSettings.FLASH_ON
                || flashMode == AppSettings.FLASH_AUTO
                && lastAeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED);
        if (flashWillFire || pendingPhotoMeta.exposureNs > 250_000_000L) return 1;
        if (pendingPhotoMeta.exposureNs > 100_000_000L) return 3;
        return pendingPhotoMeta.iso >= 1600 ? 6 : pendingPhotoMeta.iso >= 400 ? 5 : 4;
    }

    private void addBurstFrame(byte[] jpeg, long takenNs) {
        burst.frames.add(jpeg);
        burst.times.add(takenNs);
        if (burst.frames.size() >= burst.expected) finishBurst();
    }

    /** Hands over what has arrived; after an error that may be fewer frames than wanted. */
    private void finishBurst() {
        if (camHandler != null) camHandler.removeCallbacks(burstTimeout);
        Burst done = burst;
        burst = null;
        if (done == null) return;
        lateFrames = done.expected - done.frames.size();
        lateUntilMs = android.os.SystemClock.uptimeMillis() + 3000L;
        if (done.frames.isEmpty()) {
            if (callback != null) callback.onCameraError("Gagal memotret");
            return;
        }
        burstsInWork.incrementAndGet();
        PhotoPostProcessor.PhotoMeta meta = done.meta.copy();
        meta.takenNs = new long[done.times.size()];
        for (int i = 0; i < meta.takenNs.length; i++) meta.takenNs[i] = done.times.get(i);
        develop(done.frames, meta, burstsInWork::decrementAndGet);
    }

    private void develop(List<byte[]> frames, PhotoPostProcessor.PhotoMeta meta, Runnable done) {
        photoWork.execute(() -> {
            try {
                Uri uri = PhotoPostProcessor.processAndSave(context, frames, meta);
                if (callback != null) callback.onPhotoSaved(uri, false);
            } catch (Throwable ex) {
                Log.e(TAG, "Post-process JPEG failed", ex);
                if (callback != null) callback.onCameraError("Gagal memproses foto: " + ex.getMessage());
            } finally {
                if (done != null) done.run();
            }
        });
    }

    /**
     * Standard Android Camera2 AE precapture sequence required by Qualcomm/Xiaomi HALs
     * to fire pre-flash metering and trigger the main LED flash strobe on TEMPLATE_STILL_CAPTURE.
     */
    private void runAePrecaptureSequence() {
        if (captureSession == null || previewBuilder == null || camHandler == null) {
            fireStillCaptureNow();
            return;
        }
        try {
            captureState = CAPTURE_STATE_WAITING_PRECAPTURE_START;
            precaptureStartFrames = 0;

            configureBuilder(previewBuilder, false);
            previewBuilder.set(CaptureRequest.CONTROL_AE_LOCK, false);
            previewBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START);
            captureSession.capture(previewBuilder.build(), repeatingCallback, camHandler);

            // Reset trigger back to IDLE and keep repeating stream synced with flash AE mode
            previewBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
            captureSession.setRepeatingRequest(previewBuilder.build(), repeatingCallback, camHandler);

            camHandler.removeCallbacks(precaptureTimeoutRunnable);
            camHandler.postDelayed(precaptureTimeoutRunnable, 1500L);
        } catch (Exception e) {
            Log.w(TAG, "AE precapture trigger failed, firing still capture directly", e);
            captureState = CAPTURE_STATE_IDLE;
            fireStillCaptureNow();
        }
    }

    private void processPrecaptureResult(CaptureResult result) {
        if (captureState == CAPTURE_STATE_IDLE || result == null) return;
        Integer aeState = result.get(CaptureResult.CONTROL_AE_STATE);

        if (captureState == CAPTURE_STATE_WAITING_PRECAPTURE_START) {
            precaptureStartFrames++;
            if (aeState == null) {
                fireStillCaptureNow();
            } else if (aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE) {
                captureState = CAPTURE_STATE_WAITING_NON_PRECAPTURE;
            } else if (aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED) {
                // Some HALs report FLASH_REQUIRED right before or instead of PRECAPTURE
                if (precaptureStartFrames >= 4) {
                    fireStillCaptureNow();
                }
            } else if (precaptureStartFrames >= 12) {
                // Bright scene in FLASH_AUTO (no pre-flash needed) or HAL converged immediately
                fireStillCaptureNow();
            }
        } else if (captureState == CAPTURE_STATE_WAITING_NON_PRECAPTURE) {
            if (aeState == null || aeState != CaptureResult.CONTROL_AE_STATE_PRECAPTURE) {
                fireStillCaptureNow();
            }
        }
    }

    private void fireStillCaptureNow() {
        if (camHandler != null) {
            camHandler.removeCallbacks(precaptureTimeoutRunnable);
        }
        captureState = CAPTURE_STATE_IDLE;
        if (!photoMode || cameraDevice == null || captureSession == null || jpegReader == null || activeProfile == null) {
            if (callback != null) callback.onPhotoSkipped();
            return;
        }
        final int frames = framesToTake;
        framesToTake = 1;
        final boolean didFlashPrecapture = frames == 1 && activeProfile.supportsFlash
                && (flashMode == AppSettings.FLASH_ON || flashMode == AppSettings.FLASH_AUTO);
        try {
            CaptureRequest.Builder still = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            still.addTarget(jpegReader.getSurface());
            if (rawEnabled && rawReader != null) {
                still.addTarget(rawReader.getSurface());
            }
            if (frames > 1 || pendingPhotoMeta.livePhotoTicket != null && !didFlashPrecapture) {
                still.addTarget(previewSurface); // or the viewfinder and the Live Photo stand still meanwhile
            }
            configureBuilder(still, true);
            still.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);

            // Maximum ISP Photo Quality (lighter NR on Ultrawide so 8MP texture isn't smeared into watercolor)
            boolean isUw = isUltrawideProfile(activeProfile);
            setIfSupported(still, CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY,
                    CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
            if (isUw) {
                if (supports(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                        CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
                    still.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
                } else {
                    setIfSupported(still, CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                            CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
                }
            } else {
                setIfSupported(still, CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY,
                        CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
            }
            setIfSupported(still, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY,
                    CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES);
            setIfSupported(still, CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY,
                    CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES);
            setIfSupported(still, CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_HIGH_QUALITY,
                    CameraCharacteristics.SHADING_AVAILABLE_MODES);
            still.set(CaptureRequest.JPEG_ORIENTATION, pendingPhotoOrientation);
            still.set(CaptureRequest.JPEG_QUALITY, (byte) 98);

            List<CaptureRequest> requests = new ArrayList<>();
            requests.add(still.build());
            if (frames > 1) {
                // Merging removes the noise, and strong smoothing by the camera would take detail with it
                setIfSupported(still, CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST,
                        CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
                setIfSupported(still, CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                        CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
                Integer aeMode = still.get(CaptureRequest.CONTROL_AE_MODE);
                if (aeMode != null && aeMode != CameraMetadata.CONTROL_AE_MODE_OFF) {
                    still.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
                    still.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF);
                    // All frames alike
                    still.set(CaptureRequest.CONTROL_AE_LOCK, true);
                }
                if (manualWbKelvin == null) still.set(CaptureRequest.CONTROL_AWB_LOCK, true);
                requests.clear();
                requests.add(still.build());
                if (rawEnabled && rawReader != null) still.removeTarget(rawReader.getSurface());
                while (requests.size() < frames) requests.add(still.build());
                burst = new Burst(pendingPhotoMeta, frames);
                camHandler.postDelayed(burstTimeout, 4000L + frames * pendingPhotoMeta.exposureNs / 1_000_000L);
            }
            final CaptureRequest firstRequest = requests.get(0);
            captureSession.captureBurst(requests, new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {
                    if (request == firstRequest && callback != null) callback.onPhotoShutterFired();
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession session, CaptureRequest request, CaptureFailure failure) {
                    if (burst == null) return;
                    burst.expected--;
                    if (burst.frames.size() >= burst.expected) finishBurst();
                }

                @Override
                public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
                    if (request != firstRequest) return;
                    lastStillResult = result;
                    Integer isoVal = result.get(CaptureResult.SENSOR_SENSITIVITY);
                    Long expVal = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                    Float apVal = result.get(CaptureResult.LENS_APERTURE);
                    if (isoVal != null && isoVal > 0) pendingPhotoMeta.iso = isoVal;
                    if (expVal != null && expVal > 0) pendingPhotoMeta.exposureNs = expVal;
                    if (apVal != null && apVal > 0f) pendingPhotoMeta.apertureF = apVal;
                    tryWritePendingRaw();

                    // Cancel precapture & restore clean preview AE after flash capture
                    if (didFlashPrecapture && captureSession != null && previewBuilder != null) {
                        try {
                            configureBuilder(previewBuilder, false);
                            previewBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL);
                            captureSession.capture(previewBuilder.build(), null, camHandler);
                            previewBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                                    CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
                            applyRepeatingNow();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }, camHandler);
        } catch (Exception e) {
            Log.e(TAG, "fireStillCaptureNow failed", e);
            if (callback != null) callback.onCameraError("Gagal memotret: " + e.getMessage());
        }
    }

    @SuppressLint("MissingPermission")
    private void openCameraInternal(CameraProfile profile) {
        openCameraInternal(profile, false);
    }

    @SuppressLint("MissingPermission")
    private void openCameraInternal(CameraProfile profile, boolean keepStandby) {
        closeCurrentCameraInternal(keepStandby);
        if (camHandler == null || previewSurface == null || !previewSurface.isValid()) {
            swapping = false;
            return;
        }
        activeProfile = profile;
        forgetTapFocus(); // the point belonged to another lens or session
        if (pendingCloseCount > 0) {
            deferredOpenProfile = profile;
            camHandler.removeCallbacks(deferredOpenFallbackRunnable);
            camHandler.postDelayed(deferredOpenFallbackRunnable, 160L);
            return;
        }
        openCameraDeviceNow(profile);
    }

    private void handleDeviceClosed() {
        if (pendingCloseCount > 0) pendingCloseCount--;
        if (pendingCloseCount == 0 && deferredOpenProfile != null && camHandler != null) {
            camHandler.removeCallbacks(deferredOpenFallbackRunnable);
            final CameraProfile p = deferredOpenProfile;
            deferredOpenProfile = null;
            // Brief 20ms breath lets Android 17 cameraserver finish releasing HAL streams cleanly
            camHandler.postDelayed(() -> {
                if (cameraDevice == null && activeProfile == p && camHandler != null) {
                    openCameraDeviceNow(p);
                }
            }, 20L);
        }
    }

    private static boolean supportsPerFrameZoom(CameraCharacteristics cc) {
        if (cc == null) return false;
        Integer lvl = cc.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
        return lvl != null && (lvl == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL
                || lvl == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3);
    }

    @SuppressLint("MissingPermission")
    private void openCameraDeviceNow(CameraProfile profile) {
        if (camHandler == null || previewSurface == null || !previewSurface.isValid() || profile == null) {
            swapping = false;
            return;
        }
        try {
            activeChars = cameraManager.getCameraCharacteristics(profile.cameraId);
            activeSupportsPerFrameZoom = supportsPerFrameZoom(activeChars);
            cameraManager.openCamera(profile.cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (camHandler == null || activeProfile != profile) {
                        pendingCloseCount++;
                        try { camera.close(); } catch (Exception ignored) { handleDeviceClosed(); }
                        return;
                    }
                    cameraDevice = camera;
                    createSessionInternal();
                }

                @Override
                public void onClosed(CameraDevice camera) {
                    handleDeviceClosed();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    try { camera.close(); } catch (Exception ignored) {}
                    if (cameraDevice == camera) {
                        cameraDevice = null;
                        if (standby != null) {
                            // Some HALs evict the first rear camera when a second one is opened.
                            Log.w(TAG, "Primary camera evicted while standby was active; falling back to single-lens");
                            closeStandbyInternal(true, "HAL memutus kamera utama saat 2 lensa aktif");
                            final CameraProfile recover = activeProfile;
                            if (recover != null && camHandler != null) {
                                camHandler.postDelayed(() -> {
                                    if (cameraDevice == null && activeProfile == recover) {
                                        openCameraInternal(recover);
                                    }
                                }, 150L);
                            }
                        }
                    }
                    swapping = false;
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    try { camera.close(); } catch (Exception ignored) {}
                    if (cameraDevice == camera) cameraDevice = null;
                    swapping = false;
                    if (callback != null) {
                        callback.onCameraError("Camera error code " + error);
                        if (error == ERROR_CAMERA_DEVICE
                                || error == ERROR_CAMERA_DISABLED
                                || error == ERROR_CAMERA_SERVICE) {
                            callback.onCameraUnusable(camera.getId());
                        }
                    }
                }
            }, camHandler);
        } catch (Exception e) {
            swapping = false;
            Log.e(TAG, "openCameraInternal failed", e);
            if (callback != null) {
                callback.onCameraError("Gagal membuka kamera " + profile.cameraId);
                if (isUnusableException(e)) callback.onCameraUnusable(profile.cameraId);
            }
        }
    }

    private static boolean isUnusableException(Exception e) {
        if (e instanceof IllegalArgumentException || e instanceof SecurityException) return true;
        if (e instanceof CameraAccessException) {
            int reason = ((CameraAccessException) e).getReason();
            return reason == CameraAccessException.CAMERA_DISABLED
                    || reason == CameraAccessException.CAMERA_ERROR;
        }
        return false;
    }

    private void createSessionInternal() {
        if (cameraDevice == null || previewSurface == null || !previewSurface.isValid() || activeProfile == null || camHandler == null) {
            swapping = false;
            return;
        }
        final CameraDevice openingDevice = cameraDevice;
        try {
            boolean wantHighSpeedSlowMo = !photoMode
                    && slowMoHighSpeedRequested
                    && !highSpeedFallbackAttempted
                    && activeProfile.supportsConstrainedHighSpeed
                    && activeProfile.bestSlowMoSize != null
                    && activeProfile.bestSlowMoFpsRange != null;
            boolean wantHighSpeed60 = !photoMode
                    && !slowMoHighSpeedRequested
                    && !want4K()
                    && targetFps == 60
                    && activeProfile.supports60Fps
                    && activeProfile.highSpeed60Required
                    && !highSpeedFallbackAttempted
                    && activeProfile.best60FpsSize != null
                    && activeProfile.best60FpsRange != null;
            activeHighSpeedSession = wantHighSpeedSlowMo || wantHighSpeed60;

            Size previewSize = activeProfile.bestVideo1080p;
            if (wantHighSpeedSlowMo) {
                previewSize = activeProfile.bestSlowMoSize;
                activeCaptureFps = activeProfile.slowMoCaptureFps;
            } else if (wantHighSpeed60) {
                previewSize = activeProfile.best60FpsSize;
                activeCaptureFps = 60;
            } else if (!photoMode && slowMoHighSpeedRequested && activeProfile.supports60Fps) {
                previewSize = activeProfile.bestVideo1080p;
                activeCaptureFps = 60;
            } else if (!photoMode && targetFps == 60 && activeProfile.supports60Fps && !want4K()) {
                previewSize = activeProfile.bestVideo1080p;
                activeCaptureFps = 60;
            } else if (!photoMode && want4K() && activeProfile.bestVideo4K != null) {
                previewSize = activeProfile.bestVideo4K;
                activeCaptureFps = (targetFps == 24 && activeProfile.supports24Fps) ? 24 : 30;
            } else if (!photoMode) {
                activeCaptureFps = (targetFps == 24 && activeProfile.supports24Fps) ? 24 : 30;
            } else {
                activeCaptureFps = 30;
                // The whole sensor like the photo, so that a Live Photo shows the same picture
                if (activeProfile.bestPhotoStream != null && !photoStreamUnsupported) {
                    previewSize = activeProfile.bestPhotoStream;
                }
            }

            activePreviewSize = previewSize;
            streamAspect = Math.min(previewSize.getWidth(), previewSize.getHeight())
                    / (float) Math.max(previewSize.getWidth(), previewSize.getHeight());
            if (callback != null) {
                callback.onCameraOpened(activeProfile, previewSize);
            }

            List<Surface> targets = new ArrayList<>();
            targets.add(previewSurface);

            if (photoMode && !activeHighSpeedSession) {
                Size jpegSize = (highRes48Mp && activeProfile.bestPhotoHighRes != null)
                        ? activeProfile.bestPhotoHighRes
                        : activeProfile.bestPhoto12Mp;
                jpegReader = ImageReader.newInstance(jpegSize.getWidth(), jpegSize.getHeight(), ImageFormat.JPEG, 4);
                jpegReader.setOnImageAvailableListener(this::handleJpegAvailable, camHandler);
                targets.add(jpegReader.getSurface());

                if (rawEnabled && !rawUnsupportedInSession
                        && activeProfile.supportsRaw && activeProfile.bestRawSize != null) {
                    rawReader = ImageReader.newInstance(
                            activeProfile.bestRawSize.getWidth(),
                            activeProfile.bestRawSize.getHeight(),
                            ImageFormat.RAW_SENSOR, 4);
                    rawReader.setOnImageAvailableListener(reader -> {
                        try {
                            Image img = reader.acquireLatestImage();
                            if (img == null) return;
                            if (pendingRawImage != null) pendingRawImage.close();
                            pendingRawImage = img;
                            tryWritePendingRaw();
                        } catch (Exception e) {
                            Log.e(TAG, "Failed reading RAW", e);
                        }
                    }, camHandler);
                    targets.add(rawReader.getSurface());
                }
            }

            int template = photoMode ? CameraDevice.TEMPLATE_PREVIEW : CameraDevice.TEMPLATE_RECORD;
            previewBuilder = openingDevice.createCaptureRequest(template);
            previewBuilder.addTarget(previewSurface);
            configureBuilder(previewBuilder, false);

            List<OutputConfiguration> outputs = new ArrayList<>();
            for (Surface s : targets) {
                outputs.add(new OutputConfiguration(s));
            }
            int sessionType = activeHighSpeedSession
                    ? SessionConfiguration.SESSION_HIGH_SPEED
                    : SessionConfiguration.SESSION_REGULAR;
            SessionConfiguration sessionConfig = new SessionConfiguration(
                    sessionType,
                    outputs,
                    cmd -> {
                        Handler h = camHandler;
                        if (h != null) h.post(cmd);
                    },
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (cameraDevice == null || session.getDevice() != cameraDevice || camHandler == null) {
                                try { session.close(); } catch (Exception ignored) {}
                                return;
                            }
                            captureSession = session;
                            applyRepeatingNow();
                            swapping = false;
                            if (queuedSwapProfile != null) {
                                CameraProfile next = queuedSwapProfile;
                                float nextZ = queuedSwapZoom;
                                queuedSwapProfile = null;
                                swapLens(next, nextZ);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            if (activeHighSpeedSession && !highSpeedFallbackAttempted) {
                                Log.w(TAG, "High-speed session configure failed on cam " + activeProfile.cameraId
                                        + ", falling back to regular session");
                                highSpeedFallbackAttempted = true;
                                activeHighSpeedSession = false;
                                createSessionInternal();
                                return;
                            }
                            if (retryWithLighterSession()) return;
                            swapping = false;
                            if (callback != null) {
                                callback.onCameraError("Gagal konfigurasi sesi kamera");
                                callback.onCameraUnusable(activeProfile.cameraId);
                            }
                        }
                    });
            openingDevice.createCaptureSession(sessionConfig);
        } catch (Exception e) {
            if (activeHighSpeedSession && !highSpeedFallbackAttempted) {
                Log.w(TAG, "High-speed session threw exception, falling back to regular", e);
                highSpeedFallbackAttempted = true;
                activeHighSpeedSession = false;
                createSessionInternal();
                return;
            }
            swapping = false;
            Log.e(TAG, "createSessionInternal failed", e);
        }
    }

    private boolean want4K() {
        return use4KPreview && !fourKUnsupportedInSession
                && activeProfile != null && activeProfile.supports4KVideo;
    }

    /** Drops the most demanding stream (RAW, then 4K) after the HAL refused a combination. */
    private boolean retryWithLighterSession() {
        if (photoMode && !photoStreamUnsupported && activeProfile.bestPhotoStream != null) {
            photoStreamUnsupported = true;
        } else if (rawReader != null) {
            rawUnsupportedInSession = true;
            rawReader.close();
            rawReader = null;
        } else if (!photoMode && want4K()) {
            fourKUnsupportedInSession = true;
        } else {
            return false;
        }
        if (jpegReader != null) {
            jpegReader.close();
            jpegReader = null;
        }
        createSessionInternal();
        return true;
    }

    private static boolean isFront(CameraProfile p) {
        return p.lensFacing == CameraCharacteristics.LENS_FACING_FRONT;
    }

    /** Width / height of the sensor as held upright in portrait. */
    private static float uprightAspect(Rect sensor) {
        return Math.min(sensor.width(), sensor.height()) / (float) Math.max(sensor.width(), sensor.height());
    }

    private boolean isMirrored(CameraProfile p) {
        return isFront(p) && frontPreviewMirrored;
    }

    private void setIfSupported(CaptureRequest.Builder builder, CaptureRequest.Key<Integer> key, int value,
                                CameraCharacteristics.Key<int[]> supported) {
        if (supports(supported, value)) builder.set(key, value);
    }

    private boolean supports(CameraCharacteristics.Key<int[]> list, int value) {
        int[] modes = activeChars != null ? activeChars.get(list) : null;
        if (modes == null) return false;
        for (int m : modes) {
            if (m == value) return true;
        }
        return false;
    }

    private boolean hasRegions(CameraCharacteristics.Key<Integer> maximum) {
        Integer max = activeChars != null ? activeChars.get(maximum) : null;
        return max != null && max > 0;
    }

    private void applyZoom(CaptureRequest.Builder b) {
        float zoom = clampZoomForProfile(activeProfile, currentZoomRatio);
        if (activeProfile.supportsZoomRatio) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            return;
        }
        Rect full = activeChars != null
                ? activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) : null;
        if (full != null) b.set(CaptureRequest.SCALER_CROP_REGION, zoomCrop(full));
    }

    private Rect zoomCrop(Rect full) {
        float zoom = clampZoomForProfile(activeProfile, currentZoomRatio);
        int w = Math.round(full.width() / zoom);
        int h = Math.round(full.height() / zoom);
        int left = full.left + (full.width() - w) / 2;
        int top = full.top + (full.height() - h) / 2;
        return new Rect(left, top, left + w, top + h);
    }

    /** The advertised AE range closest to a locked {@code fps}, or null to leave the default. */
    private Range<Integer> supportedFpsRange(int fps) {
        Range<Integer>[] ranges = activeProfile.aeFpsRanges;
        if (ranges == null) return new Range<>(fps, fps);
        Range<Integer> best = null;
        for (Range<Integer> r : ranges) {
            if (r.getUpper() == fps && (best == null || r.getLower() > best.getLower())) best = r;
        }
        return best;
    }

    private void tryWritePendingRaw() {
        if (pendingRawImage == null || lastStillResult == null || activeChars == null) return;
        Image img = pendingRawImage;
        TotalCaptureResult res = lastStillResult;
        pendingRawImage = null;
        try {
            String name = MediaStoreHelper.timestampName("RAW", "dng");
            MediaStoreHelper.PendingFile pf = MediaStoreHelper.createPendingImage(context, name, "image/x-adobe-dng");
            boolean ok = false;
            try (DngCreator dng = new DngCreator(activeChars, res)) {
                dng.setOrientation(toExifOrientation(pendingPhotoOrientation));
                dng.writeImage(new java.io.FileOutputStream(pf.pfd.getFileDescriptor()), img);
                ok = true;
            } finally {
                MediaStoreHelper.finalizePendingImage(context, pf, ok);
            }
            if (ok && callback != null) callback.onPhotoSaved(pf.uri, true);
        } catch (Exception e) {
            Log.e(TAG, "Failed saving DNG", e);
        } finally {
            img.close();
        }
    }

    private void scheduleRepeatingUpdate() {
        if (!repeatingPending && camHandler != null) {
            repeatingPending = true;
            // Pace Camera2 repeating requests cleanly (~45Hz / 22ms) for smooth ISP zoom without choking pipeline
            long minIntervalMs = 22L;
            long elapsed = android.os.SystemClock.uptimeMillis() - lastRepeatingMs;
            long delay = Math.max(0L, minIntervalMs - elapsed);
            if (delay == 0L) {
                camHandler.post(applyRepeatingRunnable);
            } else {
                camHandler.postDelayed(applyRepeatingRunnable, delay);
            }
        }
    }

    private void applyRepeatingNow() {
        if (captureSession == null || previewBuilder == null || activeProfile == null) return;
        try {
            configureBuilder(previewBuilder, false);
            if (activeHighSpeedSession && captureSession instanceof CameraConstrainedHighSpeedCaptureSession) {
                CameraConstrainedHighSpeedCaptureSession hs = (CameraConstrainedHighSpeedCaptureSession) captureSession;
                List<CaptureRequest> burst = hs.createHighSpeedRequestList(previewBuilder.build());
                hs.setRepeatingBurst(burst, repeatingCallback, camHandler);
            } else {
                captureSession.setRepeatingRequest(previewBuilder.build(), repeatingCallback, camHandler);
            }
            if (callback != null) {
                callback.onIspZoomApplied(activeProfile, clampZoomForProfile(activeProfile, currentZoomRatio));
            }
        } catch (Exception e) {
            Log.w(TAG, "setRepeatingRequest failed", e);
        }
    }

    private final CameraCaptureSession.CaptureCallback repeatingCallback = new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {
            if (!activeSupportsPerFrameZoom || session != captureSession
                    || callback == null || activeProfile == null || timestamp <= 0L) return;
            callback.onFrameIspZoomDelivered(activeProfile, timestamp, readRequestZoom(request));
        }

        @Override
        public void onCaptureProgressed(CameraCaptureSession session, CaptureRequest request, CaptureResult partialResult) {
            if (session != captureSession) return;
            processPrecaptureResult(partialResult);
        }

        @Override
        public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
            if (session != captureSession) return;
            processPrecaptureResult(result);

            Integer aeState = result.get(CaptureResult.CONTROL_AE_STATE);
            if (aeState != null) lastAeState = aeState;
            Integer isoVal = result.get(CaptureResult.SENSOR_SENSITIVITY);
            Long expVal = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            Float apVal = result.get(CaptureResult.LENS_APERTURE);
            if (isoVal != null && isoVal > 0) lastMeteredIso = isoVal;
            if (expVal != null && expVal > 0) lastMeteredExpNs = expVal;
            if (apVal != null && apVal > 0f) lastMeteredAperture = apVal;

            processTapFocus(result);
            keepFocusSteady(result);

            float deliveredZoom = readResultZoom(result);
            FrameTimingListener timing = frameTiming;
            if (timing != null && !photoMode && activeProfile != null) {
                Long readout = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW);
                timing.onFrameTiming(expVal != null && expVal > 0 ? expVal : 10_000_000L,
                        readout != null ? readout : 0L, activeProfile.equivalentFocalMm,
                        Math.max(1f, deliveredZoom));
            }

            if (callback != null && activeProfile != null) {
                Long ts = result.get(CaptureResult.SENSOR_TIMESTAMP);
                if (ts != null && ts > 0L) {
                    callback.onFrameIspZoomDelivered(activeProfile, ts, deliveredZoom);
                }
            }

            if (expectingFirstFrame) {
                expectingFirstFrame = false;
                if (callback != null && activeProfile != null) {
                    callback.onFirstFrameAfterSwap(clampZoomForProfile(activeProfile, currentZoomRatio));
                }
                scheduleOpenStandby();
            }
            if (cinematicMode && callback != null && activeChars != null && activeProfile != null) {
                dispatchFaceTracking(result);
            }
        }
    };

    private float readRequestZoom(CaptureRequest request) {
        if (request == null) return 1.0f;
        Float zr = request.get(CaptureRequest.CONTROL_ZOOM_RATIO);
        if (zr != null && zr >= 0.4f) return zr;
        if (activeChars != null) {
            Rect active = activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Rect crop = request.get(CaptureRequest.SCALER_CROP_REGION);
            if (active != null && crop != null && crop.width() > 0) {
                return Math.max(0.4f, active.width() / (float) crop.width());
            }
        }
        return 1.0f;
    }

    private float readResultZoom(TotalCaptureResult result) {
        if (result == null) return 1.0f;
        Float zr = result.get(CaptureResult.CONTROL_ZOOM_RATIO);
        if (zr != null && zr >= 0.4f) return zr;
        if (activeChars != null) {
            Rect active = activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Rect crop = result.get(CaptureResult.SCALER_CROP_REGION);
            if (active != null && crop != null && crop.width() > 0) {
                return Math.max(0.4f, active.width() / (float) crop.width());
            }
        }
        return 1.0f;
    }

    private void dispatchFaceTracking(TotalCaptureResult result) {
        Face[] faces = result.get(CaptureResult.STATISTICS_FACES);
        if (faces == null || faces.length == 0) {
            callback.onCinematicFaceDetected(false, 0.5f, 0.45f, 0.24f, 0.22f);
            return;
        }
        Rect activeRect = activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (activeRect == null || activeRect.width() <= 0 || activeRect.height() <= 0) return;

        // Pick largest face
        Face best = faces[0];
        long bestArea = 0L;
        for (Face f : faces) {
            Rect b = f.getBounds();
            if (b == null) continue;
            long area = (long) b.width() * b.height();
            if (area > bestArea) {
                bestArea = area;
                best = f;
            }
        }
        Rect fb = best.getBounds();
        if (fb == null) return;

        // Account for digital zoom crop region if active
        Rect crop = result.get(CaptureResult.SCALER_CROP_REGION);
        Rect ref = (crop != null && crop.width() > 0 && crop.height() > 0) ? crop : activeRect;

        float sx = (fb.centerX() - ref.left) / (float) ref.width();
        float sy = (fb.centerY() - ref.top) / (float) ref.height();
        float sw = fb.width() / (float) ref.width();
        float sh = fb.height() / (float) ref.height();

        float[] upright = CoordinateMapper.sensorToPreview(sx, sy,
                activeProfile.sensorOrientation, isMirrored(activeProfile));
        float sensorAspect = uprightAspect(activeRect);
        float[] stream = CoordinateMapper.fullToCrop(upright[0], upright[1], streamAspect, sensorAspect);
        float[] screen = CoordinateMapper.fullToCrop(stream[0], stream[1], viewAspect, streamAspect);
        // How much the two crops magnify, horizontally and vertically
        float scaleX = 1f / (Math.min(1f, streamAspect / sensorAspect) * Math.min(1f, viewAspect / streamAspect));
        float scaleY = 1f / (Math.min(1f, sensorAspect / streamAspect) * Math.min(1f, streamAspect / viewAspect));
        boolean swap = CoordinateMapper.swapsAxes(activeProfile.sensorOrientation);
        float screenX = Math.max(0.08f, Math.min(0.92f, screen[0]));
        float screenY = Math.max(0.08f, Math.min(0.92f, screen[1]));
        float screenW = Math.max(0.14f, Math.min(0.65f, (swap ? sh : sw) * scaleX));
        float screenH = Math.max(0.14f, Math.min(0.55f, (swap ? sw : sh) * scaleY));
        callback.onCinematicFaceDetected(true, screenX, screenY, screenW, screenH);
    }

    private void configureBuilder(CaptureRequest.Builder b, boolean isStillCapture) {
        if (activeProfile == null) return;

        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        applyZoom(b);

        // Hardware zero-CPU Face Detection for Cinematic/Portrait bokeh tracking (disabled on constrained high-speed)
        if (cinematicMode && !activeHighSpeedSession && activeChars != null) {
            int[] fdModes = activeChars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES);
            int bestFd = CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF;
            if (fdModes != null) {
                for (int m : fdModes) {
                    if (m == CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE) {
                        bestFd = m;
                        break;
                    } else if (m == CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL) {
                        bestFd = m;
                    }
                }
            }
            b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, bestFd);
        } else {
            b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF);
        }

        // Locked FPS in video / high-speed slow-motion / 1080p 60fps mode
        if (!photoMode) {
            Range<Integer> fpsRange;
            if (activeHighSpeedSession) {
                if (slowMoHighSpeedRequested && activeProfile.bestSlowMoFpsRange != null) {
                    fpsRange = activeProfile.bestSlowMoFpsRange;
                } else if (activeProfile.best60FpsRange != null) {
                    fpsRange = activeProfile.best60FpsRange;
                } else {
                    fpsRange = new Range<>(60, 60);
                }
            } else if ((slowMoHighSpeedRequested || (targetFps == 60 && !want4K())) && activeProfile.supports60Fps) {
                fpsRange = (activeProfile.best60FpsRange != null)
                        ? activeProfile.best60FpsRange
                        : new Range<>(60, 60);
            } else if (targetFps == 24 && activeProfile.supports24Fps) {
                fpsRange = supportedFpsRange(24);
            } else {
                fpsRange = supportedFpsRange(30);
            }
            if (fpsRange != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
        }

        // Hardware EIS (if ROM exposes it — disabled on constrained high-speed sessions per Camera2 spec)
        if (!photoMode && !activeHighSpeedSession && hwEisRequested && activeProfile.supportsHardwareEis) {
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
        } else {
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        }

        // A moving lens would undo what the gyroscope correction expects
        boolean lensShift = photoMode || !gyroEis;
        setIfSupported(b, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, lensShift
                        ? CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                        : CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF,
                CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);

        // Semi-Pro Exposure (Manual ISO/Shutter OR Auto AE with EV compensation & Photo Flash)
        boolean useManualExposure = !activeHighSpeedSession
                && (manualIso != null || manualShutterNs != null)
                && activeProfile.supportsManualSensor;
        if (useManualExposure) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            int iso = manualIso != null ? manualIso : 200;
            iso = Math.max(activeProfile.isoRange.getLower(), Math.min(activeProfile.isoRange.getUpper(), iso));
            int effFps = Math.max(24, activeCaptureFps);
            long expNs = manualShutterNs != null ? manualShutterNs : (1_000_000_000L / (effFps * 2));
            expNs = Math.max(activeProfile.exposureTimeRangeNs.getLower(), Math.min(activeProfile.exposureTimeRangeNs.getUpper(), expNs));
            // In video mode cap shutter to frame duration so FPS stays locked!
            if (!photoMode) {
                long maxVideoExp = 1_000_000_000L / effFps;
                expNs = Math.min(expNs, maxVideoExp);
            }
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs);
            if (!photoMode && activeProfile.supportsFlash) {
                b.set(CaptureRequest.FLASH_MODE, torchOn ? CameraMetadata.FLASH_MODE_TORCH : CameraMetadata.FLASH_MODE_OFF);
            } else if (photoMode && isStillCapture && activeProfile.supportsFlash && flashMode == AppSettings.FLASH_ON) {
                b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_SINGLE);
            } else {
                b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF);
            }
        } else {
            int aeMode = CameraMetadata.CONTROL_AE_MODE_ON;
            // Apply flash AE mode on BOTH preview repeating & still capture (required by Qualcomm/MIUI Camera2 HAL!)
            if (photoMode && activeProfile.supportsFlash) {
                if (flashMode == AppSettings.FLASH_ON) aeMode = CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH;
                else if (flashMode == AppSettings.FLASH_AUTO) aeMode = CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH;
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, aeMode);
            int targetEv = evIndex + computeAutoHdrEvStep(activeProfile);
            int clampedEv = Math.max(activeProfile.evRange.getLower(), Math.min(activeProfile.evRange.getUpper(), targetEv));
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv);
            boolean aeLockForReq = (isStillCapture && aeMode != CameraMetadata.CONTROL_AE_MODE_ON) ? false : aeAfLocked;
            b.set(CaptureRequest.CONTROL_AE_LOCK, aeLockForReq);

            if (!photoMode && activeProfile.supportsFlash) {
                b.set(CaptureRequest.FLASH_MODE, torchOn ? CameraMetadata.FLASH_MODE_TORCH : CameraMetadata.FLASH_MODE_OFF);
            } else if (aeMode == CameraMetadata.CONTROL_AE_MODE_ON) {
                b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF);
            }
        }

        // High-quality ISP local tone curve on preview/video for smoother highlight roll-off
        if (!activeHighSpeedSession) {
            setIfSupported(b, CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY,
                    CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES);
        }

        // Semi-Pro White Balance Kelvin
        if (manualWbKelvin != null) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF);
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX);
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinToRggb(manualWbKelvin));
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO);
            b.set(CaptureRequest.CONTROL_AWB_LOCK, aeAfLocked);
        }

        // Focus (Manual Focus diopters OR Continuous AF)
        if (manualFocusDiopters != null && activeProfile.minFocusDistance > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            float d = Math.max(0f, Math.min(activeProfile.minFocusDistance, manualFocusDiopters));
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, d);
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, wantedAfMode());
        }
        // Set even without a tap, or the builder would keep the last point forever
        MeteringRectangle[] regions = focusRegions != null ? focusRegions : WHOLE_PICTURE;
        if (hasRegions(CameraCharacteristics.CONTROL_MAX_REGIONS_AF)) b.set(CaptureRequest.CONTROL_AF_REGIONS,
                focusRegions == null && changeRegions != null ? changeRegions : regions);
        if (hasRegions(CameraCharacteristics.CONTROL_MAX_REGIONS_AE)) b.set(CaptureRequest.CONTROL_AE_REGIONS, regions);

        // Ultrawide preview/video: keep ISP denoising light so 8MP fine detail isn't overly smoothed
        if (!isStillCapture && isUltrawideProfile(activeProfile)) {
            setIfSupported(b, CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST,
                    CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
            if (supports(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
            } else {
                setIfSupported(b, CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                        CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
            }
        }
    }

    private static boolean isUltrawideProfile(CameraProfile p) {
        return p != null && p.lensFacing != CameraCharacteristics.LENS_FACING_FRONT
                && p.equivalentFocalMm > 0f && p.equivalentFocalMm < 20f;
    }

    private void handleJpegAvailable(ImageReader reader) {
        Image img = null;
        try {
            img = reader.acquireNextImage(); // every frame of a burst counts
            if (img == null) return;
            if (reader != jpegReader) return; // ignore standby or stale reader
            ByteBuffer buf = img.getPlanes()[0].getBuffer();
            byte[] bytes = new byte[buf.remaining()];
            buf.get(bytes);
            if (series != null) {
                addSeriesShot(bytes, img.getTimestamp());
                return;
            }
            if (burst != null) {
                addBurstFrame(bytes, img.getTimestamp());
                return;
            }
            if (lateFrames > 0 && android.os.SystemClock.uptimeMillis() < lateUntilMs) {
                lateFrames--;
                return;
            }
            final PhotoPostProcessor.PhotoMeta metaCopy = pendingPhotoMeta != null
                    ? pendingPhotoMeta.copy()
                    : new PhotoPostProcessor.PhotoMeta();
            metaCopy.takenNs = new long[]{img.getTimestamp()};
            develop(Collections.singletonList(bytes), metaCopy, null);
        } catch (Exception e) {
            Log.e(TAG, "Failed reading JPEG", e);
        } finally {
            if (img != null) img.close();
        }
    }

    // ==================== Concurrent Dual-Lens Standby Engine ====================

    private void scheduleOpenStandby() {
        if (camHandler == null) return;
        camHandler.removeCallbacks(openStandbyRunnable);
        if (companionProfile == null || dualLensRejectedByHal || standby != null) return;
        // Brief 120ms grace period so primary lens settles first with zero startup contention
        camHandler.postDelayed(openStandbyRunnable, 120L);
    }

    @SuppressLint("MissingPermission")
    private void openStandbyInternal() {
        if (camHandler == null || companionProfile == null || dualLensRejectedByHal) return;
        if (standby != null || cameraDevice == null || captureSession == null || activeProfile == null) return;
        if (companionProfile.cameraId.equals(activeProfile.cameraId)) return;
        if (activeHighSpeedSession || rawEnabled || highRes48Mp) return;

        int standbySlotIdx = 1 - activeGlSlot;
        Surface secSurface = glSurfaces[standbySlotIdx];
        if (secSurface == null || !secSurface.isValid()) return;

        final StandbySlot slot = new StandbySlot();
        slot.profile = companionProfile;
        slot.glSlot = standbySlotIdx;
        slot.surface = secSurface;
        slot.opening = true;
        standby = slot;

        try {
            slot.chars = cameraManager.getCameraCharacteristics(slot.profile.cameraId);
            Log.i(TAG, "Opening concurrent standby camera " + slot.profile.cameraId
                    + " on GL slot " + slot.glSlot + " alongside " + activeProfile.cameraId);
            cameraManager.openCamera(slot.profile.cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (standby != slot || camHandler == null) {
                        pendingCloseCount++;
                        try { camera.close(); } catch (Exception ignored) { handleDeviceClosed(); }
                        return;
                    }
                    slot.device = camera;
                    boolean downscale = isFront(slot.profile)
                            || ((use4KPreview || targetFps > 30) && !slot.profile.supports4KVideo && !slot.profile.supports60Fps);
                    createStandbySessionInternal(slot, photoMode, downscale);
                }

                @Override
                public void onClosed(CameraDevice camera) {
                    handleDeviceClosed();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    try { camera.close(); } catch (Exception ignored) {}
                    if (standby == slot) {
                        // A transient eviction while hot-swapping rear lenses should auto-reopen Front once settled
                        closeStandbyInternal(!swapping, swapping ? null : "Kamera kedua diputus oleh HAL");
                    }
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    try { camera.close(); } catch (Exception ignored) {}
                    if (standby == slot) {
                        closeStandbyInternal(!swapping, swapping ? null : "HAL menolak 2 lensa bersamaan (code " + error + ")");
                    }
                }
            }, camHandler);
        } catch (Exception e) {
            Log.w(TAG, "Concurrent standby open failed for cam " + slot.profile.cameraId + ": " + e.getMessage());
            closeStandbyInternal(true, "HAL menolak 2 lensa bersamaan");
        }
    }

    private void createStandbySessionInternal(StandbySlot slot, boolean attachJpeg, boolean downscalePreview) {
        if (standby != slot || slot.device == null || slot.surface == null || !slot.surface.isValid() || camHandler == null) {
            return;
        }
        try {
            if (slot.jpegReader != null) {
                try { slot.jpegReader.close(); } catch (Exception ignored) {}
                slot.jpegReader = null;
            }
            boolean wantStandby4K = !photoMode && use4KPreview && !downscalePreview
                    && slot.profile.supports4KVideo && slot.profile.bestVideo4K != null;
            Size previewSize = wantStandby4K
                    ? slot.profile.bestVideo4K
                    : pickStandbyPreviewSize(slot.profile, slot.chars, photoMode, downscalePreview);
            slot.previewSize = previewSize;
            if (callback != null) {
                callback.onSecondaryCameraOpened(slot.profile, previewSize, slot.glSlot);
            }

            List<Surface> targets = new ArrayList<>();
            targets.add(slot.surface);
            if (attachJpeg && photoMode && slot.profile.bestPhoto12Mp != null) {
                Size jpegSize = slot.profile.bestPhoto12Mp;
                slot.jpegReader = ImageReader.newInstance(jpegSize.getWidth(), jpegSize.getHeight(), ImageFormat.JPEG, 2);
                slot.jpegReader.setOnImageAvailableListener(this::handleJpegAvailable, camHandler);
                targets.add(slot.jpegReader.getSurface());
            }

            int template = photoMode ? CameraDevice.TEMPLATE_PREVIEW : CameraDevice.TEMPLATE_RECORD;
            slot.builder = slot.device.createCaptureRequest(template);
            slot.builder.addTarget(slot.surface);
            configureStandbyBuilder(slot);

            List<OutputConfiguration> outputs = new ArrayList<>();
            for (Surface s : targets) outputs.add(new OutputConfiguration(s));

            SessionConfiguration cfg = new SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    cmd -> {
                        Handler h = camHandler;
                        if (h != null) h.post(cmd);
                    },
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (standby != slot || slot.device == null || session.getDevice() != slot.device || camHandler == null) {
                                try { session.close(); } catch (Exception ignored) {}
                                return;
                            }
                            slot.session = session;
                            try {
                                session.setRepeatingRequest(slot.builder.build(), new CameraCaptureSession.CaptureCallback() {
                                    @Override
                                    public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult res) {
                                        if (standby == slot && !slot.ready) {
                                            slot.opening = false;
                                            slot.ready = true;
                                            standbyReadyCameraId = slot.profile.cameraId;
                                            standbyReadyGlSlot = slot.glSlot;
                                            Log.i(TAG, "Concurrent standby camera " + slot.profile.cameraId
                                                    + " READY on slot " + slot.glSlot + " (" + previewSize + ")");
                                            if (callback != null) {
                                                callback.onDualLensStateChanged(true, slot.profile.cameraId, null);
                                            }
                                        }
                                    }
                                }, camHandler);
                            } catch (Exception e) {
                                Log.w(TAG, "Standby repeating request failed", e);
                                closeStandbyInternal(true, "Streaming kamera kedua gagal");
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            if (standby != slot) return;
                            if (attachJpeg) {
                                Log.w(TAG, "Standby JPEG+preview failed on cam " + slot.profile.cameraId + ", retrying preview-only");
                                createStandbySessionInternal(slot, false, downscalePreview);
                            } else if (!downscalePreview && !wantStandby4K) {
                                Log.w(TAG, "Standby full preview failed on cam " + slot.profile.cameraId + ", retrying lighter size");
                                createStandbySessionInternal(slot, false, true);
                            } else {
                                closeStandbyInternal(true, "HAL menolak konfigurasi dual-lensa");
                            }
                        }
                    });
            slot.device.createCaptureSession(cfg);
        } catch (Exception e) {
            Log.w(TAG, "createStandbySessionInternal failed", e);
            closeStandbyInternal(true, "Konfigurasi dual-lensa gagal");
        }
    }

    private void configureStandbyBuilder(StandbySlot slot) {
        CaptureRequest.Builder b = slot.builder;
        if (b == null || slot.profile == null) return;
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
        if (!isFront(slot.profile)) {
            int standbyEv = computeAutoHdrEvStep(slot.profile);
            int clampedEv = Math.max(slot.profile.evRange.getLower(),
                    Math.min(slot.profile.evRange.getUpper(), standbyEv));
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv);
        }
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO);
        if (slot.profile.minFocusDistance > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, photoMode
                    ? CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    : CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
        }
        b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF);
        if (slot.chars != null) {
            Range<Float> zr = slot.chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            if (zr != null) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, Math.max(zr.getLower(), Math.min(zr.getUpper(), 1.0f)));
            } else {
                Rect active = slot.chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                if (active != null) b.set(CaptureRequest.SCALER_CROP_REGION, active);
            }
            if (!photoMode) {
                if (!use4KPreview && targetFps == 60 && slot.profile.supports60Fps) {
                    Range<Integer> r60 = slot.profile.best60FpsRange != null
                            ? slot.profile.best60FpsRange : new Range<>(60, 60);
                    b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r60);
                } else {
                    int wantFps = (targetFps == 24 && slot.profile.supports24Fps) ? 24 : 30;
                    Range<Integer>[] ranges = slot.chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                    if (ranges != null) {
                        Range<Integer> best = null;
                        for (Range<Integer> r : ranges) {
                            if (r.getUpper() == wantFps && (best == null || r.getLower() > best.getLower())) {
                                best = r;
                            }
                        }
                        if (best != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best);
                    }
                }
            }
        }
    }

    private static Size pickStandbyPreviewSize(CameraProfile p, CameraCharacteristics cc,
                                               boolean isPhoto, boolean downscale) {
        Size fallback = isPhoto
                ? (p.bestPhotoStream != null ? p.bestPhotoStream : p.bestVideo1080p)
                : p.bestVideo1080p;
        if (!downscale || cc == null) return fallback;
        StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return fallback;
        Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
        if (sizes == null || sizes.length == 0) return fallback;
        float targetAspect = isPhoto ? (4f / 3f) : (16f / 9f);
        int maxW = isPhoto ? 1280 : 1280;
        Size best = null;
        long bestArea = 0L;
        for (Size s : sizes) {
            int w = Math.max(s.getWidth(), s.getHeight());
            int h = Math.min(s.getWidth(), s.getHeight());
            if (w > maxW || w < 640) continue;
            float asp = w / (float) Math.max(1, h);
            if (Math.abs(asp - targetAspect) > 0.12f) continue;
            long area = (long) w * h;
            if (area > bestArea) {
                bestArea = area;
                best = s;
            }
        }
        return best != null ? best : fallback;
    }

    /** Promotes the already-streaming standby camera to active in <1ms, keeping the old camera warm. */
    private void promoteStandbyInternal(float initialZoom) {
        StandbySlot incoming = standby;
        if (incoming == null || !incoming.ready || incoming.device == null || incoming.session == null) return;

        // Demote current active camera into the new standby slot (stays open & streaming!)
        StandbySlot outgoing = new StandbySlot();
        outgoing.profile = activeProfile;
        outgoing.chars = activeChars;
        outgoing.device = cameraDevice;
        outgoing.session = captureSession;
        outgoing.builder = previewBuilder;
        outgoing.jpegReader = jpegReader;
        outgoing.surface = previewSurface;
        outgoing.previewSize = activePreviewSize;
        outgoing.glSlot = activeGlSlot;
        outgoing.opening = false;
        outgoing.ready = (outgoing.device != null && outgoing.session != null && outgoing.profile != null);

        // Promote incoming standby to active
        activeProfile = incoming.profile;
        activeChars = incoming.chars;
        activeSupportsPerFrameZoom = supportsPerFrameZoom(activeChars);
        cameraDevice = incoming.device;
        captureSession = incoming.session;
        previewBuilder = incoming.builder;
        jpegReader = incoming.jpegReader;
        previewSurface = incoming.surface;
        activePreviewSize = incoming.previewSize;
        activeGlSlot = incoming.glSlot;
        if (activePreviewSize != null) {
            streamAspect = Math.min(activePreviewSize.getWidth(), activePreviewSize.getHeight())
                    / (float) Math.max(activePreviewSize.getWidth(), activePreviewSize.getHeight());
        }

        // Install demoted lens as the new standby so swapping back is also 0ms!
        if (outgoing.ready) {
            standby = outgoing;
            companionProfile = outgoing.profile;
            standbyReadyCameraId = outgoing.profile.cameraId;
            standbyReadyGlSlot = outgoing.glSlot;
            try {
                configureStandbyBuilder(outgoing);
                outgoing.session.setRepeatingRequest(outgoing.builder.build(), null, camHandler);
            } catch (Exception e) {
                Log.w(TAG, "Failed keeping demoted lens in standby", e);
                closeStandbyInternal(false, null);
            }
        } else {
            standby = null;
            standbyReadyCameraId = null;
            standbyReadyGlSlot = -1;
        }

        forgetTapFocus();
        currentZoomRatio = clampZoomForProfile(activeProfile, initialZoom);
        expectingFirstFrame = false;
        if (previewBuilder != null) {
            configureBuilder(previewBuilder, false);
        }
        applyRepeatingNow();

        Log.i(TAG, "Instant dual-lens swap -> cam " + activeProfile.cameraId + " (GL slot " + activeGlSlot + ")");
        if (callback != null) {
            callback.onInstantSwapCompleted(activeProfile, activeGlSlot, activePreviewSize,
                    clampZoomForProfile(activeProfile, currentZoomRatio));
        }

        // If HAL rejected dual JPEG earlier, silently upgrade this now-active photo session for still capture
        if (photoMode && jpegReader == null && cameraDevice != null) {
            Log.i(TAG, "Upgrading promoted preview-only photo lens " + activeProfile.cameraId + " to attach JPEG");
            closeStandbyInternal(false, null);
            createSessionInternal();
        }
    }

    private void closeStandbyInternal(boolean markRejected, String reason) {
        if (camHandler != null) {
            camHandler.removeCallbacks(openStandbyRunnable);
        }
        boolean wasReady = (standbyReadyCameraId != null);
        standbyReadyCameraId = null;
        standbyReadyGlSlot = -1;
        if (markRejected) {
            dualLensRejectedByHal = true;
        }
        StandbySlot s = standby;
        standby = null;
        if (s != null) {
            if (s.session != null) {
                try { s.session.stopRepeating(); } catch (Exception ignored) {}
                try { s.session.close(); } catch (Exception ignored) {}
            }
            if (s.device != null) {
                pendingCloseCount++;
                try { s.device.close(); } catch (Exception ignored) { handleDeviceClosed(); }
            }
            try { if (s.jpegReader != null) s.jpegReader.close(); } catch (Exception ignored) {}
        }
        if ((wasReady || markRejected) && callback != null) {
            boolean heavyMode = !photoMode && (use4KPreview || targetFps > 30);
            callback.onDualLensStateChanged(false, null, heavyMode ? null : reason);
        }
    }

    private void closeCurrentCameraInternal() {
        closeCurrentCameraInternal(false);
    }

    private void closeCurrentCameraInternal(boolean keepStandby) {
        if (!keepStandby) {
            closeStandbyInternal(false, null);
        }
        finishBurst(); // no more frames will come
        endSeries();
        lateFrames = 0;
        repeatingPending = false;
        deferredOpenProfile = null;
        if (camHandler != null) {
            camHandler.removeCallbacks(precaptureTimeoutRunnable);
            camHandler.removeCallbacks(applyRepeatingRunnable);
            camHandler.removeCallbacks(deferredOpenFallbackRunnable);
        }
        captureState = CAPTURE_STATE_IDLE;
        try {
            if (captureSession != null) {
                try { captureSession.stopRepeating(); } catch (Exception ignored) {}
                try { captureSession.abortCaptures(); } catch (Exception ignored) {}
                captureSession.close();
                captureSession = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (cameraDevice != null) {
                CameraDevice d = cameraDevice;
                cameraDevice = null;
                pendingCloseCount++;
                try { d.close(); } catch (Exception ignored) { handleDeviceClosed(); }
            }
        } catch (Exception ignored) {
        }
        try {
            if (jpegReader != null) {
                jpegReader.close();
                jpegReader = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (rawReader != null) {
                rawReader.close();
                rawReader = null;
            }
        } catch (Exception ignored) {
        }
        if (pendingRawImage != null) {
            pendingRawImage.close();
            pendingRawImage = null;
        }
        previewBuilder = null;
        activeHighSpeedSession = false;
    }

    private static float clampZoomForProfile(CameraProfile p, float z) {
        return Math.max(p.minZoomRatio, Math.min(p.maxZoomRatio, z));
    }

    private static RggbChannelVector kelvinToRggb(int kelvin) {
        float temp = Math.max(2000, Math.min(8000, kelvin)) / 100f;
        float red, green, blue;
        if (temp <= 66f) {
            red = 255f;
            green = (float) (99.4708025861 * Math.log(temp) - 161.1195681661);
            blue = temp <= 19f ? 0f : (float) (138.5177312231 * Math.log(temp - 10f) - 305.0447927307);
        } else {
            red = (float) (329.698727446 * Math.pow(temp - 60f, -0.1332047592));
            green = (float) (288.1221695283 * Math.pow(temp - 60f, -0.0755148492));
            blue = 255f;
        }
        red = Math.max(30f, Math.min(255f, red)) / 255f;
        green = Math.max(30f, Math.min(255f, green)) / 255f;
        blue = Math.max(30f, Math.min(255f, blue)) / 255f;
        // Invert tint for WB correction gains normalized to green=1.0
        float rGain = Math.max(0.8f, Math.min(3.5f, green / red * 1.45f));
        float bGain = Math.max(0.8f, Math.min(3.5f, green / blue * 1.45f));
        return new RggbChannelVector(rGain, 1.0f, 1.0f, bGain);
    }

    private static int toExifOrientation(int deg) {
        switch (deg % 360) {
            case 90: return 6;
            case 180: return 3;
            case 270: return 8;
            default: return 1;
        }
    }
}
