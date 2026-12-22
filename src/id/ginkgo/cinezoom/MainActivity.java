package id.ginkgo.cinezoom;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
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
import android.widget.Switch;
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

import id.ginkgo.cinezoom.camera.CameraController;
import id.ginkgo.cinezoom.camera.LensDiscovery;
import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.gl.GyroStabilizer;
import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.media.VideoRecorder;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.MediaItem;
import id.ginkgo.cinezoom.ui.FocusOverlayView;
import id.ginkgo.cinezoom.ui.GridOverlayView;
import id.ginkgo.cinezoom.ui.LiquidGlassDrawable;
import id.ginkgo.cinezoom.ui.ModeSwitcherView;
import id.ginkgo.cinezoom.ui.ProDrawerView;
import id.ginkgo.cinezoom.ui.SettingsGlassSheet;
import id.ginkgo.cinezoom.ui.ZoomWheelView;
import id.ginkgo.cinezoom.zoom.SmoothZoomController;

public class MainActivity extends Activity implements CameraController.Callback, SmoothZoomController.Listener {
    private static final int REQ_PERMS = 101;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private AppSettings settings;
    private LensDiscovery.DeviceCameraSet cameraSet;
    private GyroStabilizer gyroStabilizer;
    private GlVideoEngine glEngine;
    private CameraController cameraController;
    private SmoothZoomController zoomController;
    private VideoRecorder videoRecorder;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private GridOverlayView gridOverlay;
    private FocusOverlayView focusOverlay;
    private View shutterFlashOverlay;
    private ZoomWheelView zoomWheel;
    private ProDrawerView proDrawer;
    private ModeSwitcherView modeSwitcher;
    private SettingsGlassSheet settingsSheet;

    // iOS 27 Liquid Glass Top Islands + Format Popover + Bottom 6-Dot Controls Popover
    private TextView formatPill;
    private LinearLayout rightIsland;
    private LinearLayout quickPopover;
    private LinearLayout controlsPopover;
    private LinearLayout aperturePill;
    private TextView aperturePillText;
    private LinearLayout apertureDrawer;
    private TextView apertureDrawerLabel;
    private SeekBar apertureSeekBar;
    private TextView rackFocusBadge;
    private TextView leicaPill;
    private LinearLayout leicaStrip;
    private TextView[] leicaChips = new TextView[5];
    private TextView[] ctrlLeicaChips = new TextView[5];
    private TextView ctrlGridChip, ctrlLevelChip, ctrlWmChip, ctrlProChip, ctrlSettingsChip;
    private LinearLayout ctrlSpeedRow;
    private TextView popRes1080, popRes4K, popFps24, popFps30, popStabOff, popStabGyro, popStabEis, popSpeedNorm, popSpeedCine;
    private ImageView btnFlash;
    private TextView btnPro;
    private ImageView btnSettings;

    // Center dynamic status badges
    private TextView badgeRecTimer, badgeLens, badgeAeAfLock;

    // Bottom Capture Row (Thumbnail | Shutter | iOS 27 6-Dot Controls | Flip)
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
    private boolean cinematicManualSubject = false;
    private boolean apertureDrawerVisible = false;
    private boolean leicaStripVisible = false;
    private boolean controlsPopoverVisible = false;
    private float lastSubjX = 0.5f, lastSubjY = 0.45f, lastSubjW = 0.28f, lastSubjH = 0.24f;
    private boolean lastSubjIsFace = false;
    private boolean isFrontCamera = false;
    private boolean activeLensIsUltrawide = false;
    private boolean isRecording = false;
    private boolean proVisible = false;
    private boolean popoverVisible = false;
    private boolean cameraSurfaceReady = false;

    private long recStartUptimeMs = 0L;
    private int deviceRotationDeg = 0;
    private OrientationEventListener orientationListener;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private boolean draggingEv = false;
    private float evDragStartY = 0f;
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
        gyroStabilizer = new GyroStabilizer(this);
        zoomController = new SmoothZoomController(this);
        videoRecorder = new VideoRecorder(this);

        buildUi();
        setupGestures();
        setupOrientationListener();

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
        if (isRecording) {
            stopRecordingSync();
        }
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
        if (activeLensIsUltrawide && cameraSet.ultrawideBack != null) return cameraSet.ultrawideBack;
        return cameraSet.mainBack;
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

        boolean useUw = !isFrontCamera && activeLensIsUltrawide && cameraSet.hasUltrawide();
        zoomController.configure(!isFrontCamera && cameraSet.hasUltrawide(), cameraSet.ultrawideZoomLabel, p.maxZoomRatio);
        zoomWheel.configure(!isFrontCamera && cameraSet.hasUltrawide(), cameraSet.ultrawideZoomLabel, p.maxZoomRatio);
        zoomWheel.setVisibility(isFrontCamera ? View.INVISIBLE : View.VISIBLE);

        float initGlobal = useUw ? cameraSet.ultrawideZoomLabel : Math.max(1.0f, zoomController.getCurrentGlobalZoom());
        if (isFrontCamera) initGlobal = 1.0f;
        zoomController.snapToZoom(initGlobal);
        float localZoom = useUw ? Math.max(1.0f, initGlobal / cameraSet.ultrawideZoomLabel) : Math.max(1.0f, initGlobal);

        int stabMode = settings.getStabilizationMode();
        boolean hwEis = !isPhotoMode && stabMode == AppSettings.STAB_HW_EIS && p.supportsHardwareEis;
        gyroStabilizer.setEisActive(!isPhotoMode && stabMode == AppSettings.STAB_GYRO_EIS);
        boolean bokehActive = isCinematicMode || isPortraitMode;
        glEngine.setCinematicBokeh(bokehActive, settings.getCinematicFStop());
        glEngine.setLeicaFilter(settings.getLeicaFilter());
        glEngine.setLiquidGlassTint(settings.getLiquidGlassTint());
        glEngine.setAppliedIspGlobalZoom(initGlobal);
        cameraController.setCinematicMode(bokehActive);
        if (!bokehActive) {
            focusOverlay.updateCinematicFaceBracket(false, 0.5f, 0.45f, 0.2f, 0.2f);
        }

