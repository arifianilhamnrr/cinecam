package id.ginkgo.cinezoom;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import id.ginkgo.cinezoom.camera.CameraController;
import id.ginkgo.cinezoom.camera.LensDiscovery;
import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.gl.GyroStabilizer;
import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.media.LivePhotoBuffer;
import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.media.VideoRecorder;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.MediaItem;
import id.ginkgo.cinezoom.ui.FocusOverlayView;
import id.ginkgo.cinezoom.ui.GridOverlayView;
import id.ginkgo.cinezoom.ui.LiquidGlassDrawable;
import id.ginkgo.cinezoom.ui.LutDrawerView;
import id.ginkgo.cinezoom.ui.ModeSwitcherView;
import id.ginkgo.cinezoom.ui.ProDrawerView;
import id.ginkgo.cinezoom.ui.ProRulerSliderView;
import id.ginkgo.cinezoom.ui.SettingsGlassSheet;
import id.ginkgo.cinezoom.ui.ZoomWheelView;
import id.ginkgo.cinezoom.zoom.SmoothZoomController;

public class MainActivity extends Activity implements CameraController.Callback, SmoothZoomController.Listener {
    private static final int REQ_PERMS = 101;
    private static final int REQ_IMPORT_LUT = 202;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService lutExecutor = Executors.newSingleThreadExecutor();
    private AppSettings settings;
    private LutManager lutManager;
    private volatile byte[] activeComposedLutRgba = null;
    private LensDiscovery.DeviceCameraSet cameraSet;
    private GyroStabilizer gyroStabilizer;
    private GlVideoEngine glEngine;
    private CameraController cameraController;
    private SmoothZoomController zoomController;
    private VideoRecorder videoRecorder;
    private LivePhotoBuffer livePhotoBuffer;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private GridOverlayView gridOverlay;
    private FocusOverlayView focusOverlay;
    private View shutterFlashOverlay;
    private TextView timerCountdownView;
    private LinearLayout topArea;
    private LinearLayout bottomContainer;
    private ZoomWheelView zoomWheel;
    private ProDrawerView proDrawer;
    private LutDrawerView lutDrawer;
    private ModeSwitcherView modeSwitcher;
    private SettingsGlassSheet settingsSheet;

    // iOS 27 Top Bar (Single Clean Row: Format Pill | Active REC Only | Individual Circular Glass Buttons)
    private TextView formatPill;
    private LinearLayout topRightRow;
    private LinearLayout quickPopover;
    private LinearLayout aperturePill;
    private TextView aperturePillText;
    private LinearLayout apertureDrawer;
    private TextView apertureDrawerLabel;
    private SeekBar apertureSeekBar;
    private TextView rackFocusBadge;
    private TextView bokehHintBadge;
    private TextView badgeRecTimer, badgeAeAfLock, badgeLiveCapturing;
    private ImageView btnLivePhoto;
    private TextView btnLut;
    private ImageView btnFlash;
    private ImageView btnSettings;
    private TextView popRes1080, popRes4K, popFps24, popFps30, popFps60, popStabOff, popStabGyro, popStabEis, popSpeedNorm, popSpeedCine;

    private final Runnable hideLiveBadgeRunnable = () -> {
        if (badgeLiveCapturing != null) {
            badgeLiveCapturing.animate().alpha(0f).setDuration(180).withEndAction(() -> {
                badgeLiveCapturing.setVisibility(View.GONE);
                badgeLiveCapturing.setAlpha(1f);
            }).start();
        }
    };

    // iOS 27 6-Dot Controls Popover (Uniform Circular Icon Buttons + Style Bar + Contextual Slider/Speed)
    private LinearLayout controlsPopover;
    private ImageView ctrlFlashIcon, ctrlTimerIcon, ctrlGridIcon, ctrlLevelIcon, ctrlProIcon;
    private TextView ctrlAspectCircle;
    private TextView ctrlFlashLbl, ctrlTimerLbl, ctrlAspectLbl, ctrlGridLbl, ctrlLevelLbl, ctrlProLbl;
    private FrameLayout ctrlFlashWrap, ctrlTimerWrap, ctrlAspectWrap, ctrlGridWrap, ctrlLevelWrap, ctrlProWrap;
    private TextView[] styleLabels = new TextView[5];
    private View[] styleDots = new View[5];
    private LinearLayout ctrlContextRow;

    // Bottom Capture Row (Thumbnail | Large Shutter | 6-Dot Controls | Flip Camera)
    private ImageView thumbBtn;
    private FrameLayout shutterBtn;
    private View shutterInner;
    private ImageView btnControlsDots;
    private ImageView flipBtn;

    private int activeMode = ModeSwitcherView.MODE_VIDEO;
    private boolean isPhotoMode = false;
    private boolean isCinematicMode = false;
    private boolean isPortraitMode = false;
    private boolean isSlowMoMode = false;
    private boolean isTimeLapseMode = false;
    private boolean isMacroMode = false;
    private boolean cinematicManualSubject = false;
    private boolean apertureDrawerVisible = false;
    private boolean controlsPopoverVisible = false;
    private float lastSubjX = 0.5f, lastSubjY = 0.45f, lastSubjW = 0.28f, lastSubjH = 0.24f;
    private boolean lastSubjIsFace = false;
    private boolean isFrontCamera = false;
    private boolean activeLensIsUltrawide = false;
    private boolean isRecording = false;
    private boolean proVisible = false;
    private boolean lutDrawerVisible = false;
    private boolean popoverVisible = false;
    private boolean cameraSurfaceReady = false;