        // Keep preview at 1080p for silky 60fps UI & smooth zoom even when 4K is selected
        boolean use4K = !isPhotoMode && !isSlowMoMode && !isTimeLapseMode && isRecording
                && settings.getVideoResolution() == AppSettings.RES_4K
                && p.supports4KVideo && !useUw && !isFrontCamera;
        int openFps = (isSlowMoMode || isTimeLapseMode) ? AppSettings.FPS_30 : settings.getVideoFps();
        cameraController.openCamera(
                p,
                isPhotoMode,
                localZoom,
                openFps,
                use4K,
                hwEis,
                settings.isRawPhotoEnabled(),
                settings.isHighRes48MpEnabled(),
                settings.getFlashMode()
        );
        updateLensBadge();
    }

    // ==================== SmoothZoomController.Listener ====================

    @Override
    public void onZoomUpdated(float globalZoom, boolean wantUltrawide, float lensZoomRatio) {
        zoomWheel.setCurrentZoom(globalZoom);
        if (isFrontCamera || cameraController == null || cameraSet == null) return;

        if (glEngine != null) {
            glEngine.setLiveGlobalZoom(globalZoom);
        }

        if (wantUltrawide != activeLensIsUltrawide && cameraSet.hasUltrawide()) {
            activeLensIsUltrawide = wantUltrawide;
            CameraProfile targetProfile = wantUltrawide ? cameraSet.ultrawideBack : cameraSet.mainBack;
            if (glEngine != null) {
                glEngine.beginLensTransition(globalZoom);
            }
            cameraController.swapLens(targetProfile, lensZoomRatio);
            proDrawer.configureFromProfile(targetProfile);
            updateLensBadge();
        } else {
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
            updateLensBadge();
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
            } else {
                lastSubjX = 0.5f;
                lastSubjY = 0.45f;
                lastSubjW = 0.34f;
                lastSubjH = 0.32f;
            }
            if (glEngine != null) {
                glEngine.setCinematicSubject(lastSubjX, lastSubjY, lastSubjW, lastSubjH, hasFace);
            }
            mainHandler.post(() -> focusOverlay.updateCinematicFaceBracket(hasFace && !cinematicManualSubject, normX, normY, normW, normH));
        }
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
        if (isPhotoMode) {
            triggerShutterFlash();
            if (cameraController != null) {
                PhotoPostProcessor.PhotoMeta meta = new PhotoPostProcessor.PhotoMeta();
                meta.isUltrawide = activeLensIsUltrawide;
                meta.portraitBokeh = isPortraitMode;
                meta.portraitFStop = settings.getCinematicFStop();
                meta.subjectNormX = lastSubjX;
                meta.subjectNormY = lastSubjY;
                meta.subjectNormW = lastSubjW;
                meta.subjectNormH = lastSubjH;
                meta.isFaceTracked = lastSubjIsFace;
                meta.leicaFilter = settings.getLeicaFilter();
                meta.leicaWatermark = settings.isLeicaWatermarkEnabled();
                cameraController.capturePhoto(deviceRotationDeg, meta);
            }
        } else {
            if (isRecording) {
                stopRecording();
            } else {
                startRecording();
            }
        }
    }

    private void startRecording() {
        if (isRecording || glEngine == null || cameraSet == null) return;
        CameraProfile p = getSelectedProfile();
        if (p == null) return;

        boolean use4K = !isSlowMoMode && !isTimeLapseMode
                && settings.getVideoResolution() == AppSettings.RES_4K
                && p.supports4KVideo && !activeLensIsUltrawide;
        int recW = use4K ? 2160 : 1080;
        int recH = use4K ? 3840 : 1920;
        int fps = (isSlowMoMode || isTimeLapseMode) ? AppSettings.FPS_30 : settings.getVideoFps();

        int orientHint = (deviceRotationDeg == 90 || deviceRotationDeg == 270) ? deviceRotationDeg : 0;
        boolean wantAudio = !isSlowMoMode && !isTimeLapseMode
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

        int tlStride = isTimeLapseMode ? settings.getTimeLapseSpeed() : 1;
        float sloScale = isSlowMoMode ? (float) settings.getSlowMoFactor() : 1.0f;

        try {
            Surface encSurface = videoRecorder.start(recW, recH, fps, settings.getVideoCodec(), orientHint, wantAudio);
            int actualW = videoRecorder.getActualWidth();
            int actualH = videoRecorder.getActualHeight();
            glEngine.attachEncoderSurface(encSurface, actualW, actualH, fps,
                    videoRecorder.getRecordStartNs(), tlStride, sloScale, () -> videoRecorder.drainVideo(false));

            isRecording = true;
            recStartUptimeMs = SystemClock.uptimeMillis();

            if (!settings.isAutoSwitchLensWhileRecording() && !isFrontCamera) {
                zoomController.setSingleLensLock(true, activeLensIsUltrawide);
            }

            badgeRecTimer.setVisibility(View.VISIBLE);
            badgeLens.setVisibility(View.GONE);
            mainHandler.post(recTimerTick);
            updateShutterAppearance();
            setControlsEnabledWhileRecording(false);
        } catch (Exception e) {
            Toast.makeText(this, "Gagal mulai rekam: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void stopRecording() {
        if (!isRecording) return;
        isRecording = false;
        mainHandler.removeCallbacks(recTimerTick);
        badgeRecTimer.setVisibility(View.GONE);
        badgeLens.setVisibility(View.VISIBLE);
        zoomController.setSingleLensLock(false, activeLensIsUltrawide);
        updateShutterAppearance();
        setControlsEnabledWhileRecording(true);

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
        badgeLens.setVisibility(View.VISIBLE);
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
        modeSwitcher.setEnabled(enabled);
        modeSwitcher.setAlpha(enabled ? 1f : 0.35f);
        flipBtn.setEnabled(enabled);
        flipBtn.setAlpha(enabled ? 1f : 0.35f);
        if (btnControlsDots != null) {
            btnControlsDots.setEnabled(enabled);
            btnControlsDots.setAlpha(enabled ? 1f : 0.35f);
        }
        formatPill.setEnabled(enabled);
        formatPill.setAlpha(enabled ? 1f : 0.5f);
        btnSettings.setEnabled(enabled);
        btnSettings.setAlpha(enabled ? 1f : 0.35f);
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

        // 2. Hairline Grid + Horizon Leveler Overlay
        gridOverlay = new GridOverlayView(this);
        gridOverlay.setShowGrid(settings.isGridEnabled());
        gridOverlay.setShowLeveler(settings.isLevelerEnabled());
        root.addView(gridOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 3. Tap-to-Focus + EV Sun Slider Overlay
        focusOverlay = new FocusOverlayView(this);
        root.addView(focusOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. Shutter flash effect overlay
        shutterFlashOverlay = new View(this);
        shutterFlashOverlay.setBackgroundColor(Color.WHITE);
        shutterFlashOverlay.setVisibility(View.GONE);
        root.addView(shutterFlashOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 5. iOS 27 Floating Top Liquid Glass Islands
        LinearLayout topArea = new LinearLayout(this);
        topArea.setOrientation(LinearLayout.VERTICAL);
        topArea.setPadding(dp(14), dp(38), dp(14), dp(8));

        FrameLayout topBar = new FrameLayout(this);
        topBar.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Left Liquid Glass Island: Format Pill ("1080p · 30" / "4K · 30")
        formatPill = new TextView(this);
        formatPill.setText("1080p · 30");
        formatPill.setTextColor(Color.WHITE);
        formatPill.setTextSize(12.5f);
        formatPill.setTypeface(null, android.graphics.Typeface.BOLD);
        formatPill.setGravity(Gravity.CENTER);
        formatPill.setPadding(dp(14), dp(8), dp(14), dp(8));
        formatPill.setBackgroundColor(Color.TRANSPARENT);
        topBar.addView(formatPill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(36), Gravity.START | Gravity.CENTER_VERTICAL));

        // Center Dynamic Island Pill (REC timer or subtle active lens)
        LinearLayout centerPillBox = new LinearLayout(this);
        centerPillBox.setOrientation(LinearLayout.HORIZONTAL);
        centerPillBox.setGravity(Gravity.CENTER);

        badgeRecTimer = new TextView(this);
        badgeRecTimer.setText("REC  00:00");
        badgeRecTimer.setTextColor(Color.WHITE);
        badgeRecTimer.setTextSize(12f);
        badgeRecTimer.setTypeface(null, android.graphics.Typeface.BOLD);
        badgeRecTimer.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable recBg = new GradientDrawable();
        recBg.setColor(0xE6FF3B30);
        recBg.setCornerRadius(dp(18));
        badgeRecTimer.setBackground(recBg);
        badgeRecTimer.setVisibility(View.GONE);

        badgeLens = new TextView(this);
        badgeLens.setText("1x · v" + getAppVersionName());
        badgeLens.setTextColor(0xEBFFFFFF);
        badgeLens.setTextSize(11f);
        badgeLens.setPadding(dp(12), dp(6), dp(12), dp(6));
        badgeLens.setBackgroundColor(Color.TRANSPARENT);

        centerPillBox.addView(badgeRecTimer);
        centerPillBox.addView(badgeLens);
        topBar.addView(centerPillBox, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Right Liquid Glass Island: Flash + PRO + Settings (live GL QWEA0 Liquid Glass behind!)
        rightIsland = new LinearLayout(this);
        rightIsland.setOrientation(LinearLayout.HORIZONTAL);
        rightIsland.setGravity(Gravity.CENTER_VERTICAL);
        rightIsland.setPadding(dp(4), dp(3), dp(4), dp(3));
        rightIsland.setBackgroundColor(Color.TRANSPARENT);

        btnFlash = new ImageView(this);
        btnFlash.setImageResource(R.drawable.ic_flash_off);
        btnFlash.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnFlash.setPadding(dp(6), dp(5), dp(6), dp(5));
        rightIsland.addView(btnFlash, new LinearLayout.LayoutParams(dp(34), dp(30)));

        btnPro = new TextView(this);
        btnPro.setText("PRO");
        btnPro.setTextSize(11f);
        btnPro.setTypeface(null, android.graphics.Typeface.BOLD);
        btnPro.setTextColor(Color.WHITE);
        btnPro.setGravity(Gravity.CENTER);
        btnPro.setPadding(dp(8), dp(4), dp(8), dp(4));
        rightIsland.addView(btnPro, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)));

        btnSettings = new ImageView(this);
        btnSettings.setImageResource(R.drawable.ic_settings);
        btnSettings.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnSettings.setPadding(dp(6), dp(5), dp(6), dp(5));
        rightIsland.addView(btnSettings, new LinearLayout.LayoutParams(dp(34), dp(30)));

        topBar.addView(rightIsland, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(36), Gravity.END | Gravity.CENTER_VERTICAL));

        topArea.addView(topBar);

        // AE/AF Lock + Cinematic Aperture Pill Row
        LinearLayout subBadgeRow = new LinearLayout(this);
        subBadgeRow.setOrientation(LinearLayout.HORIZONTAL);
        subBadgeRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sbrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbrLp.gravity = Gravity.CENTER_HORIZONTAL;
        sbrLp.topMargin = dp(8);
        subBadgeRow.setLayoutParams(sbrLp);

        // Cinematic f/2.0 Aperture Liquid Glass Pill (visible only in CINEMATIC mode)
        aperturePill = new LinearLayout(this);
        aperturePill.setOrientation(LinearLayout.HORIZONTAL);
        aperturePill.setGravity(Gravity.CENTER_VERTICAL);
        aperturePill.setPadding(dp(10), dp(5), dp(12), dp(5));
        aperturePill.setBackgroundColor(Color.TRANSPARENT);
        ImageView apIcon = new ImageView(this);
        apIcon.setImageResource(R.drawable.ic_aperture);
        aperturePill.addView(apIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        aperturePillText = new TextView(this);
        aperturePillText.setText(String.format(Locale.US, " f/%.1f", settings.getCinematicFStop()));
        aperturePillText.setTextColor(0xFFFFD60A);
        aperturePillText.setTextSize(12f);
        aperturePillText.setTypeface(null, android.graphics.Typeface.BOLD);
        aperturePill.addView(aperturePillText);
        aperturePill.setVisibility(View.GONE);
        aperturePill.setOnClickListener(v -> {
            aperturePill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            apertureDrawerVisible = !apertureDrawerVisible;
            apertureDrawer.setVisibility(apertureDrawerVisible ? View.VISIBLE : View.GONE);
            scheduleGlassSync();
        });
        subBadgeRow.addView(aperturePill);

        // Leica Color Filter Pill (available in ALL modes!)
        leicaPill = new TextView(this);
        leicaPill.setText("LEICA");
        leicaPill.setTextColor(Color.WHITE);
        leicaPill.setTextSize(11f);
        leicaPill.setTypeface(null, android.graphics.Typeface.BOLD);
        leicaPill.setPadding(dp(11), dp(5), dp(11), dp(5));
        leicaPill.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams lpLeica = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpLeica.leftMargin = dp(6);
        leicaPill.setLayoutParams(lpLeica);
        leicaPill.setOnClickListener(v -> {
            leicaPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            leicaStripVisible = !leicaStripVisible;
            leicaStrip.setVisibility(leicaStripVisible ? View.VISIBLE : View.GONE);
            updateLeicaChipHighlights();
            scheduleGlassSync();
        });
        subBadgeRow.addView(leicaPill);

        // Rack Focus Lock Reset Pill (visible when user tapped an object in Cinematic/Portrait mode)
        rackFocusBadge = new TextView(this);
        rackFocusBadge.setText("RACK LOCK · Auto");
        rackFocusBadge.setTextColor(Color.BLACK);
        rackFocusBadge.setTextSize(11f);
        rackFocusBadge.setTypeface(null, android.graphics.Typeface.BOLD);
        rackFocusBadge.setPadding(dp(11), dp(5), dp(11), dp(5));
        GradientDrawable rfBg = new GradientDrawable();
        rfBg.setColor(0xEEFFD60A);
        rfBg.setCornerRadius(dp(14));
        rackFocusBadge.setBackground(rfBg);
        rackFocusBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rfLp.leftMargin = dp(6);
        rackFocusBadge.setLayoutParams(rfLp);
        rackFocusBadge.setOnClickListener(v -> {
            cinematicManualSubject = false;
            rackFocusBadge.setVisibility(View.GONE);
            Toast.makeText(this, "Auto Face Tracking aktif", Toast.LENGTH_SHORT).show();
        });
        subBadgeRow.addView(rackFocusBadge);

        badgeAeAfLock = new TextView(this);
        badgeAeAfLock.setText("AE/AF LOCK");
        badgeAeAfLock.setTextColor(Color.BLACK);
        badgeAeAfLock.setTextSize(11f);
        badgeAeAfLock.setTypeface(null, android.graphics.Typeface.BOLD);
        badgeAeAfLock.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable lockBg = new GradientDrawable();
        lockBg.setColor(0xF0FFD60A);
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
        lockLp.leftMargin = dp(6);
        subBadgeRow.addView(badgeAeAfLock, lockLp);

        topArea.addView(subBadgeRow);

        // Collapsible Liquid Glass f-Stop Aperture Slider (iOS Cinematic depth control)
        apertureDrawer = new LinearLayout(this);
        apertureDrawer.setOrientation(LinearLayout.HORIZONTAL);
        apertureDrawer.setGravity(Gravity.CENTER_VERTICAL);
        apertureDrawer.setPadding(dp(14), dp(8), dp(14), dp(8));
        apertureDrawer.setBackgroundColor(Color.TRANSPARENT);

        TextView depthTitle = new TextView(this);
        depthTitle.setText("DEPTH");
        depthTitle.setTextColor(0xAAFFFFFF);
        depthTitle.setTextSize(10.5f);
        depthTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        apertureDrawer.addView(depthTitle);

        apertureSeekBar = new SeekBar(this);
        apertureSeekBar.setMax(33); // f/1.4 (0) .. f/8.0 (33), step 0.2
        int initProg = Math.round((settings.getCinematicFStop() - 1.4f) / 0.2f);
        apertureSeekBar.setProgress(Math.max(0, Math.min(33, initProg)));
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
        apertureDrawerLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        apertureDrawer.addView(apertureDrawerLabel);

        apertureDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        adLp.topMargin = dp(8);
        topArea.addView(apertureDrawer, adLp);

        // Leica Color Filter Strip (OFF | Vibrant | Authentic | B&W Nat | B&W HC)
        leicaStrip = new LinearLayout(this);
        leicaStrip.setOrientation(LinearLayout.HORIZONTAL);
        leicaStrip.setGravity(Gravity.CENTER_VERTICAL);
        leicaStrip.setPadding(dp(8), dp(6), dp(8), dp(6));
        leicaStrip.setBackgroundColor(Color.TRANSPARENT);
        String[] leicaNames = {"OFF", "Vibrant", "Authentic", "B&W Nat", "B&W HC"};
        for (int i = 0; i < 5; i++) {
            final int filterIdx = i;
            TextView chip = makeGlassChip(leicaNames[i]);
            chip.setOnClickListener(v -> {
                chip.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setLeicaFilter(filterIdx);
                if (glEngine != null) glEngine.setLeicaFilter(filterIdx);
                updateLeicaChipHighlights();
                updateTopBarLabels();
            });
            leicaChips[i] = chip;
            leicaStrip.addView(chip);
        }
        leicaStrip.setVisibility(View.GONE);
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lsLp.topMargin = dp(8);
        topArea.addView(leicaStrip, lsLp);

        // Floating Liquid Glass Quick Format Popover (toggled by tapping left format pill)
        quickPopover = buildQuickPopover(d);
        quickPopover.setVisibility(View.GONE);
        LinearLayout.LayoutParams popLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        popLp.topMargin = dp(10);
        topArea.addView(quickPopover, popLp);

        root.addView(topArea, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 6. iOS 27 Floating Bottom Control Deck
        LinearLayout bottomContainer = new LinearLayout(this);
        bottomContainer.setOrientation(LinearLayout.VERTICAL);
        bottomContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomContainer.setPadding(dp(14), dp(6), dp(14), dp(26));
        GradientDrawable botScrim = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xBB000000, 0x55000000, 0x00000000});
        bottomContainer.setBackground(botScrim);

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
        proLp.bottomMargin = dp(6);
        bottomContainer.addView(proDrawer, proLp);

        // iOS 27 Floating Liquid Glass Controls Popover (toggled by the 6-dot button next to Shutter!)
        controlsPopover = buildControlsPopover(d);
        controlsPopover.setVisibility(View.GONE);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cpLp.bottomMargin = dp(8);
        bottomContainer.addView(controlsPopover, cpLp);

        // Liquid Glass Zoom Capsule / Curved Wheel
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
        srLp.bottomMargin = dp(14);
        shutterRow.setLayoutParams(srLp);

        // Left: Rounded-square / Circular Liquid Glass Gallery Thumbnail
        thumbBtn = new ImageView(this);
        thumbBtn.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable thumbCircle = new GradientDrawable();
        thumbCircle.setShape(GradientDrawable.RECTANGLE);
        thumbCircle.setCornerRadius(dp(12));
        thumbCircle.setColor(0x661C1C24);
        thumbCircle.setStroke(dp(1.3f), 0x88FFFFFF);
        thumbBtn.setBackground(thumbCircle);
        thumbBtn.setClipToOutline(true);
        thumbBtn.setOnClickListener(v -> {
            if (!isRecording) {
                startActivity(new Intent(this, GalleryActivity.class));
            }
        });
        FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START | Gravity.CENTER_VERTICAL);
        thLp.leftMargin = dp(16);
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

        // Right cluster: iOS 27 6-Dot Controls button (thumb-reach next to Shutter) + Flip Camera button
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
        LinearLayout.LayoutParams cdLp = new LinearLayout.LayoutParams(dp(44), dp(44));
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
        rightActionCluster.addView(flipBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        FrameLayout.LayoutParams racLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        racLp.rightMargin = dp(12);
        shutterRow.addView(rightActionCluster, racLp);

        bottomContainer.addView(shutterRow);

        // Bottommost: Signature iOS 27 Floating Liquid Glass 6-Mode Rail
        // TIME-LAPSE | SLO-MO | CINEMATIC | VIDEO | PHOTO | PORTRAIT
        modeSwitcher = new ModeSwitcherView(this);
        modeSwitcher.setElevation(dp(4));
        modeSwitcher.setListener(this::applyModeSwitch);
        bottomContainer.addView(modeSwitcher, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        root.addView(bottomContainer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);
        root.getViewTreeObserver().addOnGlobalLayoutListener(this::syncGlassRectsToGl);
        wireTopActions();
        updateShutterAppearance();
        updateTopBarLabels();
        updateLeicaChipHighlights();
        updateControlsPopoverState();
    }

    private void applyModeSwitch(int mode) {
        if (isRecording) return;
        hideQuickPopover();
        boolean prevPhoto = isPhotoMode;
        activeMode = mode;
        isTimeLapseMode = (mode == ModeSwitcherView.MODE_TIMELAPSE);
        isSlowMoMode = (mode == ModeSwitcherView.MODE_SLOMO);
        isCinematicMode = (mode == ModeSwitcherView.MODE_CINEMATIC);
        isPortraitMode = (mode == ModeSwitcherView.MODE_PORTRAIT);
        isPhotoMode = (mode == ModeSwitcherView.MODE_PHOTO || isPortraitMode);
        boolean bokehActive = isCinematicMode || isPortraitMode;

        cinematicManualSubject = false;
        rackFocusBadge.setVisibility(View.GONE);

        if (!bokehActive) {
            apertureDrawerVisible = false;
            apertureDrawer.setVisibility(View.GONE);
            focusOverlay.updateCinematicFaceBracket(false, 0.5f, 0.45f, 0.2f, 0.2f);
        }
        if (glEngine != null) {
            glEngine.setCinematicBokeh(bokehActive, settings.getCinematicFStop());
        }
        if (cameraController != null) {
            cameraController.setCinematicMode(bokehActive);
        }
        updateShutterAppearance();
        updateTopBarLabels();
        updateControlsPopoverState();
        if (prevPhoto != isPhotoMode) {
            reopenActiveCamera();
        } else {
            scheduleGlassSync();
        }
    }

    private void updateLeicaChipHighlights() {
        float d = getResources().getDisplayMetrics().density;
        int cur = settings.getLeicaFilter();
        for (int i = 0; i < leicaChips.length; i++) {
            if (leicaChips[i] != null) {
                styleChip(leicaChips[i], i == cur, d);
            }
            if (ctrlLeicaChips[i] != null) {
                styleChip(ctrlLeicaChips[i], i == cur, d);
            }
        }
    }

    private void scheduleGlassSync() {
        mainHandler.post(this::syncGlassRectsToGl);
    }

    private void syncGlassRectsToGl() {
        if (glEngine == null || surfaceView == null || surfaceView.getWidth() <= 0) return;
        int[] svLoc = new int[2];
        surfaceView.getLocationInWindow(svLoc);
        float svX = svLoc[0];
        float svY = svLoc[1];

        List<GlVideoEngine.GlassShape> list = new ArrayList<>();

        // When the iOS 27 Liquid Glass Settings sheet is open, devote the real-time GL glass refraction to it!
        if (settingsSheet != null && settingsSheet.getVisibility() == View.VISIBLE) {
            addViewGlass(list, settingsSheet.getGlassCardView(), svX, svY, dp(28), 0x00000000);
            glEngine.setGlassShapes(list.toArray(new GlVideoEngine.GlassShape[0]));
            return;
        }

        addViewGlass(list, formatPill, svX, svY, -1f, 0x00000000);
        if (badgeLens != null && badgeLens.getVisibility() == View.VISIBLE) {
            addViewGlass(list, badgeLens, svX, svY, -1f, 0x00000000);
        }
        addViewGlass(list, rightIsland, svX, svY, -1f, 0x00000000);
        if (aperturePill != null && aperturePill.getVisibility() == View.VISIBLE) {
            addViewGlass(list, aperturePill, svX, svY, -1f, 0x44FFD60A);
        }
        if (leicaPill != null && leicaPill.getVisibility() == View.VISIBLE) {
            int lTint = settings.getLeicaFilter() != AppSettings.LEICA_OFF ? 0x4CE30613 : 0x00000000;
            addViewGlass(list, leicaPill, svX, svY, -1f, lTint);
        }
        if (apertureDrawer != null && apertureDrawer.getVisibility() == View.VISIBLE) {
            addViewGlass(list, apertureDrawer, svX, svY, -1f, 0x00000000);
        }
        if (leicaStrip != null && leicaStrip.getVisibility() == View.VISIBLE) {
            addViewGlass(list, leicaStrip, svX, svY, -1f, 0x00000000);
        }
        if (quickPopover != null && quickPopover.getVisibility() == View.VISIBLE) {
            addViewGlass(list, quickPopover, svX, svY, dp(20), 0x00000000);
        }
        if (proDrawer != null && proDrawer.getVisibility() == View.VISIBLE) {
            addViewGlass(list, proDrawer, svX, svY, dp(20), 0x00000000);
        }
        if (controlsPopover != null && controlsPopover.getVisibility() == View.VISIBLE) {
            addViewGlass(list, controlsPopover, svX, svY, dp(24), 0x00000000);
        }
        if (zoomWheel != null && zoomWheel.getVisibility() == View.VISIBLE && !zoomWheel.isWheelExpanded()) {
            android.graphics.RectF cr = zoomWheel.getCapsuleLocalRect();
            if (cr.width() > 4f && cr.height() > 4f) {
                int[] loc = new int[2];
                zoomWheel.getLocationInWindow(loc);
                float l = loc[0] - svX + cr.left;
                float t = loc[1] - svY + cr.top;
                float r = loc[0] - svX + cr.right;
                float b = loc[1] - svY + cr.bottom;
                list.add(new GlVideoEngine.GlassShape(l, t, r, b, (b - t) * 0.5f, 0x00000000));
            }
        }
        if (btnControlsDots != null) {
            int ctrlTint = controlsPopoverVisible ? 0x48FFD60A : 0x00000000;
            addViewGlass(list, btnControlsDots, svX, svY, -1f, ctrlTint);
        }
        addViewGlass(list, flipBtn, svX, svY, -1f, 0x00000000);
        addViewGlass(list, modeSwitcher, svX, svY, -1f, 0x00000000);

        glEngine.setGlassShapes(list.toArray(new GlVideoEngine.GlassShape[0]));
    }

    private void addViewGlass(List<GlVideoEngine.GlassShape> list, View v, float svX, float svY, float radiusPx, int tintArgb) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        float l = loc[0] - svX;
        float t = loc[1] - svY;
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

        // Row 1: Resolution + FPS
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        popRes1080 = makeGlassChip("1080p");
        popRes4K = makeGlassChip("4K");
        popFps24 = makeGlassChip("24 fps");
        popFps30 = makeGlassChip("30 fps");
        row1.addView(popRes1080);
        row1.addView(popRes4K);
        row1.addView(popFps24);
        row1.addView(popFps30);
        card.addView(row1);

        // Row 2: Stabilization + Zoom Speed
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

    private LinearLayout buildControlsPopover(float density) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(12));
        card.setBackgroundColor(Color.TRANSPARENT);

        // Grabber indicator
        View grab = new View(this);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(0x50FFFFFF);
        gb.setCornerRadius(dp(2));
        grab.setBackground(gb);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(dp(34), dp(3.5f));
        gLp.gravity = Gravity.CENTER_HORIZONTAL;
        gLp.bottomMargin = dp(8);
        card.addView(grab, gLp);

        // Row 1: Quick iOS 27 toggles (Grid | Level | Ginkgo WM | PRO | Settings)
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);

        ctrlGridChip = makeGlassChip("Grid");
        ctrlGridChip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean next = !settings.isGridEnabled();
            settings.setGridEnabled(next);
            gridOverlay.setShowGrid(next);
            updateControlsPopoverState();
        });

        ctrlLevelChip = makeGlassChip("Level");
        ctrlLevelChip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean next = !settings.isLevelerEnabled();
            settings.setLevelerEnabled(next);
            gridOverlay.setShowLeveler(next);
            updateControlsPopoverState();
        });

        ctrlWmChip = makeGlassChip("Ginkgo WM");
        ctrlWmChip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean next = !settings.isLeicaWatermarkEnabled();
            settings.setLeicaWatermarkEnabled(next);
            updateTopBarLabels();
            updateControlsPopoverState();
        });

        ctrlProChip = makeGlassChip("PRO");
        ctrlProChip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            proVisible = !proVisible;
            proDrawer.setVisibility(proVisible ? View.VISIBLE : View.GONE);
            if (!proVisible && glEngine != null) glEngine.setFocusPeakingActive(false);
            updateTopBarLabels();
            updateControlsPopoverState();
            scheduleGlassSync();
        });

        ctrlSettingsChip = makeGlassChip("Setelan");
        ctrlSettingsChip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            showSettingsDialog();
        });

        toggleRow.addView(ctrlGridChip);
        toggleRow.addView(ctrlLevelChip);
        toggleRow.addView(ctrlWmChip);
        toggleRow.addView(ctrlProChip);
        toggleRow.addView(ctrlSettingsChip);
        card.addView(toggleRow);

        // Row 2: Integrated Leica Photographic Style strip inside Controls Popover
        LinearLayout styleRow = new LinearLayout(this);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        styleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(8);
        styleRow.setLayoutParams(stLp);
        String[] styleLabels = {"OFF", "Vibrant", "Authentic", "B&W Nat", "B&W HC"};
        for (int i = 0; i < 5; i++) {
            final int filterIdx = i;
            TextView chip = makeGlassChip(styleLabels[i]);
            chip.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setLeicaFilter(filterIdx);
                if (glEngine != null) glEngine.setLeicaFilter(filterIdx);
                updateLeicaChipHighlights();
                updateTopBarLabels();
            });
            ctrlLeicaChips[i] = chip;
            styleRow.addView(chip);
        }
        card.addView(styleRow);

        // Row 3: Mode-contextual speed/control row (Slo-Mo 2x/4x, Time-Lapse 5x/15x/30x, or Zoom Normal/Cinematic)
        ctrlSpeedRow = new LinearLayout(this);
        ctrlSpeedRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlSpeedRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = dp(8);
        ctrlSpeedRow.setLayoutParams(spLp);
        card.addView(ctrlSpeedRow);

        return card;
    }

    private void toggleControlsPopover() {
        if (popoverVisible) {
            popoverVisible = false;
            quickPopover.setVisibility(View.GONE);
        }
        if (leicaStripVisible) {
            leicaStripVisible = false;
            leicaStrip.setVisibility(View.GONE);
        }
        controlsPopoverVisible = !controlsPopoverVisible;
        if (controlsPopoverVisible) {
            proVisible = false;
            proDrawer.setVisibility(View.GONE);
            if (glEngine != null) glEngine.setFocusPeakingActive(false);
        }
        controlsPopover.setVisibility(controlsPopoverVisible ? View.VISIBLE : View.GONE);
        updateControlsPopoverState();
        updateLeicaChipHighlights();
        updateTopBarLabels();
        scheduleGlassSync();
    }

    private void updateControlsPopoverState() {
        if (ctrlGridChip == null) return;
        float d = getResources().getDisplayMetrics().density;
        styleChip(ctrlGridChip, settings.isGridEnabled(), d);
        styleChip(ctrlLevelChip, settings.isLevelerEnabled(), d);
        styleChip(ctrlWmChip, settings.isLeicaWatermarkEnabled(), d);
        styleChip(ctrlProChip, proVisible, d);
        styleChip(ctrlSettingsChip, false, d);

        if (ctrlSpeedRow == null) return;
        ctrlSpeedRow.removeAllViews();
        if (isSlowMoMode) {
            ctrlSpeedRow.setVisibility(View.VISIBLE);
            int cur = settings.getSlowMoFactor();
            TextView c2 = makeGlassChip("Slo-Mo 2x (0.5x)");
            TextView c4 = makeGlassChip("Slo-Mo 4x (0.25x)");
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
            ctrlSpeedRow.addView(c2);
            ctrlSpeedRow.addView(c4);
        } else if (isTimeLapseMode) {
            ctrlSpeedRow.setVisibility(View.VISIBLE);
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
                ctrlSpeedRow.addView(ch);
            }
        } else if (!isPhotoMode) {
            ctrlSpeedRow.setVisibility(View.VISIBLE);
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
            ctrlSpeedRow.addView(zNorm);
            ctrlSpeedRow.addView(zCine);
        } else {
            ctrlSpeedRow.setVisibility(View.GONE);
        }
    }

    private TextView makeGlassChip(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(11f);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(6), dp(7), dp(6), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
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
        if (leicaStripVisible) {
            leicaStripVisible = false;
            leicaStrip.setVisibility(View.GONE);
            changed = true;
        }
        if (controlsPopoverVisible) {
            controlsPopoverVisible = false;
            controlsPopover.setVisibility(View.GONE);
            changed = true;
        }
        if (changed) scheduleGlassSync();
    }

    private void wireTopActions() {
        formatPill.setOnClickListener(v -> {
            if (isRecording) return;
            formatPill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (isPhotoMode) {
                showSettingsDialog();
                return;
            }
            if (isSlowMoMode || isTimeLapseMode) {
                toggleControlsPopover();
                return;
            }
            if (controlsPopoverVisible) {
                controlsPopoverVisible = false;
                controlsPopover.setVisibility(View.GONE);
            }
            popoverVisible = !popoverVisible;
            quickPopover.setVisibility(popoverVisible ? View.VISIBLE : View.GONE);
            updateQuickPopoverHighlights();
            scheduleGlassSync();
        });

        popRes1080.setOnClickListener(v -> {
            settings.setVideoResolution(AppSettings.RES_1080P);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
        });
        popRes4K.setOnClickListener(v -> {
            if (cameraSet != null && cameraSet.mainBack != null && !cameraSet.mainBack.supports4KVideo) {
                Toast.makeText(this, "4K tidak didukung pada lensa ini", Toast.LENGTH_SHORT).show();
                return;
            }
            settings.setVideoResolution(AppSettings.RES_4K);
            updateTopBarLabels();
            updateQuickPopoverHighlights();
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
            updateTopBarLabels();
        });
        popSpeedCine.setOnClickListener(v -> {
            settings.setZoomSpeed(AppSettings.ZOOM_SPEED_CINEMATIC);
            zoomController.setZoomSpeedMode(AppSettings.ZOOM_SPEED_CINEMATIC);
            updateQuickPopoverHighlights();
            updateTopBarLabels();
        });

        btnFlash.setOnClickListener(v -> {
            btnFlash.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            int next = (settings.getFlashMode() + 1) % (isPhotoMode ? 3 : 2);
            settings.setFlashMode(next);
            if (cameraController != null) cameraController.setFlashMode(next);
            updateTopBarLabels();
        });

        btnPro.setOnClickListener(v -> {
            btnPro.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            hideQuickPopover();
            proVisible = !proVisible;
            proDrawer.setVisibility(proVisible ? View.VISIBLE : View.GONE);
            if (!proVisible && glEngine != null) glEngine.setFocusPeakingActive(false);
            updateTopBarLabels();
            scheduleGlassSync();
        });

        btnSettings.setOnClickListener(v -> {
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
        float d = getResources().getDisplayMetrics().density;
        styleChip(popRes1080, settings.getVideoResolution() == AppSettings.RES_1080P, d);
        styleChip(popRes4K, settings.getVideoResolution() == AppSettings.RES_4K, d);
        styleChip(popFps24, settings.getVideoFps() == AppSettings.FPS_24, d);
        styleChip(popFps30, settings.getVideoFps() == AppSettings.FPS_30, d);
        styleChip(popStabOff, settings.getStabilizationMode() == AppSettings.STAB_OFF, d);
        styleChip(popStabGyro, settings.getStabilizationMode() == AppSettings.STAB_GYRO_EIS, d);
        styleChip(popStabEis, settings.getStabilizationMode() == AppSettings.STAB_HW_EIS, d);
        styleChip(popSpeedNorm, settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_NORMAL, d);
        styleChip(popSpeedCine, settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_CINEMATIC, d);
    }

    private void styleChip(TextView tv, boolean active, float density) {
        tv.setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
        tv.setBackground(LiquidGlassDrawable.pill(density, active, active));
    }

    private void showSettingsDialog() {
        if (rootLayout == null) return;
        hideQuickPopover();
        if (settingsSheet != null) {
            rootLayout.removeView(settingsSheet);
            settingsSheet = null;
        }

        String ver = getAppVersionName();
        String lensSummary = cameraSet != null
                ? "Main: ID " + (cameraSet.mainBack != null ? cameraSet.mainBack.cameraId : "-")
                + "  •  UW: ID " + (cameraSet.ultrawideBack != null ? cameraSet.ultrawideBack.cameraId : "N/A")
                + "\nHW EIS: " + (cameraSet.mainBack != null && cameraSet.mainBack.supportsHardwareEis ? "Didukung" : "OFF (Pakai Gyro-EIS)")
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
                        updateLeicaChipHighlights();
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
                        scheduleGlassSync();
                    }
                });

        rootLayout.addView(settingsSheet, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        settingsSheet.showAnimated();
        settingsSheet.post(this::syncGlassRectsToGl);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (settingsSheet != null && settingsSheet.getVisibility() == View.VISIBLE) {
            settingsSheet.dismiss();
            return;
        }
        if (popoverVisible || leicaStripVisible || controlsPopoverVisible) {
            hideQuickPopover();
            return;
        }
        super.onBackPressed();
    }

    private String getAppVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.1.0";
        }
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
                if (popoverVisible || leicaStripVisible || controlsPopoverVisible) {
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
                // Horizontal swipe on viewfinder smoothly shifts modes (CINEMATIC <-> VIDEO <-> PHOTO <-> PORTRAIT)!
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
                        evDragStartIndex = cameraController != null ? cameraController.getEvIndex() : 0;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        float dy = evDragStartY - event.getY();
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

        // In Cinematic or Portrait Mode, tapping anywhere smoothly rack-focuses the bokeh plane onto that subject!
        if ((isCinematicMode || isPortraitMode) && glEngine != null) {
            cinematicManualSubject = true;
            lastSubjX = nx;
            lastSubjY = ny;
            lastSubjW = 0.28f;
            lastSubjH = 0.24f;
            lastSubjIsFace = false;
            glEngine.setCinematicSubject(nx, ny, 0.28f, 0.24f, false);
            focusOverlay.updateCinematicFaceBracket(false, nx, ny, 0.28f, 0.24f);
            rackFocusBadge.setVisibility(View.VISIBLE);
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
                int snapped;
                if (orientation >= 315 || orientation < 45) snapped = 0;
                else if (orientation >= 45 && orientation < 135) snapped = 90;
                else if (orientation >= 135 && orientation < 225) snapped = 180;
                else snapped = 270;

                if (snapped != deviceRotationDeg) {
                    deviceRotationDeg = snapped;
                    float uiRot = (360 - snapped) % 360;
                    if (uiRot > 180) uiRot -= 360;
                    zoomWheel.setIconRotation(uiRot);
                    flipBtn.animate().rotation(uiRot).setDuration(180).start();
                    thumbBtn.animate().rotation(uiRot).setDuration(180).start();
                }
            }
        };
    }

    private void updateTopBarLabels() {
        float d = getResources().getDisplayMetrics().density;
        int fm = settings.getFlashMode();
        if (fm == AppSettings.FLASH_ON) {
            btnFlash.setImageResource(R.drawable.ic_flash_on);
        } else if (fm == AppSettings.FLASH_AUTO) {
            btnFlash.setImageResource(R.drawable.ic_flash_auto);
        } else {
            btnFlash.setImageResource(R.drawable.ic_flash_off);
        }

        if (isTimeLapseMode) {
            formatPill.setText("LAPSE · " + settings.getTimeLapseSpeed() + "x");
        } else if (isSlowMoMode) {
            formatPill.setText("SLO-MO · " + settings.getSlowMoFactor() + "x");
        } else if (isPortraitMode) {
            String wm = settings.isLeicaWatermarkEnabled() ? " · WM" : "";
            formatPill.setText("PORTRAIT" + wm);
        } else if (isPhotoMode) {
            String mp = settings.isHighRes48MpEnabled() ? "48MP" : "12MP";
            String raw = settings.isRawPhotoEnabled() ? " · RAW" : "";
            String wm = settings.isLeicaWatermarkEnabled() ? " · WM" : "";
            formatPill.setText(mp + raw + wm);
        } else if (isCinematicMode) {
            String res = settings.getVideoResolution() == AppSettings.RES_4K ? "4K" : "1080p";
            String fps = String.valueOf(settings.getVideoFps());
            formatPill.setText("CINE · " + res + " · " + fps);
        } else {
            String res = settings.getVideoResolution() == AppSettings.RES_4K ? "4K" : "1080p";
            String fps = String.valueOf(settings.getVideoFps());
            String extra = settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_CINEMATIC ? " · CINE" : "";
            formatPill.setText(res + " · " + fps + extra);
        }

        boolean bokehMode = isCinematicMode || isPortraitMode;
        aperturePill.setVisibility(bokehMode ? View.VISIBLE : View.GONE);
        if (!bokehMode) {
            apertureDrawer.setVisibility(View.GONE);
            rackFocusBadge.setVisibility(View.GONE);
        }

        int lf = settings.getLeicaFilter();
        String lfText = lf == AppSettings.LEICA_VIBRANT ? "LEICA VIB"
                : (lf == AppSettings.LEICA_AUTHENTIC ? "LEICA AUTH"
                : (lf == AppSettings.LEICA_BW_NAT ? "LEICA B&W"
                : (lf == AppSettings.LEICA_BW_HC ? "LEICA HC" : "LEICA")));
        leicaPill.setText(lfText);
        leicaPill.setTextColor(lf != AppSettings.LEICA_OFF ? 0xFFFFD60A : 0xEBFFFFFF);

        btnPro.setTextColor(proVisible ? 0xFFFFD60A : Color.WHITE);
        btnPro.setBackground(proVisible ? LiquidGlassDrawable.pill(d, false, true) : null);
        scheduleGlassSync();
    }

    private void updateLensBadge() {
        String ver = " · v" + getAppVersionName();
        if (isFrontCamera) {
            badgeLens.setText("Front" + ver);
        } else if (activeLensIsUltrawide) {
            badgeLens.setText("0.6x" + ver);
        } else {
            badgeLens.setText("1x" + ver);
        }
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