    // Photo countdown timer state
    private int timerRemainingSec = 0;
    private final Runnable timerCountdownTick = new Runnable() {
        @Override
        public void run() {
            if (timerRemainingSec <= 0) {
                timerCountdownView.setVisibility(View.GONE);
                capturePhotoNow();
                return;
            }
            timerCountdownView.setText(String.valueOf(timerRemainingSec));
            timerCountdownView.setVisibility(View.VISIBLE);
            timerCountdownView.setScaleX(1.25f);
            timerCountdownView.setScaleY(1.25f);
            timerCountdownView.setAlpha(1f);
            timerCountdownView.animate().scaleX(1f).scaleY(1f).setDuration(240).start();
            timerCountdownView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            timerRemainingSec--;
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private long recStartUptimeMs = 0L;
    private int deviceRotationDeg = 0;
    private OrientationEventListener orientationListener;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private boolean draggingEv = false;
    private float evDragStartY = 0f;
    private float evDragStartX = 0f;
    private float uiRotCurrent = 0f;
    private int evDragStartIndex = 0;

    private final Runnable recTimerTick = new Runnable() {
        @Override
        public void run() {
            if (!isRecording) return;
            long sec = (SystemClock.uptimeMillis() - recStartUptimeMs) / 1000L;
            String prefix = isTimeLapseMode ? "LAPSE " : (isSlowMoMode ? "SLO-MO " : "REC  ");
            badgeRecTimer.setText(String.format(Locale.US, "%s%02d:%02d", prefix, sec / 60, sec % 60));
            mainHandler.postDelayed(this, 250);
        }
    };

    private final Runnable levelerTick = new Runnable() {
        @Override
        public void run() {
            if (gyroStabilizer != null && gridOverlay != null) {
                gridOverlay.setHorizonDegrees(gyroStabilizer.getHorizonDegrees());
            }
            mainHandler.postDelayed(this, 40);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashLogger();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        settings = new AppSettings(this);
        lutManager = new LutManager(this);
        gyroStabilizer = new GyroStabilizer(this);
        zoomController = new SmoothZoomController(this);
        videoRecorder = new VideoRecorder(this);
        livePhotoBuffer = new LivePhotoBuffer(this);

        buildUi();
        if (lutDrawer != null) {
            lutDrawer.setState(lutManager.getAllLuts(),
                    settings.getLut1Id(), settings.getLut1Intensity(),
                    settings.getLut2Id(), settings.getLut2Intensity());
        }
        applyCurrentLutStack();
        setupGestures();
        setupOrientationListener();

        if (settings.isRememberLastModeEnabled()) {
            int saved = settings.getLastCameraMode();
            if (saved >= 0 && saved < ModeSwitcherView.MODE_COUNT && saved != activeMode) {
                restoringMode = true;
                try {
                    modeSwitcher.setMode(saved, false);
                    applyModeSwitch(saved);
                } finally {
                    restoringMode = false;
                }
            }
        }

        if (hasRequiredPermissions()) {
            initCameraPipeline();
        } else {
            requestRequiredPermissions();
        }
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                File dir = getExternalFilesDir(null);
                if (dir != null) {
                    File f = new File(dir, "last_crash.txt");
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write(("v" + getAppVersionName() + " [" + t.getName() + "]\n" + sw).getBytes(StandardCharsets.UTF_8));
                    }
                }
            } catch (Exception ignored) {
            }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (orientationListener != null && orientationListener.canDetectOrientation()) {
            orientationListener.enable();
        }
        gyroStabilizer.start();
        mainHandler.post(levelerTick);
        refreshGalleryThumbnail();

        if (hasRequiredPermissions()) {
            if (glEngine == null) {
                initCameraPipeline();
            } else if (cameraSurfaceReady) {
                reopenActiveCamera();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        cancelPhotoTimer();
        endFrontScreenFlash();
        mainHandler.removeCallbacks(hideLiveBadgeRunnable);
        if (badgeLiveCapturing != null) badgeLiveCapturing.setVisibility(View.GONE);
        if (isRecording) {
            stopRecordingSync();
        }
        stopLivePhotoBufferSync();
        zoomController.stop();
        mainHandler.removeCallbacks(levelerTick);
        mainHandler.removeCallbacks(recTimerTick);
        if (orientationListener != null) {
            orientationListener.disable();
        }
        gyroStabilizer.stop();
        if (cameraController != null) {
            cameraController.stop();
            cameraController = null;
        }
        if (glEngine != null) {
            glEngine.release();
            glEngine = null;
            cameraSurfaceReady = false;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        lutExecutor.shutdownNow();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
                && settings != null && settings.isVolumeShutterEnabled()
                && (settingsSheet == null || settingsSheet.getVisibility() != View.VISIBLE)) {
            if (event.getRepeatCount() == 0) {
                onShutterPressed();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void initCameraPipeline() {
        cameraSet = LensDiscovery.discover(this);
        if (cameraSet.mainBack == null) {
            Toast.makeText(this, "Tidak ada kamera belakang yang terdeteksi", Toast.LENGTH_LONG).show();
            return;
        }

        if (settings.getStabilizationMode() == AppSettings.STAB_HW_EIS && !cameraSet.mainBack.supportsHardwareEis) {
            settings.setStabilizationMode(gyroStabilizer.hasGyroscope() ? AppSettings.STAB_GYRO_EIS : AppSettings.STAB_OFF);
        }

        zoomController.configure(cameraSet.hasUltrawide(), cameraSet.ultrawideZoomLabel, cameraSet.mainBack.maxZoomRatio);
        zoomController.setZoomSpeedMode(settings.getZoomSpeed());
        zoomWheel.configure(cameraSet.hasUltrawide(), cameraSet.ultrawideZoomLabel, cameraSet.mainBack.maxZoomRatio);
        proDrawer.configureFromProfile(cameraSet.mainBack);
        updateTopBarLabels();

        cameraController = new CameraController(this, this);
        cameraController.start();

        glEngine = new GlVideoEngine(gyroStabilizer);
        glEngine.setFrontPreviewMirror(settings.isMirrorFrontPhotoEnabled());
        glEngine.setFallbackFaceListener((hasFace, normX, normY, normW, normH) -> {
            if (!isCinematicMode && !isPortraitMode) return;
            if (!cinematicManualSubject) {
                lastSubjIsFace = hasFace;
                if (hasFace) {
                    lastSubjX = normX;
                    lastSubjY = normY;
                    lastSubjW = normW;
                    lastSubjH = normH;
                }
                mainHandler.post(() -> {
                    focusOverlay.updateCinematicFaceBracket(hasFace && !cinematicManualSubject, normX, normY, normW, normH);
                    updateBokehHintVisibility();
                });
            }
        });
        glEngine.start((st, surface) -> {
            if (cameraController != null) {
                cameraController.setPreviewSurface(surface);
            }
            cameraSurfaceReady = true;
            mainHandler.post(() -> {
                SurfaceHolder holder = surfaceView.getHolder();
                if (glEngine != null && holder.getSurface() != null && holder.getSurface().isValid()) {
                    glEngine.setPreviewSurface(holder.getSurface(), surfaceView.getWidth(), surfaceView.getHeight());
                }
                reopenActiveCamera();
                scheduleGlassSync();
            });
        });
    }

    private CameraProfile getSelectedProfile() {
        if (cameraSet == null) return null;
        if (isFrontCamera && cameraSet.front != null) return cameraSet.front;
        if (isMacroMode && cameraSet.hasMacroLens()) return cameraSet.macroBack;
        if (activeLensIsUltrawide && cameraSet.ultrawideBack != null) return cameraSet.ultrawideBack;
        return cameraSet.mainBack;
    }

    private boolean activeCameraSupports4K() {
        if (cameraSet == null) return false;
        if (isFrontCamera) {
            return cameraSet.front != null && cameraSet.front.supports4KVideo;
        }
        // On rear camera, allow 4K whenever Main back lens supports 4K (UW upscales cleanly in GL for seamless 0.6x<->1x swaps!)
        return cameraSet.mainBack != null && cameraSet.mainBack.supports4KVideo;
    }

    private boolean activeCameraSupports60Fps() {
        if (cameraSet == null) return false;
        if (isFrontCamera) {
            return cameraSet.front != null && cameraSet.front.supports60Fps;
        }
        return cameraSet.mainBack != null && cameraSet.mainBack.supports60Fps;
    }

    private boolean isEffective4K() {
        return !isPhotoMode && !isSlowMoMode && !isTimeLapseMode
                && activeCameraSupports4K()
                && settings.getVideoResolution() == AppSettings.RES_4K;
    }

    private int getEffectiveVideoFps() {
        if (isSlowMoMode || isTimeLapseMode) return AppSettings.FPS_30;
        if (isEffective4K()) {
            // Snapdragon 665 4K caps at 30fps (24 or 30)
            return settings.getVideoFps() == AppSettings.FPS_24 ? AppSettings.FPS_24 : AppSettings.FPS_30;
        }
        int wanted = settings.getVideoFps();
        if (wanted == AppSettings.FPS_60 && activeCameraSupports60Fps()) return AppSettings.FPS_60;
        if (wanted == AppSettings.FPS_24) return AppSettings.FPS_24;
        return AppSettings.FPS_30;
    }

    private void reopenActiveCamera() {
        if (cameraSet == null || glEngine == null) {
            initCameraPipeline();
            return;
        }
        if (cameraController == null) {
            cameraController = new CameraController(this, this);
            cameraController.start();
        }
        CameraProfile p = getSelectedProfile();
        if (p == null) return;

        boolean useDedicatedMacro = isMacroMode && !isFrontCamera && cameraSet.hasMacroLens();
        boolean useUw = !isFrontCamera && !isMacroMode && activeLensIsUltrawide && cameraSet.hasUltrawide();
        float maxBackZoom = (cameraSet.mainBack != null) ? cameraSet.mainBack.maxZoomRatio : p.maxZoomRatio;
        boolean allowUw = !isFrontCamera && !isMacroMode && cameraSet.hasUltrawide();
        zoomController.configure(allowUw, cameraSet.ultrawideZoomLabel,
                (isFrontCamera || useDedicatedMacro) ? p.maxZoomRatio : maxBackZoom);
        zoomWheel.configure(allowUw, cameraSet.ultrawideZoomLabel,
                (isFrontCamera || useDedicatedMacro) ? p.maxZoomRatio : maxBackZoom);
        zoomWheel.setVisibility((isFrontCamera || useDedicatedMacro) ? View.INVISIBLE : View.VISIBLE);

        float initGlobal;
        if (isFrontCamera || useDedicatedMacro) {
            initGlobal = 1.0f;
        } else if (isMacroMode) {
            // Main-lens macro fallback uses 2.0x magnification for close-up detail
            initGlobal = Math.min(maxBackZoom, 2.0f);
        } else if (useUw) {
            initGlobal = cameraSet.ultrawideZoomLabel;
        } else {
            initGlobal = Math.max(1.0f, zoomController.getCurrentGlobalZoom());
        }
        zoomController.snapToZoom(initGlobal);
        boolean gpuMain = shouldUseGpuZoomOnMain();
        // Keep Ultrawide (and 4K Main lens!) at steady native 1.0x ISP while GlVideoEngine drives silky 60fps GPU zoom!
        float localZoom = (useUw || gpuMain) ? 1.0f : Math.max(1.0f, initGlobal);

        int stabMode = settings.getStabilizationMode();
        boolean hwEis = !isPhotoMode && !isSlowMoMode && stabMode == AppSettings.STAB_HW_EIS && p.supportsHardwareEis;
        gyroStabilizer.setEisActive(!isPhotoMode && !isSlowMoMode && stabMode == AppSettings.STAB_GYRO_EIS);
        boolean bokehActive = isCinematicMode || isPortraitMode;
        glEngine.setUltrawideZoomState(useUw, cameraSet.ultrawideZoomLabel);
        glEngine.setGpuZoomForMain(gpuMain);
        glEngine.setLiveGlobalZoom(initGlobal);
        glEngine.setCinematicBokeh(bokehActive, settings.getCinematicFStop());
        glEngine.setCinematicSubject(lastSubjX, lastSubjY, lastSubjW, lastSubjH, lastSubjIsFace, cinematicManualSubject);
        glEngine.setLeicaFilter(settings.getLeicaFilter());
        glEngine.setComposedLutRgba(activeComposedLutRgba);
        glEngine.setLiquidGlassTint(settings.getLiquidGlassTint());
        glEngine.setAppliedIspGlobalZoom(initGlobal);
        cameraController.setCinematicMode(bokehActive);
        if (!bokehActive) {
            focusOverlay.updateCinematicFaceBracket(false, 0.5f, 0.45f, 0.2f, 0.2f);
        }

        // Open real 4K (3840x2160) Camera2 stream when 4K is active and current lens natively supports 4K!
        boolean use4K = isEffective4K() && p.supports4KVideo && !useUw;
        int openFps = getEffectiveVideoFps();
        boolean useRaw = !useDedicatedMacro && settings.isRawPhotoEnabled();
        boolean useHiRes = !useDedicatedMacro && settings.isHighRes48MpEnabled();
        cameraController.openCamera(
                p,
                isPhotoMode,
                localZoom,
                openFps,
                use4K,
                isSlowMoMode,
                hwEis,
                useRaw,
                useHiRes,
                settings.getFlashMode()
        );
        gridOverlay.setPhotoAspectFraming(isPhotoMode, settings.getPhotoAspectRatio());
        updateBokehHintVisibility();
        syncLivePhotoBufferState();
        scheduleGlassSync();
    }

    private void syncLivePhotoBufferState() {
        if (livePhotoBuffer == null || settings == null) return;
        boolean shouldRun = isPhotoMode
                && !isRecording
                && settings.isLivePhotoEnabled()
                && glEngine != null
                && cameraSurfaceReady
                && (settingsSheet == null || settingsSheet.getVisibility() != View.VISIBLE);

        if (shouldRun) {
            int wantedAspect = settings.getPhotoAspectRatio();
            if (livePhotoBuffer.isRunning() && livePhotoBuffer.getActiveAspectRatio() != wantedAspect) {
                stopLivePhotoBufferSync();
            }
            if (!livePhotoBuffer.isRunning()) {
                boolean wantAudio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
                try {
                    Surface liveSurf = livePhotoBuffer.start(wantAudio, wantedAspect);
                    if (liveSurf != null && glEngine != null) {
                        glEngine.attachEncoderSurface(
                                liveSurf,
                                livePhotoBuffer.getActualWidth(),
                                livePhotoBuffer.getActualHeight(),
                                30,
                                livePhotoBuffer.getStartEpochNs(),
                                1,
                                1.0f,
                                livePhotoBuffer.isLandscapeRotated(),
                                false,
                                1,
                                1.0f,
                                () -> livePhotoBuffer.drainVideo());
                    }
                } catch (Exception e) {
                    livePhotoBuffer.stop();
                }
            }
        } else {
            if (livePhotoBuffer.isRunning()) {
                stopLivePhotoBufferSync();
            }
        }
    }

    private void stopLivePhotoBufferSync() {
        if (livePhotoBuffer == null || !livePhotoBuffer.isRunning()) return;
        if (glEngine != null) {
            glEngine.detachEncoderSurfaceSync(() -> livePhotoBuffer.stop());
        } else {
            livePhotoBuffer.stop();
        }
    }

    private boolean shouldUseGpuZoomOnMain() {
        return !isFrontCamera && !isPhotoMode && isEffective4K();
    }

    // ==================== SmoothZoomController.Listener ====================

    @Override
    public void onZoomUpdated(float globalZoom, boolean wantUltrawide, float lensZoomRatio) {
        zoomWheel.setCurrentZoom(globalZoom);
        if (isFrontCamera || cameraController == null || cameraSet == null) return;
        if (isMacroMode && cameraSet.hasMacroLens()) return;

        boolean gpuMain = shouldUseGpuZoomOnMain();
        if (glEngine != null) {
            glEngine.setGpuZoomForMain(gpuMain);
            glEngine.setLiveGlobalZoom(globalZoom);
        }

        if (!isMacroMode && wantUltrawide != activeLensIsUltrawide && cameraSet.hasUltrawide()) {
            boolean wasUw = activeLensIsUltrawide;
            activeLensIsUltrawide = wantUltrawide;
            CameraProfile targetProfile = wantUltrawide ? cameraSet.ultrawideBack : cameraSet.mainBack;
            if (glEngine != null) {
                glEngine.beginLensTransition(globalZoom, wasUw);
                glEngine.setUltrawideZoomState(wantUltrawide, cameraSet.ultrawideZoomLabel);
            }
            // Keep UW (and 4K Main) at native 1.0x ISP so GPU drives silky 60fps zoom without 4K ISP stutter!
            cameraController.swapLens(targetProfile, (wantUltrawide || gpuMain) ? 1.0f : lensZoomRatio);
            proDrawer.configureFromProfile(targetProfile);
        } else if (!activeLensIsUltrawide && !gpuMain) {
            cameraController.setZoomRatio(lensZoomRatio);
        }
    }

    // ==================== CameraController.Callback ====================

    @Override
    public void onCameraOpened(CameraProfile profile, Size previewSize) {
        if (glEngine != null) {
            glEngine.updateCameraGeometry(
                    previewSize.getWidth(),
                    previewSize.getHeight(),
                    profile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT);
        }
        mainHandler.post(() -> {
            proDrawer.configureFromProfile(profile);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
            updateControlsPopoverState();
        });
    }

    @Override
    public void onFirstFrameAfterSwap(float appliedLocalZoom) {
        if (glEngine != null) {
            if (cameraSet != null && activeLensIsUltrawide) {
                glEngine.setAppliedIspGlobalZoom(appliedLocalZoom * cameraSet.ultrawideZoomLabel);
            } else {
                glEngine.setAppliedIspGlobalZoom(appliedLocalZoom);
            }
            glEngine.notifyNewLensReady();
        }
        mainHandler.post(() -> {
            if (zoomController != null) {
                zoomController.notifyLensSwapSettled();
            }
        });
    }

    @Override
    public void onIspZoomApplied(CameraProfile profile, float appliedLocalZoom) {
        if (glEngine == null || profile == null) return;
        float appliedGlobal = appliedLocalZoom;
        if (cameraSet != null && cameraSet.ultrawideBack != null
                && profile.cameraId.equals(cameraSet.ultrawideBack.cameraId)) {
            appliedGlobal = appliedLocalZoom * cameraSet.ultrawideZoomLabel;
        }
        glEngine.setAppliedIspGlobalZoom(appliedGlobal);
    }

    @Override
    public void onCinematicFaceDetected(boolean hasFace, float normX, float normY, float normW, float normH) {
        if (!isCinematicMode && !isPortraitMode) return;
        if (!cinematicManualSubject) {
            lastSubjIsFace = hasFace;
            if (hasFace) {
                lastSubjX = normX;
                lastSubjY = normY;
                lastSubjW = normW;
                lastSubjH = normH;
            }
            if (glEngine != null) {
                glEngine.setCinematicSubject(lastSubjX, lastSubjY, lastSubjW, lastSubjH, hasFace, false);
            }
            mainHandler.post(() -> {
                focusOverlay.updateCinematicFaceBracket(hasFace && !cinematicManualSubject, normX, normY, normW, normH);
                updateBokehHintVisibility();
            });
        }
    }

    private boolean frontScreenFlashActive = false;
    private float prevScreenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    private final Runnable endFrontFlashRunnable = this::endFrontScreenFlash;

    @Override
    public void onPhotoShutterFired() {
        mainHandler.post(() -> {
            if (frontScreenFlashActive) {
                mainHandler.removeCallbacks(endFrontFlashRunnable);
                mainHandler.postDelayed(endFrontFlashRunnable, 180L);
            } else {
                triggerShutterFlash();
            }
        });
    }

    @Override
    public void onPhotoSaved(Uri uri, boolean isRaw) {
        mainHandler.post(() -> {
            refreshGalleryThumbnail();
            if (isRaw) {
                Toast.makeText(this, "Foto + RAW DNG tersimpan", Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onCameraError(String message) {
        mainHandler.post(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }

    // ==================== Recording & Capture ====================

    private void onShutterPressed() {
        shutterBtn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        hideQuickPopover();
        if (timerRemainingSec > 0 || (timerCountdownView != null && timerCountdownView.getVisibility() == View.VISIBLE)) {
            cancelPhotoTimer();
            return;
        }
        if (isPhotoMode) {
            int timerSec = settings.getPhotoTimerSeconds();
            if (timerSec > 0) {
                timerRemainingSec = timerSec;
                mainHandler.post(timerCountdownTick);
            } else {
                capturePhotoNow();
            }
        } else {
            if (isRecording) {
                stopRecording();
            } else {
                startRecording();
            }
        }
    }

    private void cancelPhotoTimer() {
        mainHandler.removeCallbacks(timerCountdownTick);
        timerRemainingSec = 0;
        if (timerCountdownView != null) {
            timerCountdownView.setVisibility(View.GONE);
        }
    }

    private void startFrontScreenFlash() {
        if (shutterFlashOverlay == null) return;
        frontScreenFlashActive = true;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        prevScreenBrightness = lp.screenBrightness;
        lp.screenBrightness = 1.0f;
        getWindow().setAttributes(lp);
        shutterFlashOverlay.animate().cancel();
        shutterFlashOverlay.setBackgroundColor(0xFFFFF8EC);
        shutterFlashOverlay.setAlpha(0.96f);
        shutterFlashOverlay.setVisibility(View.VISIBLE);
        mainHandler.removeCallbacks(endFrontFlashRunnable);
        mainHandler.postDelayed(endFrontFlashRunnable, 1200L);
    }

    private void endFrontScreenFlash() {
        mainHandler.removeCallbacks(endFrontFlashRunnable);
        if (!frontScreenFlashActive) return;
        frontScreenFlashActive = false;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = prevScreenBrightness;
        getWindow().setAttributes(lp);
        if (shutterFlashOverlay != null) {
            shutterFlashOverlay.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                shutterFlashOverlay.setVisibility(View.GONE);
                shutterFlashOverlay.setBackgroundColor(Color.WHITE);
            }).start();
        }
    }

    private void capturePhotoNow() {
        if (cameraController == null) return;
        final PhotoPostProcessor.PhotoMeta meta = new PhotoPostProcessor.PhotoMeta();
        meta.isUltrawide = activeLensIsUltrawide;
        if (activeLensIsUltrawide && cameraSet != null) {
            float gz = zoomController.getCurrentGlobalZoom();
            meta.digitalCropZoom = Math.max(1.0f, gz / Math.max(0.4f, cameraSet.ultrawideZoomLabel));
        }
        meta.portraitBokeh = isPortraitMode;
        meta.portraitFStop = settings.getCinematicFStop();
        meta.subjectNormX = lastSubjX;
        meta.subjectNormY = lastSubjY;
        meta.subjectNormW = lastSubjW;
        meta.subjectNormH = lastSubjH;
        meta.isFaceTracked = lastSubjIsFace;
        meta.manualSubjectTapped = cinematicManualSubject;
        meta.leicaFilter = settings.getLeicaFilter();
        meta.composedLutRgba = activeComposedLutRgba;
        meta.leicaWatermark = settings.isLeicaWatermarkEnabled();
        meta.mirrorFront = settings.isMirrorFrontPhotoEnabled();
        meta.photoAspectRatio = settings.getPhotoAspectRatio();

        if (isPhotoMode && settings.isLivePhotoEnabled() && livePhotoBuffer != null && livePhotoBuffer.isRunning()) {
            meta.livePhotoTicket = livePhotoBuffer.triggerCapture(deviceRotationDeg);
            showLiveCapturingPill();
        }

        if (isFrontCamera && settings.getFlashMode() == AppSettings.FLASH_ON) {
            startFrontScreenFlash();
            final int rot = deviceRotationDeg;
            mainHandler.postDelayed(() -> {
                if (cameraController != null) {
                    cameraController.capturePhoto(rot, meta);
                } else {
                    endFrontScreenFlash();
                }
            }, 260L);
        } else {
            cameraController.capturePhoto(deviceRotationDeg, meta);
        }
    }

    private void showLiveCapturingPill() {
        if (badgeLiveCapturing == null) return;
        mainHandler.removeCallbacks(hideLiveBadgeRunnable);
        badgeLiveCapturing.animate().cancel();
        badgeLiveCapturing.setAlpha(1f);
        badgeLiveCapturing.setVisibility(View.VISIBLE);
        mainHandler.postDelayed(hideLiveBadgeRunnable, LivePhotoBuffer.POST_SHUTTER_MS + 160L);
    }

    private void startRecording() {
        if (isRecording || glEngine == null || cameraSet == null) return;
        stopLivePhotoBufferSync();
        CameraProfile p = getSelectedProfile();
        if (p == null) return;

        int captureFps = (cameraController != null) ? cameraController.getActiveCaptureFps() : 30;
        boolean realHighSpeed = isSlowMoMode && captureFps >= 60;

        // Per-camera 4K: front camera stays 1080p if unsupported; rear keeps 4K container even on 0.6x for smooth 0.6x<->1x swaps!
        boolean use4K = isEffective4K();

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

        int playbackFps = getEffectiveVideoFps();
        int orientHint = (deviceRotationDeg == 90 || deviceRotationDeg == 270) ? deviceRotationDeg : 0;
        boolean wantAudio = !isSlowMoMode && !isTimeLapseMode
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

        int tlStride = isTimeLapseMode ? settings.getTimeLapseSpeed() : 1;
        int slowFactor = settings.getSlowMoFactor();
        float sloScale = (isSlowMoMode && !realHighSpeed) ? (float) slowFactor : 1.0f;

        int hsFrameSkip = 1;
        float hsPtsMul = 1.0f;
        if (realHighSpeed) {
            hsFrameSkip = Math.max(1, Math.round(captureFps / (30.0f * slowFactor)));
            hsPtsMul = Math.max(1.0f, (30.0f * slowFactor * hsFrameSkip) / (float) captureFps);
        }

        try {
            Surface encSurface = videoRecorder.start(recW, recH, playbackFps, settings.getVideoCodec(), orientHint, wantAudio);
            int actualW = videoRecorder.getActualWidth();
            int actualH = videoRecorder.getActualHeight();
            boolean rotLand90 = videoRecorder.isLandscapeRotated();
            glEngine.attachEncoderSurface(encSurface, actualW, actualH, playbackFps,
                    videoRecorder.getRecordStartNs(), tlStride, sloScale,
                    rotLand90, realHighSpeed, hsFrameSkip, hsPtsMul,
                    () -> videoRecorder.drainVideo(false));

            isRecording = true;
            recStartUptimeMs = SystemClock.uptimeMillis();

            if (!settings.isAutoSwitchLensWhileRecording() && !isFrontCamera) {
                zoomController.setSingleLensLock(true, activeLensIsUltrawide);
            }

            // Clean recording chrome: hide top flanking pills & all bottom chrome EXCEPT Shutter + Zoom!
            hideQuickPopover();
            if (proVisible) {
                proVisible = false;
                proDrawer.setVisibility(View.GONE);
                if (glEngine != null) glEngine.setFocusPeakingActive(false);
            }
            if (lutDrawerVisible) {
                lutDrawerVisible = false;
                if (lutDrawer != null) lutDrawer.setVisibility(View.GONE);
            }
            formatPill.setVisibility(View.INVISIBLE);
            if (topRightRow != null) topRightRow.setVisibility(View.INVISIBLE);
            if (bokehHintBadge != null) bokehHintBadge.setVisibility(View.GONE);
            badgeRecTimer.setVisibility(View.VISIBLE);
            mainHandler.post(recTimerTick);
            updateShutterAppearance();
            setControlsEnabledWhileRecording(false);
            scheduleGlassSync();
        } catch (Exception e) {
            Toast.makeText(this, "Gagal mulai rekam: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void stopRecording() {
        if (!isRecording) return;
        isRecording = false;
        mainHandler.removeCallbacks(recTimerTick);
        badgeRecTimer.setVisibility(View.GONE);
        formatPill.setVisibility(View.VISIBLE);
        if (topRightRow != null) topRightRow.setVisibility(View.VISIBLE);
        updateBokehHintVisibility();
        zoomController.setSingleLensLock(false, activeLensIsUltrawide);
        updateShutterAppearance();
        setControlsEnabledWhileRecording(true);
        scheduleGlassSync();

        if (glEngine != null) {
            glEngine.detachEncoderSurface(() -> {
                Uri saved = videoRecorder.stop();
                mainHandler.post(() -> {
                    refreshGalleryThumbnail();
                    if (saved != null) {
                        String msg = isTimeLapseMode ? "Time-Lapse tersimpan di DCIM/CineZoom"
                                : (isSlowMoMode ? "Slo-Mo tersimpan di DCIM/CineZoom"
                                : "Video tersimpan di DCIM/CineZoom");
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                    }
                });
            });
        } else {
            videoRecorder.stop();
        }
    }

    private void stopRecordingSync() {
        if (!isRecording) return;
        isRecording = false;
        mainHandler.removeCallbacks(recTimerTick);
        badgeRecTimer.setVisibility(View.GONE);
        formatPill.setVisibility(View.VISIBLE);
        if (topRightRow != null) topRightRow.setVisibility(View.VISIBLE);
        zoomController.setSingleLensLock(false, activeLensIsUltrawide);
        updateShutterAppearance();
        setControlsEnabledWhileRecording(true);

        if (glEngine != null) {
            glEngine.detachEncoderSurfaceSync(() -> videoRecorder.stop());
        } else {
            videoRecorder.stop();
        }
    }

    private void setControlsEnabledWhileRecording(boolean enabled) {
        int bottomVis = enabled ? View.VISIBLE : View.INVISIBLE;
        modeSwitcher.setEnabled(enabled);
        modeSwitcher.setVisibility(bottomVis);
        thumbBtn.setEnabled(enabled);
        thumbBtn.setVisibility(bottomVis);
        flipBtn.setEnabled(enabled);
        flipBtn.setVisibility(bottomVis);
        if (btnControlsDots != null) {
            btnControlsDots.setEnabled(enabled);
            btnControlsDots.setVisibility(bottomVis);
        }
        formatPill.setEnabled(enabled);
        btnSettings.setEnabled(enabled);
    }

    private void triggerShutterFlash() {
        shutterFlashOverlay.setAlpha(0.70f);
        shutterFlashOverlay.setVisibility(View.VISIBLE);
        shutterFlashOverlay.animate().alpha(0f).setDuration(130).withEndAction(() ->
                shutterFlashOverlay.setVisibility(View.GONE)).start();
    }

    // ==================== iOS 27 Liquid Glass UI ====================

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(this);
        rootLayout = root;
        root.setBackgroundColor(Color.BLACK);

        // 1. Edge-to-edge full-bleed camera viewfinder
        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                if (glEngine != null) {
                    glEngine.setPreviewSurface(holder.getSurface(), surfaceView.getWidth(), surfaceView.getHeight());
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (glEngine != null) {
                    glEngine.setPreviewSurface(holder.getSurface(), width, height);
                    scheduleGlassSync();
                }
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (glEngine != null) {
                    glEngine.setPreviewSurface(null, 0, 0);
                }
            }
        });
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 2. Hairline Grid + Horizon Leveler + Photo Aspect Ratio Framing Overlay
        gridOverlay = new GridOverlayView(this);
        gridOverlay.setShowGrid(settings.isGridEnabled());
        gridOverlay.setShowLeveler(settings.isLevelerEnabled());
        gridOverlay.setPhotoAspectFraming(isPhotoMode, settings.getPhotoAspectRatio());
        root.addView(gridOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 3. Tap-to-Focus + EV Sun Slider + Face Bracket Overlay
        focusOverlay = new FocusOverlayView(this);
        root.addView(focusOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. Shutter flash effect overlay
        shutterFlashOverlay = new View(this);
        shutterFlashOverlay.setBackgroundColor(Color.WHITE);
        shutterFlashOverlay.setVisibility(View.GONE);
        root.addView(shutterFlashOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4b. Centered Photo Timer Countdown Overlay ("3", "2", "1")
        timerCountdownView = new TextView(this);
        timerCountdownView.setTextColor(Color.WHITE);
        timerCountdownView.setTextSize(80f);
        timerCountdownView.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        timerCountdownView.setShadowLayer(dp(12), 0f, dp(3), 0xAA000000);
        timerCountdownView.setGravity(Gravity.CENTER);
        timerCountdownView.setVisibility(View.GONE);
        root.addView(timerCountdownView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // 5. iOS 27 Top Bar — Single Ultra-Clean Row matching approved mockup
        topArea = new LinearLayout(this);
        topArea.setOrientation(LinearLayout.VERTICAL);
        topArea.setPadding(dp(16), dp(34), dp(16), dp(6));

        FrameLayout topBar = new FrameLayout(this);
        topBar.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40)));

        // Top-Left: Sleek Liquid Glass Format Pill ("4K · 30" / "12MP · 4:3" / "SLO-MO · 2x")
        formatPill = new TextView(this);
        formatPill.setText("1080p · 30");
        formatPill.setTextColor(Color.WHITE);
        formatPill.setTextSize(12.5f);
        formatPill.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        formatPill.setGravity(Gravity.CENTER);
        formatPill.setPadding(dp(14), dp(8), dp(14), dp(8));
        formatPill.setBackgroundColor(Color.TRANSPARENT);
        topBar.addView(formatPill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(36), Gravity.START | Gravity.CENTER_VERTICAL));

        // Top-Center: Dedicated REC / SLO-MO / LAPSE timer pill (flanking pills hide while recording -> zero overlap!)
        badgeRecTimer = new TextView(this);
        badgeRecTimer.setText("REC  00:00");
        badgeRecTimer.setTextColor(Color.WHITE);
        badgeRecTimer.setTextSize(12.5f);
        badgeRecTimer.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeRecTimer.setPadding(dp(16), dp(6), dp(16), dp(6));
        badgeRecTimer.setGravity(Gravity.CENTER);
        GradientDrawable recBg = new GradientDrawable();
        recBg.setColor(0xEBFF3B30);
        recBg.setCornerRadius(dp(18));
        badgeRecTimer.setBackground(recBg);
        badgeRecTimer.setVisibility(View.GONE);
        topBar.addView(badgeRecTimer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(34), Gravity.CENTER));

        // Top-Right: Individual Uniform Circular Liquid Glass Icon Buttons (matching iOS 27 mockup!)
        topRightRow = new LinearLayout(this);
        topRightRow.setOrientation(LinearLayout.HORIZONTAL);
        topRightRow.setGravity(Gravity.CENTER_VERTICAL);

        // Aperture Pill (only visible in CINEMATIC / PORTRAIT modes)
        aperturePill = new LinearLayout(this);
        aperturePill.setOrientation(LinearLayout.HORIZONTAL);
        aperturePill.setGravity(Gravity.CENTER);
        aperturePill.setPadding(dp(9), dp(0), dp(9), dp(0));
        aperturePill.setBackgroundColor(Color.TRANSPARENT);
        ImageView apIcon = new ImageView(this);
        apIcon.setImageResource(R.drawable.ic_aperture);
        aperturePill.addView(apIcon, new LinearLayout.LayoutParams(dp(15), dp(15)));
        aperturePillText = new TextView(this);
        aperturePillText.setText(String.format(Locale.US, " f/%.1f", settings.getCinematicFStop()));
        aperturePillText.setTextColor(0xFFFFD60A);
        aperturePillText.setTextSize(11.5f);
        aperturePillText.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        aperturePill.addView(aperturePillText);
        aperturePill.setVisibility(View.GONE);
        aperturePill.setOnClickListener(v -> {
            aperturePill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            apertureDrawerVisible = !apertureDrawerVisible;
            apertureDrawer.setVisibility(apertureDrawerVisible ? View.VISIBLE : View.GONE);
            scheduleGlassSync();
        });
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        apLp.rightMargin = dp(6);
        topRightRow.addView(aperturePill, apLp);

        // 3D Cinema LUT Studio Pill Button (36dp height, shows "LUT" or "LUT+" when stacked)
        btnLut = new TextView(this);
        btnLut.setText("LUT");
        btnLut.setTextColor(Color.WHITE);
        btnLut.setTextSize(11f);
        btnLut.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        btnLut.setGravity(Gravity.CENTER);
        btnLut.setSingleLine(true);
        btnLut.setMinWidth(dp(42));
        btnLut.setPadding(dp(10), 0, dp(10), 0);
        btnLut.setBackgroundColor(Color.TRANSPARENT);
        btnLut.setOnClickListener(v -> {
            if (isRecording) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            toggleLutDrawer();
        });
        LinearLayout.LayoutParams lutBtnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        lutBtnLp.rightMargin = dp(6);
        topRightRow.addView(btnLut, lutBtnLp);

        // Circular Flash Button (36dp x 36dp)
        btnFlash = new ImageView(this);
        btnFlash.setImageResource(R.drawable.ic_flash_off);
        btnFlash.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnFlash.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnFlash.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        flLp.rightMargin = dp(6);
        topRightRow.addView(btnFlash, flLp);

        // Circular Live Photo Toggle Button (36dp x 36dp, placed right between Flash & Settings in Photo modes!)
        btnLivePhoto = new ImageView(this);
        btnLivePhoto.setImageResource(settings.isLivePhotoEnabled()
                ? R.drawable.ic_live_photo_on : R.drawable.ic_live_photo_off);
        btnLivePhoto.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnLivePhoto.setPadding(dp(7), dp(7), dp(7), dp(7));
        btnLivePhoto.setBackgroundColor(Color.TRANSPARENT);
        btnLivePhoto.setVisibility(View.GONE);
        btnLivePhoto.setOnClickListener(v -> {
            if (isRecording || !isPhotoMode) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean next = !settings.isLivePhotoEnabled();
            settings.setLivePhotoEnabled(next);
            updateTopBarLabels();
            syncLivePhotoBufferState();
            Toast.makeText(this, next ? "Live Photo Aktif" : "Live Photo Nonaktif", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lpLive = new LinearLayout.LayoutParams(dp(36), dp(36));
        lpLive.rightMargin = dp(6);
        topRightRow.addView(btnLivePhoto, lpLive);

        // Circular Settings Button (36dp x 36dp, gear icon)
        btnSettings = new ImageView(this);
        btnSettings.setImageResource(R.drawable.ic_settings);
        btnSettings.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnSettings.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnSettings.setBackgroundColor(Color.TRANSPARENT);
        topRightRow.addView(btnSettings, new LinearLayout.LayoutParams(dp(36), dp(36)));

        topBar.addView(topRightRow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL));

        topArea.addView(topBar);

        // Clean centered sub-status row below topBar (LIVE Capturing, AE/AF Lock, Rack Focus, or Bokeh Subject Hint)
        LinearLayout subStatusRow = new LinearLayout(this);
        subStatusRow.setOrientation(LinearLayout.HORIZONTAL);
        subStatusRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(6);
        subStatusRow.setLayoutParams(subLp);

        // iPhone-style Golden "LIVE" pill during ~1.1s post-shutter Motion Photo capture tail
        badgeLiveCapturing = new TextView(this);
        badgeLiveCapturing.setText("◉ LIVE");
        badgeLiveCapturing.setTextColor(Color.BLACK);
        badgeLiveCapturing.setTextSize(10.5f);
        badgeLiveCapturing.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeLiveCapturing.setPadding(dp(11), dp(4), dp(11), dp(4));
        GradientDrawable livePillBg = new GradientDrawable();
        livePillBg.setColor(0xF5FFD60A);
        livePillBg.setCornerRadius(dp(14));
        badgeLiveCapturing.setBackground(livePillBg);
        badgeLiveCapturing.setVisibility(View.GONE);
        LinearLayout.LayoutParams liveCapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        liveCapLp.rightMargin = dp(6);
        subStatusRow.addView(badgeLiveCapturing, liveCapLp);

        badgeAeAfLock = new TextView(this);
        badgeAeAfLock.setText("AE/AF LOCK");
        badgeAeAfLock.setTextColor(Color.BLACK);
        badgeAeAfLock.setTextSize(10.5f);
        badgeAeAfLock.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeAeAfLock.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable lockBg = new GradientDrawable();
        lockBg.setColor(0xF2FFD60A);
        lockBg.setCornerRadius(dp(14));
        badgeAeAfLock.setBackground(lockBg);
        badgeAeAfLock.setVisibility(View.GONE);
        badgeAeAfLock.setOnClickListener(v -> {
            if (cameraController != null) cameraController.setAeAfLock(false);
            badgeAeAfLock.setVisibility(View.GONE);
            focusOverlay.hide();
        });
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lockLp.rightMargin = dp(6);
        subStatusRow.addView(badgeAeAfLock, lockLp);

        rackFocusBadge = new TextView(this);
        rackFocusBadge.setText("RACK · Tap Auto");
        rackFocusBadge.setTextColor(Color.BLACK);
        rackFocusBadge.setTextSize(10.5f);
        rackFocusBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        rackFocusBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable rfBg = new GradientDrawable();
        rfBg.setColor(0xEEFFD60A);
        rfBg.setCornerRadius(dp(14));
        rackFocusBadge.setBackground(rfBg);
        rackFocusBadge.setVisibility(View.GONE);
        rackFocusBadge.setOnClickListener(v -> {
            cinematicManualSubject = false;
            rackFocusBadge.setVisibility(View.GONE);
            if (glEngine != null) {
                glEngine.setCinematicSubject(lastSubjX, lastSubjY, lastSubjW, lastSubjH, lastSubjIsFace, false);
            }
            updateBokehHintVisibility();
            Toast.makeText(this, "Auto Face Tracking aktif", Toast.LENGTH_SHORT).show();
        });
        subStatusRow.addView(rackFocusBadge);

        bokehHintBadge = new TextView(this);
        bokehHintBadge.setText("Arahkan ke wajah atau tap subjek");
        bokehHintBadge.setTextColor(0xE6FFFFFF);
        bokehHintBadge.setTextSize(10.5f);
        bokehHintBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        bokehHintBadge.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x7814141A);
        hintBg.setCornerRadius(dp(14));
        bokehHintBadge.setBackground(hintBg);
        bokehHintBadge.setVisibility(View.GONE);
        subStatusRow.addView(bokehHintBadge);

        topArea.addView(subStatusRow);

        // Collapsible Liquid Glass f-Stop Aperture Slider (when tapping top f/2.0 pill)
        apertureDrawer = new LinearLayout(this);
        apertureDrawer.setOrientation(LinearLayout.HORIZONTAL);
        apertureDrawer.setGravity(Gravity.CENTER_VERTICAL);
        apertureDrawer.setPadding(dp(14), dp(8), dp(14), dp(8));
        apertureDrawer.setBackgroundColor(Color.TRANSPARENT);

        TextView depthTitle = new TextView(this);
        depthTitle.setText("DEPTH");
        depthTitle.setTextColor(0xAAFFFFFF);
        depthTitle.setTextSize(10.5f);
        depthTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        apertureDrawer.addView(depthTitle);

        apertureSeekBar = new SeekBar(this);
        apertureSeekBar.setMax(33); // f/1.4 .. f/8.0
        int initProg = Math.round((settings.getCinematicFStop() - 1.4f) / 0.2f);
        apertureSeekBar.setProgress(Math.max(0, Math.min(33, initProg)));
        apertureSeekBar.setProgressTintList(ColorStateList.valueOf(0xFFFFD60A));
        apertureSeekBar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams asbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        asbLp.leftMargin = dp(8);
        asbLp.rightMargin = dp(8);
        apertureSeekBar.setLayoutParams(asbLp);
        apertureSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                float fStop = 1.4f + progress * 0.2f;
                settings.setCinematicFStop(fStop);
                String txt = String.format(Locale.US, "f/%.1f", fStop);
                aperturePillText.setText(" " + txt);
                apertureDrawerLabel.setText(txt);
                if (glEngine != null) glEngine.setCinematicBokeh(isCinematicMode || isPortraitMode, fStop);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        apertureDrawer.addView(apertureSeekBar);

        apertureDrawerLabel = new TextView(this);
        apertureDrawerLabel.setText(String.format(Locale.US, "f/%.1f", settings.getCinematicFStop()));
        apertureDrawerLabel.setTextColor(0xFFFFD60A);
        apertureDrawerLabel.setTextSize(12.5f);
        apertureDrawerLabel.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        apertureDrawer.addView(apertureDrawerLabel);

        apertureDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        adLp.topMargin = dp(10);
        topArea.addView(apertureDrawer, adLp);

        // Floating Liquid Glass Quick Format Popover (toggled by tapping top-left format pill in Video/Cinematic)
        quickPopover = buildQuickPopover(d);
        quickPopover.setVisibility(View.GONE);
        LinearLayout.LayoutParams popLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        popLp.topMargin = dp(10);
        topArea.addView(quickPopover, popLp);

        root.addView(topArea, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 6. iOS 27 Floating Bottom Control Deck (NO opaque dark scrim covering live GL Liquid Glass!)
        bottomContainer = new LinearLayout(this);
        bottomContainer.setOrientation(LinearLayout.VERTICAL);
        bottomContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomContainer.setPadding(dp(14), dp(4), dp(14), dp(16));
        bottomContainer.setBackgroundColor(Color.TRANSPARENT);

        // Collapsible Semi-Pro Glass Drawer
        proDrawer = new ProDrawerView(this, new ProDrawerView.Listener() {
            @Override
            public void onIsoChanged(Integer iso) {
                if (cameraController != null) cameraController.setManualIso(iso);
            }

            @Override
            public void onShutterChanged(Long shutterNs) {
                if (cameraController != null) cameraController.setManualShutterNs(shutterNs);
            }

            @Override
            public void onWbKelvinChanged(Integer kelvin) {
                if (cameraController != null) cameraController.setManualWbKelvin(kelvin);
            }

            @Override
            public void onFocusChanged(Float diopters, boolean adjustingNow) {
                if (cameraController != null) cameraController.setManualFocusDiopters(diopters);
                if (glEngine != null) {
                    glEngine.setFocusPeakingActive(adjustingNow && diopters != null && settings.isFocusPeakingEnabled());
                }
            }
        });
        proDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams proLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        proLp.bottomMargin = dp(8);
        bottomContainer.addView(proDrawer, proLp);

        // Collapsible Floating Liquid Glass 3D Cinema LUT Studio (Import .cube + Dual LUT Stacking)
        lutDrawer = new LutDrawerView(this, new LutDrawerView.Listener() {
            @Override
            public void onLutStackChanged(String lut1Id, int intensity1, String lut2Id, int intensity2) {
                settings.setLut1Id(lut1Id);
                settings.setLut1Intensity(intensity1);
                settings.setLut2Id(lut2Id);
                settings.setLut2Intensity(intensity2);
                applyCurrentLutStack();
                scheduleGlassSync();
            }

            @Override
            public void onImportCubeRequested() {
                launchCubeFilePicker();
            }

            @Override
            public void onDeleteCustomLutRequested(LutManager.LutEntry entry) {
                if (entry == null) return;
                if (lutManager.deleteCustomLut(entry.id)) {
                    if (entry.id.equals(settings.getLut1Id())) {
                        settings.setLut1Id(LutManager.ID_OFF);
                    }
                    if (entry.id.equals(settings.getLut2Id())) {
                        settings.setLut2Id(LutManager.ID_OFF);
                    }
                    lutDrawer.setState(lutManager.getAllLuts(),
                            settings.getLut1Id(), settings.getLut1Intensity(),
                            settings.getLut2Id(), settings.getLut2Intensity());
                    applyCurrentLutStack();
                    Toast.makeText(MainActivity.this, "LUT dihapus: " + entry.name, Toast.LENGTH_SHORT).show();
                }
            }
        });
        lutDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams lutLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lutLp.bottomMargin = dp(8);
        bottomContainer.addView(lutDrawer, lutLp);

        // iOS 27 Floating Liquid Glass Controls Popover (matching approved mockup 1:1!)
        controlsPopover = buildControlsPopover(d);
        controlsPopover.setVisibility(View.GONE);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cpLp.bottomMargin = dp(8);
        bottomContainer.addView(controlsPopover, cpLp);

        // Liquid Glass Zoom Capsule (0.6 · 1x · 2) / Curved Rotary Dial (up to 8x)
        zoomWheel = new ZoomWheelView(this);
        zoomWheel.setListener(new ZoomWheelView.Listener() {
            @Override
            public void onPresetTapped(float zoom) {
                zoomController.tapPresetZoom(zoom);
            }

            @Override
            public void onWheelDraggedToZoom(float zoom) {
                zoomController.dragToZoom(zoom);
            }

            @Override
            public void onExpandedChanged(boolean expanded) {
                scheduleGlassSync();
            }
        });
        bottomContainer.addView(zoomWheel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Capture Row (iOS 27 layout): Thumbnail | Large Shutter | 6-Dot Controls | Flip Camera
        FrameLayout shutterRow = new FrameLayout(this);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(78));
        srLp.topMargin = dp(4);
        srLp.bottomMargin = dp(9);
        shutterRow.setLayoutParams(srLp);

        // Left: Rounded-square Gallery Thumbnail
        thumbBtn = new ImageView(this);
        thumbBtn.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable thumbRect = new GradientDrawable();
        thumbRect.setShape(GradientDrawable.RECTANGLE);
        thumbRect.setCornerRadius(dp(12));
        thumbRect.setColor(0x551C1C24);
        thumbRect.setStroke(dp(1.2f), 0x80FFFFFF);
        thumbBtn.setBackground(thumbRect);
        thumbBtn.setClipToOutline(true);
        thumbBtn.setOnClickListener(v -> {
            if (!isRecording) {
                startActivity(new Intent(this, GalleryActivity.class));
            }
        });
        FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START | Gravity.CENTER_VERTICAL);
        thLp.leftMargin = dp(14);
        shutterRow.addView(thumbBtn, thLp);

        // Center: Iconic iOS 27 Shutter Ring
        shutterBtn = new FrameLayout(this);
        GradientDrawable outerRing = new GradientDrawable();
        outerRing.setShape(GradientDrawable.OVAL);
        outerRing.setColor(0x22FFFFFF);
        outerRing.setStroke(dp(3.5f), Color.WHITE);
        shutterBtn.setBackground(outerRing);
        shutterBtn.setElevation(dp(4));

        shutterInner = new View(this);
        shutterBtn.addView(shutterInner, new FrameLayout.LayoutParams(dp(58), dp(58), Gravity.CENTER));
        shutterBtn.setOnClickListener(v -> onShutterPressed());
        shutterRow.addView(shutterBtn, new FrameLayout.LayoutParams(dp(74), dp(74), Gravity.CENTER));

        // Right cluster: Uniform 46dp Circular 6-Dot Controls + 46dp Flip Camera
        LinearLayout rightActionCluster = new LinearLayout(this);
        rightActionCluster.setOrientation(LinearLayout.HORIZONTAL);
        rightActionCluster.setGravity(Gravity.CENTER_VERTICAL);

        btnControlsDots = new ImageView(this);
        btnControlsDots.setImageResource(R.drawable.ic_controls_dots);
        btnControlsDots.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnControlsDots.setPadding(dp(11), dp(11), dp(11), dp(11));
        btnControlsDots.setBackgroundColor(Color.TRANSPARENT);
        btnControlsDots.setOnClickListener(v -> {
            if (isRecording) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            toggleControlsPopover();
        });
        LinearLayout.LayoutParams cdLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        cdLp.rightMargin = dp(10);
        rightActionCluster.addView(btnControlsDots, cdLp);

        flipBtn = new ImageView(this);
        flipBtn.setImageResource(R.drawable.ic_flip_camera);
        flipBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        flipBtn.setPadding(dp(11), dp(11), dp(11), dp(11));
        flipBtn.setBackgroundColor(Color.TRANSPARENT);
        flipBtn.setOnClickListener(v -> {
            if (isRecording || cameraSet == null || cameraSet.front == null) return;
            flipBtn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            flipBtn.animate().rotationBy(180f).setDuration(260).start();
            isFrontCamera = !isFrontCamera;
            activeLensIsUltrawide = false;
            reopenActiveCamera();
        });
        rightActionCluster.addView(flipBtn, new LinearLayout.LayoutParams(dp(46), dp(46)));

        FrameLayout.LayoutParams racLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        racLp.rightMargin = dp(10);
        shutterRow.addView(rightActionCluster, racLp);

        bottomContainer.addView(shutterRow);

        // Bottommost: Signature iOS 27 Floating Liquid Glass 6-Mode Rail
        modeSwitcher = new ModeSwitcherView(this);
        modeSwitcher.setElevation(dp(4));
        modeSwitcher.setListener(this::applyModeSwitch);
        bottomContainer.addView(modeSwitcher, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        root.addView(bottomContainer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);

        // Pixel-perfect GL Liquid Glass sync whenever layout bounds change (fixes drifted glass circles!)
        View.OnLayoutChangeListener layoutSync = (v, l, t, r, b, ol, ot, or, ob) -> syncGlassRectsToGl();
        topArea.addOnLayoutChangeListener(layoutSync);
        bottomContainer.addOnLayoutChangeListener(layoutSync);
        root.getViewTreeObserver().addOnGlobalLayoutListener(this::syncGlassRectsToGl);

        wireTopActions();
        updateShutterAppearance();
        updateTopBarLabels();
        updateStyleBarHighlights();
        updateControlsPopoverState();
    }

    /**
     * iOS 27 6-Dot Controls Bottom Popover — matching approved mockup 1:1:
     * - Row 1: 6 UNIFORM circular 42dp glass icon buttons with single-line labels underneath
     * - Row 2: Sleek horizontal Photographic Style pill bar (Standard | Vibrant | Authentic | B&W Nat | B&W HC)
     * - Row 3: Contextual mode control (Depth f/1.4-f/8.0 slider, Slo-Mo 2x/4x, Time-Lapse 5x/15x/30x, or Zoom Normal/Cine)
     */
    private LinearLayout buildControlsPopover(float density) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(12));
        card.setBackgroundColor(Color.TRANSPARENT);

        // Top Grabber
        View grab = new View(this);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(0x55FFFFFF);
        gb.setCornerRadius(dp(2));
        grab.setBackground(gb);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(dp(34), dp(3.5f));
        gLp.gravity = Gravity.CENTER_HORIZONTAL;
        gLp.bottomMargin = dp(10);
        card.addView(grab, gLp);

        // Row 1: 6 UNIFORM Circular Icon Toggles (Flash | Timer | Aspect/Res | Grid | Level | PRO)
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);

        // 1. Flash
        LinearLayout colFlash = makeUniformIconSlot("Flash");
        ctrlFlashWrap = (FrameLayout) colFlash.getChildAt(0);
        ctrlFlashLbl = (TextView) colFlash.getChildAt(1);
        ctrlFlashIcon = makeSlotImageIcon(R.drawable.ic_flash_off);
        ctrlFlashWrap.addView(ctrlFlashIcon);
        colFlash.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            int next = (settings.getFlashMode() + 1) % (isPhotoMode ? 3 : 2);
            settings.setFlashMode(next);
            if (cameraController != null) cameraController.setFlashMode(next);
            updateTopBarLabels();
            updateControlsPopoverState();
        });
        iconRow.addView(colFlash);

        // 2. Timer
        LinearLayout colTimer = makeUniformIconSlot("Timer");
        ctrlTimerWrap = (FrameLayout) colTimer.getChildAt(0);
        ctrlTimerLbl = (TextView) colTimer.getChildAt(1);
        ctrlTimerIcon = makeSlotImageIcon(R.drawable.ic_timer);
        ctrlTimerWrap.addView(ctrlTimerIcon);
        colTimer.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            int cur = settings.getPhotoTimerSeconds();
            int next = (cur == 0) ? 3 : (cur == 3 ? 5 : (cur == 5 ? 10 : 0));
            settings.setPhotoTimerSeconds(next);
            updateTopBarLabels();
            updateControlsPopoverState();
        });
        iconRow.addView(colTimer);

        // 3. Aspect (Photo/Portrait: 4:3 -> 16:9 -> 1:1) / Resolution (Video: 1080p <-> 4K)
        LinearLayout colAspect = makeUniformIconSlot("Aspect");
        ctrlAspectWrap = (FrameLayout) colAspect.getChildAt(0);
        ctrlAspectLbl = (TextView) colAspect.getChildAt(1);
        ctrlAspectCircle = new TextView(this);
        ctrlAspectCircle.setText("4:3");
        ctrlAspectCircle.setTextColor(Color.WHITE);
        ctrlAspectCircle.setTextSize(10.5f);
        ctrlAspectCircle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        ctrlAspectCircle.setGravity(Gravity.CENTER);
        ctrlAspectCircle.setSingleLine(true);
        ctrlAspectWrap.addView(ctrlAspectCircle, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        colAspect.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (isPhotoMode) {
                int next = (settings.getPhotoAspectRatio() + 1) % 3;
                settings.setPhotoAspectRatio(next);
                gridOverlay.setPhotoAspectFraming(true, next);
                syncLivePhotoBufferState();
            } else {
                boolean to4K = !isEffective4K();
                if (to4K && !activeCameraSupports4K()) {
                    Toast.makeText(this, "Kamera ini hanya mendukung 1080p", Toast.LENGTH_SHORT).show();
                    return;
                }
                settings.setVideoResolution(to4K ? AppSettings.RES_4K : AppSettings.RES_1080P);
                if (to4K && settings.getVideoFps() == AppSettings.FPS_60) {
                    settings.setVideoFps(AppSettings.FPS_30);
                    Toast.makeText(this, "4K aktif di 30 fps", Toast.LENGTH_SHORT).show();
                }
                updateQuickPopoverHighlights();
                reopenActiveCamera();
            }
            updateTopBarLabels();
            updateControlsPopoverState();
        });
        iconRow.addView(colAspect);

        // 4. Grid
        LinearLayout colGrid = makeUniformIconSlot("Grid");
        ctrlGridWrap = (FrameLayout) colGrid.getChildAt(0);
        ctrlGridLbl = (TextView) colGrid.getChildAt(1);
        ctrlGridIcon = makeSlotImageIcon(R.drawable.ic_grid);
        ctrlGridWrap.addView(ctrlGridIcon);
        colGrid.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean next = !settings.isGridEnabled();
            settings.setGridEnabled(next);
            gridOverlay.setShowGrid(next);
            updateControlsPopoverState();
        });
        iconRow.addView(colGrid);

        // 5. Level
        LinearLayout colLevel = makeUniformIconSlot("Level");
        ctrlLevelWrap = (FrameLayout) colLevel.getChildAt(0);
        ctrlLevelLbl = (TextView) colLevel.getChildAt(1);
        ctrlLevelIcon = makeSlotImageIcon(R.drawable.ic_level);
        ctrlLevelWrap.addView(ctrlLevelIcon);
        colLevel.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean next = !settings.isLevelerEnabled();
            settings.setLevelerEnabled(next);
            gridOverlay.setShowLeveler(next);
            updateControlsPopoverState();
        });
        iconRow.addView(colLevel);

        // 6. PRO
        LinearLayout colPro = makeUniformIconSlot("PRO");
        ctrlProWrap = (FrameLayout) colPro.getChildAt(0);
        ctrlProLbl = (TextView) colPro.getChildAt(1);
        ctrlProIcon = makeSlotImageIcon(R.drawable.ic_sliders);
        ctrlProWrap.addView(ctrlProIcon);
        colPro.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            proVisible = !proVisible;
            proDrawer.setVisibility(proVisible ? View.VISIBLE : View.GONE);
            if (!proVisible && glEngine != null) glEngine.setFocusPeakingActive(false);
            updateControlsPopoverState();
            scheduleGlassSync();
        });
        iconRow.addView(colPro);

        card.addView(iconRow);

        // Row 2: Sleek Horizontal Photographic Style Trough (Standard | Vibrant | Authentic | B&W Nat | B&W HC)
        LinearLayout styleTrough = new LinearLayout(this);
        styleTrough.setOrientation(LinearLayout.HORIZONTAL);
        styleTrough.setGravity(Gravity.CENTER_VERTICAL);
        styleTrough.setPadding(dp(4), dp(5), dp(4), dp(5));
        styleTrough.setBackground(LiquidGlassDrawable.pill(density, false, false, 0.35f));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        stLp.topMargin = dp(12);
        styleTrough.setLayoutParams(stLp);

        String[] styleNames = {"Standard", "Vibrant", "Authentic", "B&W Nat", "B&W HC"};
        for (int i = 0; i < 5; i++) {
            final int filterIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

            TextView tv = new TextView(this);
            tv.setText(styleNames[i]);
            tv.setTextSize(10.5f);
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

            View dot = new View(this);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(0xFFFFD60A);
            dot.setBackground(dotBg);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(4), dp(4));
            dotLp.topMargin = dp(2);
            dot.setVisibility(View.INVISIBLE);

            item.addView(tv);
            item.addView(dot, dotLp);
            item.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setLeicaFilter(filterIdx);
                if (glEngine != null) glEngine.setLeicaFilter(filterIdx);
                updateStyleBarHighlights();
            });

            styleLabels[i] = tv;
            styleDots[i] = dot;
            styleTrough.addView(item);
        }
        card.addView(styleTrough);

        // Row 3: Contextual Control Row (Aperture f/1.4-f/8.0 slider, Slo-Mo 2x/4x, Time-Lapse 5x/15x/30x, or Zoom Speed)
        ctrlContextRow = new LinearLayout(this);
        ctrlContextRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlContextRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = dp(10);
        ctrlContextRow.setLayoutParams(spLp);
        card.addView(ctrlContextRow);

        return card;
    }

    private LinearLayout makeUniformIconSlot(String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout circleWrap = new FrameLayout(this);
        circleWrap.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(0xCCFFFFFF);
        lbl.setTextSize(10f);
        lbl.setSingleLine(true);
        lbl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = dp(5);
        lbl.setLayoutParams(lLp);

        col.addView(circleWrap);
        col.addView(lbl);
        return col;
    }

    private ImageView makeSlotImageIcon(int resId) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(dp(10), dp(10), dp(10), dp(10));
        iv.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return iv;
    }

    private boolean restoringMode = false;

    private void applyModeSwitch(int mode) {
        if (isRecording) return;
        if (!restoringMode) settings.setLastCameraMode(mode);
        cancelPhotoTimer();
        hideQuickPopover();
        boolean prevPhoto = isPhotoMode;
        boolean prevSlowMo = isSlowMoMode;
        boolean prevTimeLapse = isTimeLapseMode;
        boolean prevMacro = isMacroMode;
        activeMode = mode;
        isTimeLapseMode = (mode == ModeSwitcherView.MODE_TIMELAPSE);
        isSlowMoMode = (mode == ModeSwitcherView.MODE_SLOMO);
        isCinematicMode = (mode == ModeSwitcherView.MODE_CINEMATIC);
        isPortraitMode = (mode == ModeSwitcherView.MODE_PORTRAIT);
        isMacroMode = (mode == ModeSwitcherView.MODE_MACRO);
        isPhotoMode = (mode == ModeSwitcherView.MODE_PHOTO || isPortraitMode || isMacroMode);
        boolean bokehActive = isCinematicMode || isPortraitMode;

        if (isMacroMode) {
            isFrontCamera = false;
            activeLensIsUltrawide = false;
        }

        cinematicManualSubject = false;
        lastSubjIsFace = false;
        rackFocusBadge.setVisibility(View.GONE);

        if (!bokehActive) {
            apertureDrawerVisible = false;
            apertureDrawer.setVisibility(View.GONE);
            focusOverlay.updateCinematicFaceBracket(false, 0.5f, 0.45f, 0.2f, 0.2f);
        }
        if (glEngine != null) {
            glEngine.setCinematicBokeh(bokehActive, settings.getCinematicFStop());
            glEngine.setCinematicSubject(lastSubjX, lastSubjY, lastSubjW, lastSubjH, false, false);
        }
        if (cameraController != null) {
            cameraController.setCinematicMode(bokehActive);
        }
        gridOverlay.setPhotoAspectFraming(isPhotoMode, settings.getPhotoAspectRatio());
        updateShutterAppearance();
        updateTopBarLabels();
        updateControlsPopoverState();
        updateBokehHintVisibility();
        boolean needReopen = (prevPhoto != isPhotoMode)
                || (prevSlowMo != isSlowMoMode)
                || (prevMacro != isMacroMode)
                || (prevTimeLapse != isTimeLapseMode && settings.getVideoResolution() == AppSettings.RES_4K);
        if (restoringMode) {
            // Pipeline belum ada; initCameraPipeline() akan memakai flag mode ini.
        } else if (needReopen) {
            reopenActiveCamera();
        } else {
            syncLivePhotoBufferState();
            scheduleGlassSync();
        }
    }

    private void updateStyleBarHighlights() {
        int cur = settings.getLeicaFilter();
        for (int i = 0; i < styleLabels.length; i++) {
            boolean active = (i == cur);
            if (styleLabels[i] != null) {
                styleLabels[i].setTextColor(active ? 0xFFFFD60A : 0xCCFFFFFF);
            }
            if (styleDots[i] != null) {
                styleDots[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            }
        }
    }

    private void toggleControlsPopover() {
        if (popoverVisible) {
            popoverVisible = false;
            quickPopover.setVisibility(View.GONE);
        }
        if (apertureDrawerVisible) {
            apertureDrawerVisible = false;
            apertureDrawer.setVisibility(View.GONE);
        }
        controlsPopoverVisible = !controlsPopoverVisible;
        if (controlsPopoverVisible) {
            proVisible = false;
            proDrawer.setVisibility(View.GONE);
            if (glEngine != null) glEngine.setFocusPeakingActive(false);
            if (lutDrawerVisible) {
                lutDrawerVisible = false;
                if (lutDrawer != null) lutDrawer.setVisibility(View.GONE);
            }
        }
        controlsPopover.setVisibility(controlsPopoverVisible ? View.VISIBLE : View.GONE);
        updateControlsPopoverState();
        updateStyleBarHighlights();
        updateTopBarLabels();
        bottomContainer.post(this::syncGlassRectsToGl);
    }

    private void updateControlsPopoverState() {
        if (ctrlFlashWrap == null) return;
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();

        int fm = settings.getFlashMode();
        boolean flashActive = (fm != AppSettings.FLASH_OFF);
        ctrlFlashIcon.setImageResource(fm == AppSettings.FLASH_ON ? R.drawable.ic_flash_on
                : (fm == AppSettings.FLASH_AUTO ? R.drawable.ic_flash_auto : R.drawable.ic_flash_off));
        styleCircleSlot(ctrlFlashWrap, ctrlFlashLbl, flashActive,
                fm == AppSettings.FLASH_ON ? "On" : (fm == AppSettings.FLASH_AUTO ? "Auto" : "Flash"), d, tint);

        int timerSec = settings.getPhotoTimerSeconds();
        styleCircleSlot(ctrlTimerWrap, ctrlTimerLbl, timerSec > 0,
                timerSec > 0 ? (timerSec + "s") : "Timer", d, tint);

        if (isPhotoMode) {
            String aspText = formatAspectLabel(settings.getPhotoAspectRatio());
            ctrlAspectCircle.setText(aspText);
            styleCircleSlot(ctrlAspectWrap, ctrlAspectLbl, settings.getPhotoAspectRatio() != AppSettings.ASPECT_4_3, "Aspect", d, tint);
        } else {
            boolean is4K = isEffective4K();
            ctrlAspectCircle.setText(is4K ? "4K" : "HD");
            styleCircleSlot(ctrlAspectWrap, ctrlAspectLbl, is4K, "Res", d, tint);
        }

        styleCircleSlot(ctrlGridWrap, ctrlGridLbl, settings.isGridEnabled(), "Grid", d, tint);
        styleCircleSlot(ctrlLevelWrap, ctrlLevelLbl, settings.isLevelerEnabled(), "Level", d, tint);
        styleCircleSlot(ctrlProWrap, ctrlProLbl, proVisible, "PRO", d, tint);

        // Contextual Row 3
        if (ctrlContextRow == null) return;
        ctrlContextRow.removeAllViews();
        if (isCinematicMode || isPortraitMode) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            final float[] fStops = {1.4f, 1.6f, 1.8f, 2.0f, 2.2f, 2.5f, 2.8f, 3.2f, 3.5f, 4.0f, 4.5f, 5.0f, 5.6f, 6.3f, 7.1f, 8.0f};
            String[] fLabels = new String[fStops.length];
            int bestIdx = 3;
            float bestDiff = 99f;
            float curF = settings.getCinematicFStop();
            for (int i = 0; i < fStops.length; i++) {
                fLabels[i] = String.format(Locale.US, "f/%.1f", fStops[i]);
                float df = Math.abs(fStops[i] - curF);
                if (df < bestDiff) {
                    bestDiff = df;
                    bestIdx = i;
                }
            }
            ProRulerSliderView fRuler = new ProRulerSliderView(this);
            fRuler.configure(fLabels, 2, 3, bestIdx);
            fRuler.setListener(new ProRulerSliderView.Listener() {
                @Override
                public void onValueChanged(int index, boolean fromUser) {
                    if (!fromUser) return;
                    float fStop = fStops[Math.max(0, Math.min(fStops.length - 1, index))];
                    settings.setCinematicFStop(fStop);
                    String txt = String.format(Locale.US, "f/%.1f", fStop);
                    aperturePillText.setText(" " + txt);
                    apertureDrawerLabel.setText(txt);
                    apertureSeekBar.setProgress(Math.max(0, Math.min(33, Math.round((fStop - 1.4f) / 0.2f))));
                    if (glEngine != null) glEngine.setCinematicBokeh(isCinematicMode || isPortraitMode, fStop);
                }

                @Override
                public void onInteractionChanged(boolean dragging) {}
            });
            ctrlContextRow.addView(fRuler, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else if (isSlowMoMode) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            int cur = settings.getSlowMoFactor();
            TextView c2 = makeGlassChip("Slo-Mo 2x");
            TextView c4 = makeGlassChip("Slo-Mo 4x");
            styleChip(c2, cur == 2, d);
            styleChip(c4, cur == 4, d);
            c2.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setSlowMoFactor(2);
                updateTopBarLabels();
                updateControlsPopoverState();
            });
            c4.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setSlowMoFactor(4);
                updateTopBarLabels();
                updateControlsPopoverState();
            });
            ctrlContextRow.addView(c2);
            ctrlContextRow.addView(c4);
        } else if (isTimeLapseMode) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            int cur = settings.getTimeLapseSpeed();
            int[] speeds = {5, 15, 30};
            for (int spd : speeds) {
                TextView ch = makeGlassChip("Lapse " + spd + "x");
                styleChip(ch, cur == spd, d);
                ch.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    settings.setTimeLapseSpeed(spd);
                    updateTopBarLabels();
                    updateControlsPopoverState();
                });
                ctrlContextRow.addView(ch);
            }
        } else if (!isPhotoMode) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            boolean isCineZoom = settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_CINEMATIC;
            TextView zNorm = makeGlassChip("Zoom Normal");
            TextView zCine = makeGlassChip("Cinematic Zoom");
            styleChip(zNorm, !isCineZoom, d);
            styleChip(zCine, isCineZoom, d);
            zNorm.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setZoomSpeed(AppSettings.ZOOM_SPEED_NORMAL);
                zoomController.setZoomSpeedMode(AppSettings.ZOOM_SPEED_NORMAL);
                updateTopBarLabels();
                updateQuickPopoverHighlights();
                updateControlsPopoverState();
            });
            zCine.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setZoomSpeed(AppSettings.ZOOM_SPEED_CINEMATIC);
                zoomController.setZoomSpeedMode(AppSettings.ZOOM_SPEED_CINEMATIC);
                updateTopBarLabels();
                updateQuickPopoverHighlights();
                updateControlsPopoverState();
            });
            ctrlContextRow.addView(zNorm);
            ctrlContextRow.addView(zCine);
        } else {
            ctrlContextRow.setVisibility(View.GONE);
        }
    }

    private void styleCircleSlot(FrameLayout wrap, TextView lbl, boolean active, String text, float d, float tint) {
        wrap.setBackground(LiquidGlassDrawable.pill(d, active, active, tint * 0.6f));
        lbl.setText(text);
        lbl.setTextColor(active ? 0xFFFFD60A : 0xCCFFFFFF);
    }

    private void scheduleGlassSync() {
        mainHandler.post(this::syncGlassRectsToGl);
    }

    private void syncGlassRectsToGl() {
        if (glEngine == null || surfaceView == null || surfaceView.getWidth() <= 0) return;
        float[] svPos = getUnrotatedPosInRoot(surfaceView);
        float svX = svPos[0];
        float svY = svPos[1];

        List<GlVideoEngine.GlassShape> list = new ArrayList<>();

        // When SettingsGlassSheet is open, devote live GL Liquid Glass refraction purely to it!
        if (settingsSheet != null && settingsSheet.getVisibility() == View.VISIBLE) {
            addViewGlass(list, settingsSheet.getGlassCardView(), svX, svY, dp(28), 0x00000000);
            glEngine.setGlassShapes(list.toArray(new GlVideoEngine.GlassShape[0]));
            return;
        }

        if (topArea != null && topArea.getVisibility() == View.VISIBLE) {
            addViewGlass(list, formatPill, svX, svY, -1f, 0x00000000);
            if (topRightRow != null && topRightRow.getVisibility() == View.VISIBLE) {
                if (aperturePill != null && aperturePill.getVisibility() == View.VISIBLE) {
                    addViewGlass(list, aperturePill, svX, svY, -1f, 0x44FFD60A);
                }
                if (btnLut != null && btnLut.getVisibility() == View.VISIBLE) {
                    int lutTint = (lutDrawerVisible || isAnyLutActive()) ? 0x44FFD60A : 0x00000000;
                    addViewGlass(list, btnLut, svX, svY, -1f, lutTint);
                }
                int flashTint = settings.getFlashMode() != AppSettings.FLASH_OFF ? 0x44FFD60A : 0x00000000;
                addViewGlass(list, btnFlash, svX, svY, -1f, flashTint);
                if (btnLivePhoto != null && btnLivePhoto.getVisibility() == View.VISIBLE) {
                    int liveTint = settings.isLivePhotoEnabled() ? 0x44FFD60A : 0x00000000;
                    addViewGlass(list, btnLivePhoto, svX, svY, -1f, liveTint);
                }
                addViewGlass(list, btnSettings, svX, svY, -1f, 0x00000000);
            }
            if (apertureDrawer != null && apertureDrawer.getVisibility() == View.VISIBLE) {
                addViewGlass(list, apertureDrawer, svX, svY, -1f, 0x00000000);
            }
            if (quickPopover != null && quickPopover.getVisibility() == View.VISIBLE) {
                addViewGlass(list, quickPopover, svX, svY, dp(20), 0x00000000);
            }
        }

        if (bottomContainer != null && bottomContainer.getVisibility() == View.VISIBLE) {
            if (proDrawer != null && proDrawer.getVisibility() == View.VISIBLE) {
                addViewGlass(list, proDrawer, svX, svY, dp(20), 0x00000000);
            }
            if (lutDrawer != null && lutDrawer.getVisibility() == View.VISIBLE) {
                addViewGlass(list, lutDrawer, svX, svY, dp(20), 0x00000000);
            }
            if (controlsPopover != null && controlsPopover.getVisibility() == View.VISIBLE) {
                addViewGlass(list, controlsPopover, svX, svY, dp(24), 0x00000000);
            }
            if (zoomWheel != null && zoomWheel.getVisibility() == View.VISIBLE && !zoomWheel.isWheelExpanded()) {
                android.graphics.RectF cr = zoomWheel.getCapsuleLocalRect();
                if (cr.width() > 4f && cr.height() > 4f) {
                    float[] zwPos = getUnrotatedPosInRoot(zoomWheel);
                    float l = zwPos[0] - svX + cr.left;
                    float t = zwPos[1] - svY + cr.top;
                    float r = zwPos[0] - svX + cr.right;
                    float b = zwPos[1] - svY + cr.bottom;
                    list.add(new GlVideoEngine.GlassShape(l, t, r, b, (b - t) * 0.5f, 0x00000000));
                }
            }
            if (btnControlsDots != null) {
                int ctrlTint = controlsPopoverVisible ? 0x48FFD60A : 0x00000000;
                addViewGlass(list, btnControlsDots, svX, svY, -1f, ctrlTint);
            }
            addViewGlass(list, flipBtn, svX, svY, -1f, 0x00000000);
            addViewGlass(list, modeSwitcher, svX, svY, -1f, 0x00000000);
        }

        if (gridOverlay != null) {
            float topSafe = 0f;
            if (formatPill != null && formatPill.getHeight() > 0) {
                float[] fpPos = getUnrotatedPosInRoot(formatPill);
                topSafe = fpPos[1] - svY + formatPill.getHeight();
            }
            float botSafe = 0f;
            if (zoomWheel != null && zoomWheel.getHeight() > 0) {
                float[] zwPos = getUnrotatedPosInRoot(zoomWheel);
                android.graphics.RectF cr = zoomWheel.getCapsuleLocalRect();
                botSafe = (cr.height() > 4f) ? (zwPos[1] - svY + cr.top) : (zwPos[1] - svY);
            } else if (shutterBtn != null && shutterBtn.getHeight() > 0) {
                float[] shPos = getUnrotatedPosInRoot(shutterBtn);
                botSafe = shPos[1] - svY;
            }
            gridOverlay.setVerticalSafeBounds(topSafe, botSafe);
        }

        glEngine.setGlassShapes(list.toArray(new GlVideoEngine.GlassShape[0]));
    }

    /**
     * Computes exact unrotated bounds inside rootLayout so rotated circular buttons (like flipBtn at 90/180/270 deg)
     * NEVER drift off-center from their live GL Liquid Glass circles!
     */
    private float[] getUnrotatedPosInRoot(View v) {
        float x = 0f;
        float y = 0f;
        View cur = v;
        while (cur != null && cur != rootLayout) {
            x += cur.getLeft() + cur.getTranslationX() - cur.getScrollX();
            y += cur.getTop() + cur.getTranslationY() - cur.getScrollY();
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return new float[]{x, y};
    }

    private void addViewGlass(List<GlVideoEngine.GlassShape> list, View v, float svX, float svY, float radiusPx, int tintArgb) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        float[] pos = getUnrotatedPosInRoot(v);
        float l = pos[0] - svX;
        float t = pos[1] - svY;
        float r = l + v.getWidth();
        float b = t + v.getHeight();
        float rad = radiusPx < 0f ? Math.min(r - l, b - t) * 0.5f : radiusPx;
        list.add(new GlVideoEngine.GlassShape(l, t, r, b, rad, tintArgb));
    }

    private LinearLayout buildQuickPopover(float density) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.setBackgroundColor(Color.TRANSPARENT);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        popRes1080 = makeGlassChip("1080p");
        popRes4K = makeGlassChip("4K");
        popFps24 = makeGlassChip("24 fps");
        popFps30 = makeGlassChip("30 fps");
        popFps60 = makeGlassChip("60 fps");
        row1.addView(popRes1080);
        row1.addView(popRes4K);
        row1.addView(popFps24);
        row1.addView(popFps30);
        row1.addView(popFps60);
        card.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = dp(8);
        row2.setLayoutParams(r2Lp);

        popStabOff = makeGlassChip("Stab Off");
        popStabGyro = makeGlassChip("Gyro EIS");
        popStabEis = makeGlassChip("HW EIS");
        popSpeedNorm = makeGlassChip("Zoom Norm");
        popSpeedCine = makeGlassChip("Zoom Cine");
        row2.addView(popStabOff);
        row2.addView(popStabGyro);
        row2.addView(popStabEis);
        row2.addView(popSpeedNorm);
        row2.addView(popSpeedCine);
        card.addView(row2);

        return card;
    }

    private TextView makeGlassChip(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(10.5f);
        tv.setSingleLine(true);
        tv.setTextColor(Color.WHITE);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(4), dp(8), dp(4), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        lp.setMargins(dp(2.5f), 0, dp(2.5f), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void hideQuickPopover() {
        boolean changed = false;
        if (popoverVisible) {
            popoverVisible = false;
            quickPopover.setVisibility(View.GONE);
            changed = true;
        }
        if (apertureDrawerVisible) {
            apertureDrawerVisible = false;
            apertureDrawer.setVisibility(View.GONE);
            changed = true;
        }
        if (controlsPopoverVisible) {
            controlsPopoverVisible = false;
            controlsPopover.setVisibility(View.GONE);
            changed = true;
        }
        if (lutDrawerVisible) {
            lutDrawerVisible = false;
            if (lutDrawer != null) lutDrawer.setVisibility(View.GONE);
            changed = true;
        }
        if (changed) {
            updateLutButtonState();
            scheduleGlassSync();
        }
    }

    private boolean isAnyLutActive() {
        if (settings == null) return false;
        boolean l1 = !LutManager.ID_OFF.equals(settings.getLut1Id()) && settings.getLut1Intensity() > 0;
        boolean l2 = !LutManager.ID_OFF.equals(settings.getLut2Id()) && settings.getLut2Intensity() > 0;
        return l1 || l2;
    }

    private void updateLutButtonState() {
        if (btnLut == null || settings == null) return;
        boolean l1 = !LutManager.ID_OFF.equals(settings.getLut1Id()) && settings.getLut1Intensity() > 0;
        boolean l2 = !LutManager.ID_OFF.equals(settings.getLut2Id()) && settings.getLut2Intensity() > 0;
        boolean both = l1 && l2;
        btnLut.setText(both ? "LUT+" : "LUT");
        btnLut.setTextColor((l1 || l2 || lutDrawerVisible) ? 0xFFFFD60A : Color.WHITE);
    }

    private void toggleLutDrawer() {
        if (popoverVisible) {
            popoverVisible = false;
            quickPopover.setVisibility(View.GONE);
        }
        if (apertureDrawerVisible) {
            apertureDrawerVisible = false;
            apertureDrawer.setVisibility(View.GONE);
        }
        if (controlsPopoverVisible) {
            controlsPopoverVisible = false;
            controlsPopover.setVisibility(View.GONE);
        }
        if (proVisible) {
            proVisible = false;
            proDrawer.setVisibility(View.GONE);
            if (glEngine != null) glEngine.setFocusPeakingActive(false);
        }
        lutDrawerVisible = !lutDrawerVisible;
        if (lutDrawer != null) {
            if (lutDrawerVisible && lutManager != null) {
                lutDrawer.setState(lutManager.getAllLuts(),
                        settings.getLut1Id(), settings.getLut1Intensity(),
                        settings.getLut2Id(), settings.getLut2Intensity());
            }
            lutDrawer.setVisibility(lutDrawerVisible ? View.VISIBLE : View.GONE);
        }
        updateLutButtonState();
        bottomContainer.post(this::syncGlassRectsToGl);
    }

    private void applyCurrentLutStack() {
        if (lutManager == null || settings == null) return;
        final String id1 = settings.getLut1Id();
        final float a1 = settings.getLut1Intensity() / 100.0f;
        final String id2 = settings.getLut2Id();
        final float a2 = settings.getLut2Intensity() / 100.0f;
        updateLutButtonState();
        lutExecutor.execute(() -> {
            byte[] composed = lutManager.composeStackRgba(id1, a1, id2, a2);
            activeComposedLutRgba = composed;
            GlVideoEngine eng = glEngine;
            if (eng != null) {
                eng.setComposedLutRgba(composed);
            }
        });
    }

    private void launchCubeFilePicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_IMPORT_LUT);
        } catch (Exception e) {
            Toast.makeText(this, "Tidak bisa membuka pemilih file: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT_LUT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            Toast.makeText(this, "Mengimport file .cube...", Toast.LENGTH_SHORT).show();
            lutExecutor.execute(() -> {
                try {
                    LutManager.LutEntry imported = lutManager.importCubeFromUri(uri);
                    List<LutManager.LutEntry> updatedCatalog = lutManager.getAllLuts();
                    mainHandler.post(() -> {
                        if (lutDrawer != null) {
                            lutDrawerVisible = true;
                            lutDrawer.setVisibility(View.VISIBLE);
                            lutDrawer.applyImportedLutToActiveSlot(updatedCatalog, imported.id);
                            bottomContainer.post(this::syncGlassRectsToGl);
                        }
                        Toast.makeText(MainActivity.this,
                                "LUT diimport: " + imported.name, Toast.LENGTH_SHORT).show();
                    });
                } catch (Exception ex) {
                    mainHandler.post(() -> Toast.makeText(MainActivity.this,
                            "Gagal import LUT: " + ex.getMessage(), Toast.LENGTH_LONG).show());
                }
            });
        }
    }

    private void wireTopActions() {
        formatPill.setOnClickListener(v -> {
            if (isRecording) return;
            formatPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (isPhotoMode || isSlowMoMode || isTimeLapseMode) {
                toggleControlsPopover();
                return;
            }
            if (controlsPopoverVisible) {
                controlsPopoverVisible = false;
                controlsPopover.setVisibility(View.GONE);
            }
            if (lutDrawerVisible) {
                lutDrawerVisible = false;
                if (lutDrawer != null) lutDrawer.setVisibility(View.GONE);
                updateLutButtonState();
            }
            popoverVisible = !popoverVisible;
            quickPopover.setVisibility(popoverVisible ? View.VISIBLE : View.GONE);
            updateQuickPopoverHighlights();
            topArea.post(this::syncGlassRectsToGl);
        });

        popRes1080.setOnClickListener(v -> {
            settings.setVideoResolution(AppSettings.RES_1080P);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
            updateControlsPopoverState();
            reopenActiveCamera();
        });
        popRes4K.setOnClickListener(v -> {
            if (!activeCameraSupports4K()) {
                Toast.makeText(this, "Kamera ini hanya mendukung 1080p", Toast.LENGTH_SHORT).show();
                return;
            }
            settings.setVideoResolution(AppSettings.RES_4K);
            if (settings.getVideoFps() == AppSettings.FPS_60) {
                settings.setVideoFps(AppSettings.FPS_30);
                Toast.makeText(this, "4K aktif di 30 fps", Toast.LENGTH_SHORT).show();
            }
            updateTopBarLabels();
            updateQuickPopoverHighlights();
            updateControlsPopoverState();
            reopenActiveCamera();
        });
        popFps24.setOnClickListener(v -> {
            settings.setVideoFps(AppSettings.FPS_24);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
            reopenActiveCamera();
        });
        popFps30.setOnClickListener(v -> {
            settings.setVideoFps(AppSettings.FPS_30);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
            reopenActiveCamera();
        });
        popFps60.setOnClickListener(v -> {
            if (!activeCameraSupports60Fps()) {
                Toast.makeText(this, "60 fps tidak didukung pada kamera ini", Toast.LENGTH_SHORT).show();
                return;
            }
            if (settings.getVideoResolution() == AppSettings.RES_4K) {
                settings.setVideoResolution(AppSettings.RES_1080P);
                Toast.makeText(this, "60 fps aktif di 1080p", Toast.LENGTH_SHORT).show();
            }
            settings.setVideoFps(AppSettings.FPS_60);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
            updateControlsPopoverState();
            reopenActiveCamera();
        });

        popStabOff.setOnClickListener(v -> applyStabMode(AppSettings.STAB_OFF));
        popStabGyro.setOnClickListener(v -> applyStabMode(AppSettings.STAB_GYRO_EIS));
        popStabEis.setOnClickListener(v -> {
            CameraProfile p = getSelectedProfile();
            if (p == null || !p.supportsHardwareEis) {
                Toast.makeText(this, "HW EIS tidak dibuka oleh ROM ini (tersedia di AOSP)", Toast.LENGTH_SHORT).show();
                return;
            }
            applyStabMode(AppSettings.STAB_HW_EIS);
        });

        popSpeedNorm.setOnClickListener(v -> {
            settings.setZoomSpeed(AppSettings.ZOOM_SPEED_NORMAL);
            zoomController.setZoomSpeedMode(AppSettings.ZOOM_SPEED_NORMAL);
            updateQuickPopoverHighlights();
            updateControlsPopoverState();
            updateTopBarLabels();
        });
        popSpeedCine.setOnClickListener(v -> {
            settings.setZoomSpeed(AppSettings.ZOOM_SPEED_CINEMATIC);
            zoomController.setZoomSpeedMode(AppSettings.ZOOM_SPEED_CINEMATIC);
            updateQuickPopoverHighlights();
            updateControlsPopoverState();
            updateTopBarLabels();
        });

        btnFlash.setOnClickListener(v -> {
            btnFlash.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            int next = (settings.getFlashMode() + 1) % (isPhotoMode ? 3 : 2);
            settings.setFlashMode(next);
            if (cameraController != null) cameraController.setFlashMode(next);
            updateTopBarLabels();
            updateControlsPopoverState();
        });

        btnSettings.setOnClickListener(v -> {
            btnSettings.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            showSettingsDialog();
        });
    }

    private void applyStabMode(int mode) {
        settings.setStabilizationMode(mode);
        gyroStabilizer.setEisActive(!isPhotoMode && mode == AppSettings.STAB_GYRO_EIS);
        if (cameraController != null) cameraController.setHardwareEis(mode == AppSettings.STAB_HW_EIS);
        updateQuickPopoverHighlights();
        updateTopBarLabels();
    }

    private void updateQuickPopoverHighlights() {
        if (popRes1080 == null) return;
        float d = getResources().getDisplayMetrics().density;
        boolean can4K = activeCameraSupports4K();
        boolean can60 = activeCameraSupports60Fps();
        boolean eff4K = isEffective4K();
        int effFps = getEffectiveVideoFps();

        popRes4K.setVisibility(can4K ? View.VISIBLE : View.GONE);
        popFps60.setVisibility(can60 ? View.VISIBLE : View.GONE);

        styleChip(popRes1080, !eff4K, d);
        styleChip(popRes4K, eff4K, d);
        styleChip(popFps24, effFps == AppSettings.FPS_24, d);
        styleChip(popFps30, effFps == AppSettings.FPS_30, d);
        styleChip(popFps60, effFps == AppSettings.FPS_60, d);
        styleChip(popStabOff, settings.getStabilizationMode() == AppSettings.STAB_OFF, d);
        styleChip(popStabGyro, settings.getStabilizationMode() == AppSettings.STAB_GYRO_EIS, d);
        styleChip(popStabEis, settings.getStabilizationMode() == AppSettings.STAB_HW_EIS, d);
        styleChip(popSpeedNorm, settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_NORMAL, d);
        styleChip(popSpeedCine, settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_CINEMATIC, d);
    }

    private void styleChip(TextView tv, boolean active, float density) {
        tv.setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
        tv.setBackground(LiquidGlassDrawable.pill(density, active, active, settings.getLiquidGlassTint()));
    }

    private void setCameraChromeVisible(boolean visible) {
        int vis = visible ? View.VISIBLE : View.INVISIBLE;
        if (topArea != null) topArea.setVisibility(vis);
        if (bottomContainer != null) bottomContainer.setVisibility(vis);
        if (gridOverlay != null) gridOverlay.setVisibility(vis);
        if (focusOverlay != null) focusOverlay.setVisibility(vis);
    }

    private void showSettingsDialog() {
        if (rootLayout == null) return;
        cancelPhotoTimer();
        hideQuickPopover();
        stopLivePhotoBufferSync();
        if (settingsSheet != null) {
            rootLayout.removeView(settingsSheet);
            settingsSheet = null;
        }

        // Hide camera overlays cleanly so NOTHING bleeds through behind the Liquid Glass Settings sheet!
        setCameraChromeVisible(false);

        String ver = getAppVersionName();
        String lensSummary = cameraSet != null
                ? "Main: ID " + (cameraSet.mainBack != null ? cameraSet.mainBack.cameraId : "-")
                + "  •  UW: ID " + (cameraSet.ultrawideBack != null ? cameraSet.ultrawideBack.cameraId : "N/A")
                + "  •  Macro: " + (cameraSet.macroBack != null ? ("ID " + cameraSet.macroBack.cameraId) : "2x Digital")
                + "\n60fps: " + (cameraSet.mainBack != null && cameraSet.mainBack.supports60Fps ? "1080p 60" : "30 max")
                + "  •  HW EIS: " + (cameraSet.mainBack != null && cameraSet.mainBack.supportsHardwareEis ? "Didukung" : "Gyro-EIS")
                : "Redmi Note 8 (ginkgo)";
        CameraProfile mainP = cameraSet != null ? cameraSet.mainBack : null;
        boolean supports48Mp = mainP != null && mainP.supportsHighResPhoto();
        File crashFile = getExternalFilesDir(null) != null ? new File(getExternalFilesDir(null), "last_crash.txt") : null;
        boolean hasCrash = crashFile != null && crashFile.exists();

        settingsSheet = new SettingsGlassSheet(
                this,
                settings,
                ver,
                lensSummary,
                supports48Mp,
                hasCrash,
                new SettingsGlassSheet.Callbacks() {
                    @Override
                    public void onLiquidGlassTintChanged(float tintLevel) {
                        if (glEngine != null) glEngine.setLiquidGlassTint(tintLevel);
                        updateQuickPopoverHighlights();
                        updateControlsPopoverState();
                    }

                    @Override
                    public void onTimerChanged(int seconds) {
                        updateTopBarLabels();
                        updateControlsPopoverState();
                    }

                    @Override
                    public void onAspectRatioChanged(int aspect) {
                        gridOverlay.setPhotoAspectFraming(isPhotoMode, aspect);
                        updateTopBarLabels();
                        updateControlsPopoverState();
                    }

                    @Override
                    public void onGridToggled(boolean enabled) {
                        gridOverlay.setShowGrid(enabled);
                        updateControlsPopoverState();
                    }

                    @Override
                    public void onLevelerToggled(boolean enabled) {
                        gridOverlay.setShowLeveler(enabled);
                        updateControlsPopoverState();
                    }

                    @Override
                    public void onMirrorFrontToggled(boolean enabled) {
                        if (glEngine != null) glEngine.setFrontPreviewMirror(enabled);
                    }

                    @Override
                    public void onWatermarkToggled(boolean enabled) {
                        updateTopBarLabels();
                        updateControlsPopoverState();
                    }

                    @Override
                    public void onRawPhotoToggled(boolean enabled) {
                        updateTopBarLabels();
                        if (isPhotoMode) reopenActiveCamera();
                    }

                    @Override
                    public void onHighRes48Toggled(boolean enabled) {
                        updateTopBarLabels();
                        if (isPhotoMode) reopenActiveCamera();
                    }

                    @Override
                    public void onCrashLogRequested() {
                        if (crashFile == null || !crashFile.exists()) return;
                        try {
                            String txt = new String(Files.readAllBytes(crashFile.toPath()), StandardCharsets.UTF_8);
                            new AlertDialog.Builder(MainActivity.this, android.R.style.Theme_Material_Dialog_Alert)
                                    .setTitle("Last Crash Log")
                                    .setMessage(txt)
                                    .setPositiveButton("OK", null)
                                    .setNegativeButton("Hapus", (d2, w2) -> crashFile.delete())
                                    .show();
                        } catch (Exception ignored) {
                        }
                    }

                    @Override
                    public void onDismissed() {
                        if (settingsSheet != null && rootLayout != null) {
                            rootLayout.removeView(settingsSheet);
                            settingsSheet = null;
                        }
                        setCameraChromeVisible(true);
                        syncLivePhotoBufferState();
                        scheduleGlassSync();
                    }
                });

        rootLayout.addView(settingsSheet, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        settingsSheet.showAnimated(this::syncGlassRectsToGl);
        settingsSheet.post(this::syncGlassRectsToGl);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (settingsSheet != null && settingsSheet.getVisibility() == View.VISIBLE) {
            settingsSheet.dismiss();
            return;
        }
        if (timerRemainingSec > 0) {
            cancelPhotoTimer();
            return;
        }
        if (popoverVisible || apertureDrawerVisible || controlsPopoverVisible || lutDrawerVisible) {
            hideQuickPopover();
            return;
        }
        super.onBackPressed();
    }

    private String getAppVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.8.9";
        }
    }

    private static String formatAspectLabel(int aspect) {
        if (aspect == AppSettings.ASPECT_16_9) return "16:9";
        if (aspect == AppSettings.ASPECT_1_1) return "1:1";
        return "4:3";
    }

    private void setupGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                if (!isFrontCamera) {
                    zoomController.scaleByFactor(detector.getScaleFactor());
                }
                return true;
            }
        });

        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (popoverVisible || apertureDrawerVisible || controlsPopoverVisible || lutDrawerVisible) {
                    hideQuickPopover();
                    return true;
                }
                triggerFocusAt(e.getX(), e.getY(), false);
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                hideQuickPopover();
                surfaceView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                triggerFocusAt(e.getX(), e.getY(), true);
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (isRecording || e1 == null || e2 == null || draggingEv) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > Math.abs(dy) * 1.4f && Math.abs(dx) > dp(52) && Math.abs(velocityX) > 220f) {
                    int next = activeMode + (dx < 0 ? 1 : -1);
                    if (next >= 0 && next < ModeSwitcherView.MODE_COUNT) {
                        surfaceView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        modeSwitcher.setMode(next, true);
                        applyModeSwitch(next);
                        return true;
                    }
                }
                return false;
            }
        });

        surfaceView.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
            if (!scaleDetector.isInProgress()) {
                gestureDetector.onTouchEvent(event);
            }

            if (event.getPointerCount() == 1 && focusOverlay.isReticleVisible() && !scaleDetector.isInProgress()) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        draggingEv = false;
                        evDragStartY = event.getY();
                        evDragStartX = event.getX();
                        evDragStartIndex = cameraController != null ? cameraController.getEvIndex() : 0;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        // Project the drag onto the user's "up" axis (follows landscape rotation)
                        double thRad = Math.toRadians(uiRotCurrent);
                        float dy = (float) ((event.getX() - evDragStartX) * Math.sin(thRad)
                                + (evDragStartY - event.getY()) * Math.cos(thRad));
                        if (Math.abs(dy) > dp(14)) draggingEv = true;
                        if (draggingEv && cameraController != null) {
                            CameraProfile p = getSelectedProfile();
                            if (p != null) {
                                int span = Math.max(1, p.evRange.getUpper() - p.evRange.getLower());
                                int deltaEv = Math.round((dy / dp(140)) * (span * 0.5f));
                                int targetEv = Math.max(p.evRange.getLower(), Math.min(p.evRange.getUpper(), evDragStartIndex + deltaEv));
                                cameraController.setEvIndex(targetEv);
                                float norm = targetEv / (float) Math.max(1, Math.abs(p.evRange.getUpper()));
                                focusOverlay.updateEvNormalized(norm);
                            }
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        draggingEv = false;
                        break;
                }
            }
            return true;
        });
    }

    private void triggerFocusAt(float x, float y, boolean lock) {
        if (cameraController == null || surfaceView.getWidth() <= 0 || surfaceView.getHeight() <= 0) return;
        float nx = x / surfaceView.getWidth();
        float ny = y / surfaceView.getHeight();
        cameraController.triggerTapFocus(nx, ny, lock);

        if ((isCinematicMode || isPortraitMode) && glEngine != null) {
            cinematicManualSubject = true;
            lastSubjX = nx;
            lastSubjY = ny;
            lastSubjW = 0.28f;
            lastSubjH = 0.24f;
            lastSubjIsFace = false;
            glEngine.setCinematicSubject(nx, ny, 0.28f, 0.24f, false, true);
            focusOverlay.updateCinematicFaceBracket(false, nx, ny, 0.28f, 0.24f);
            rackFocusBadge.setVisibility(View.VISIBLE);
            updateBokehHintVisibility();
        }

        CameraProfile p = getSelectedProfile();
        float normEv = 0f;
        if (p != null && p.evRange.getUpper() > 0) {
            normEv = cameraController.getEvIndex() / (float) p.evRange.getUpper();
        }
        focusOverlay.showFocus(x, y, lock, normEv);
        badgeAeAfLock.setVisibility(lock ? View.VISIBLE : View.GONE);
    }

    private void setupOrientationListener() {
        orientationListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;
                // Wide hysteresis dead-zones prevent flat-table sideways jitter on zoom pills!
                int snapped = deviceRotationDeg;
                if (orientation >= 335 || orientation < 25) snapped = 0;
                else if (orientation >= 65 && orientation < 115) snapped = 90;
                else if (orientation >= 155 && orientation < 205) snapped = 180;
                else if (orientation >= 245 && orientation < 295) snapped = 270;

                if (snapped != deviceRotationDeg) {
                    deviceRotationDeg = snapped;
                    float uiRot = (360 - snapped) % 360;
                    if (uiRot > 180) uiRot -= 360;
                    zoomWheel.setIconRotation(uiRot);
                    uiRotCurrent = uiRot;
                    focusOverlay.setUiRotationDegrees(uiRot);
                    gridOverlay.setDeviceOrientationDegrees(uiRot);
                    flipBtn.animate().rotation(uiRot).setDuration(180).start();
                    thumbBtn.animate().rotation(uiRot).setDuration(180).start();
                }
            }
        };
    }

    private void updateBokehHintVisibility() {
        if (bokehHintBadge == null) return;
        boolean bokehMode = isCinematicMode || isPortraitMode;
        boolean hasSubject = lastSubjIsFace || cinematicManualSubject;
        boolean show = bokehMode && !hasSubject && !isRecording;
        bokehHintBadge.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void updateTopBarLabels() {
        int fm = settings.getFlashMode();
        if (fm == AppSettings.FLASH_ON) {
            btnFlash.setImageResource(R.drawable.ic_flash_on);
        } else if (fm == AppSettings.FLASH_AUTO) {
            btnFlash.setImageResource(R.drawable.ic_flash_auto);
        } else {
            btnFlash.setImageResource(R.drawable.ic_flash_off);
        }

        if (btnLivePhoto != null) {
            btnLivePhoto.setVisibility(isPhotoMode ? View.VISIBLE : View.GONE);
            btnLivePhoto.setImageResource(settings.isLivePhotoEnabled()
                    ? R.drawable.ic_live_photo_on : R.drawable.ic_live_photo_off);
        }

        if (isTimeLapseMode) {
            formatPill.setText("LAPSE · " + settings.getTimeLapseSpeed() + "x");
        } else if (isSlowMoMode) {
            CameraProfile p = getSelectedProfile();
            int capFps = (cameraController != null) ? cameraController.getActiveCaptureFps()
                    : (p != null ? p.slowMoCaptureFps : 30);
            if (capFps >= 60) {
                String resTag = (p != null && p.bestSlowMoSize != null && p.bestSlowMoSize.getWidth() <= 1300)
                        ? "720p" : "1080p";
                formatPill.setText("SLO-MO · " + resTag + " " + capFps);
            } else {
                formatPill.setText("SLO-MO · " + settings.getSlowMoFactor() + "x");
            }
        } else if (isMacroMode) {
            String lensTag = (cameraSet != null && cameraSet.hasMacroLens() && !isFrontCamera) ? "2MP" : "2x";
            String asp = formatAspectLabel(settings.getPhotoAspectRatio());
            String tmr = settings.getPhotoTimerSeconds() > 0 ? (" · " + settings.getPhotoTimerSeconds() + "s") : "";
            formatPill.setText("MACRO · " + lensTag + " · " + asp + tmr);
        } else if (isPortraitMode) {
            String asp = formatAspectLabel(settings.getPhotoAspectRatio());
            String tmr = settings.getPhotoTimerSeconds() > 0 ? (" · " + settings.getPhotoTimerSeconds() + "s") : "";
            formatPill.setText("PORTRAIT · " + asp + tmr);
        } else if (isPhotoMode) {
            String mp = settings.isHighRes48MpEnabled() ? "48MP" : "12MP";
            String asp = " · " + formatAspectLabel(settings.getPhotoAspectRatio());
            String raw = settings.isRawPhotoEnabled() ? " · RAW" : "";
            String tmr = settings.getPhotoTimerSeconds() > 0 ? (" · " + settings.getPhotoTimerSeconds() + "s") : "";
            formatPill.setText(mp + asp + raw + tmr);
        } else if (isCinematicMode) {
            String res = isEffective4K() ? "4K" : "1080p";
            String fps = String.valueOf(getEffectiveVideoFps());
            formatPill.setText("CINE · " + res + " · " + fps);
        } else {
            String res = isEffective4K() ? "4K" : "1080p";
            String fps = String.valueOf(getEffectiveVideoFps());
            formatPill.setText(res + " · " + fps);
        }

        boolean bokehMode = isCinematicMode || isPortraitMode;
        aperturePill.setVisibility(bokehMode ? View.VISIBLE : View.GONE);
        if (!bokehMode) {
            apertureDrawer.setVisibility(View.GONE);
            rackFocusBadge.setVisibility(View.GONE);
        }
        updateBokehHintVisibility();

        scheduleGlassSync();
    }

    private void updateShutterAppearance() {
        GradientDrawable inner = new GradientDrawable();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) shutterInner.getLayoutParams();
        if (isPhotoMode) {
            inner.setShape(GradientDrawable.OVAL);
            inner.setColor(Color.WHITE);
            lp.width = dp(58);
            lp.height = dp(58);
        } else if (isRecording) {
            inner.setShape(GradientDrawable.RECTANGLE);
            inner.setCornerRadius(dp(9));
            inner.setColor(0xFFFF3B30);
            lp.width = dp(28);
            lp.height = dp(28);
        } else {
            inner.setShape(GradientDrawable.OVAL);
            inner.setColor(0xFFFF3B30);
            lp.width = dp(58);
            lp.height = dp(58);
        }
        shutterInner.setLayoutParams(lp);
        shutterInner.setBackground(inner);
    }

    private void refreshGalleryThumbnail() {
        new Thread(() -> {
            List<MediaItem> items = MediaStoreHelper.queryCineZoomMedia(this);
            Bitmap bmp = null;
            if (!items.isEmpty()) {
                MediaItem latest = items.get(0);
                try {
                    bmp = getContentResolver().loadThumbnail(latest.uri, new Size(160, 160), null);
                } catch (Exception ignored) {
                }
            }
            final Bitmap finalBmp = bmp;
            mainHandler.post(() -> {
                if (finalBmp != null) {
                    thumbBtn.setImageBitmap(finalBmp);
                } else {
                    thumbBtn.setImageDrawable(null);
                }
            });
        }).start();
    }

    private boolean hasRequiredPermissions() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestRequiredPermissions() {
        List<String> perms = new ArrayList<>();
        perms.add(Manifest.permission.CAMERA);
        perms.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.READ_MEDIA_IMAGES);
            perms.add(Manifest.permission.READ_MEDIA_VIDEO);
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        requestPermissions(perms.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_PERMS) {
            if (hasRequiredPermissions()) {
                initCameraPipeline();
            } else {
                Toast.makeText(this, getString(R.string.perm_needed), Toast.LENGTH_LONG).show();
            }
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
