package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.content.Intent;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import id.ginkgo.cinezoom.camera.CameraSelfTest;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CapabilityReport;
import id.ginkgo.cinezoom.model.DeviceCameras;
import id.ginkgo.cinezoom.model.ReleaseInfo;
import id.ginkgo.cinezoom.util.AppUpdater;
import id.ginkgo.cinezoom.util.CrashLogger;
import id.ginkgo.cinezoom.util.DeviceName;
import id.ginkgo.cinezoom.util.ProcessingNotifier;
import id.ginkgo.cinezoom.view.CameraScreenView;
import id.ginkgo.cinezoom.view.GlassDialog;
import id.ginkgo.cinezoom.view.SettingsGlassSheet;

/** The settings sheet, the crash log viewer and the camera capability report. */
public final class SettingsController implements SettingsGlassSheet.Callbacks {
    private final Activity activity;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final LivePhotoController livePhoto;
    private final ScreenPresenter presenter;
    private final ScanController scanner;
    private boolean testing = false;
    private boolean checkingUpdate = false;
    private boolean downloadingUpdate = false;
    private ReleaseInfo availableUpdate = null;
    private String updateLabel = "Cek Update (GitHub)";
    private int updateColor = 0xFFFFFFFF;
    private int updateProgress = -1;
    private String updateHint = null;
    private boolean updateClickable = true;

    public SettingsController(Activity activity, CameraState state, CameraScreenView view,
                              CameraSession session, LivePhotoController livePhoto,
                              ScreenPresenter presenter, ScanController scanner) {
        this.activity = activity;
        this.state = state;
        this.view = view;
        this.session = session;
        this.livePhoto = livePhoto;
        this.presenter = presenter;
        this.scanner = scanner;
    }

    public void show() {
        livePhoto.stop();
        scanner.stop();
        DeviceCameras cameras = state.cameras();
        String summary = cameras != null ? CapabilityReport.summary(cameras) : DeviceName.marketing();
        File crash = CrashLogger.logFile(activity);
        view.showSettings(CrashLogger.versionName(activity), cameras, summary,
                crash != null && crash.exists(), session.isDualCamSupported(), this);
        syncUpdateUi();
    }

    private void setUpdateUi(String label, int color, int progressPct, String hint, boolean clickable) {
        this.updateLabel = label;
        this.updateColor = color;
        this.updateProgress = progressPct;
        this.updateHint = hint;
        this.updateClickable = clickable;
        syncUpdateUi();
    }

    private void syncUpdateUi() {
        view.setSettingsUpdateState(updateLabel, updateColor, updateProgress, updateHint, updateClickable);
    }

    @Override
    public void onLiquidGlassTintChanged(float tintLevel) {
        if (session.gl() != null) session.gl().setLiquidGlassTint(tintLevel);
        presenter.quickSettings();
        presenter.controls();
    }

    @Override
    public void onTimerChanged(int seconds) {
        presenter.topBarAndControls();
    }

    @Override
    public void onAspectRatioChanged(int aspect) {
        view.renderFraming(state);
        presenter.topBarAndControls();
    }

    @Override
    public void onGridToggled(boolean enabled) {
        view.renderGrid();
        presenter.controls();
    }

    @Override
    public void onLevelerToggled(boolean enabled) {
        view.renderGrid();
        presenter.controls();
    }

    @Override
    public void onMirrorFrontToggled(boolean enabled) {
        session.setFrontPreviewMirror(enabled);
    }

    @Override
    public void onDualLensToggled(boolean enabled) {
        if (enabled) session.resetDualLens();
        if (!state.isRecording()) session.reopen();
    }

    @Override
    public void onDualCamToggled(boolean enabled) {
        state.resetDualCamSwap();
        if (enabled) session.resetDualLens();
        if (!state.isRecording() && state.mode() == id.ginkgo.cinezoom.model.CaptureMode.VIDEO) {
            session.reopen();
        }
        presenter.all();
    }

    @Override
    public void onDualCamLayoutChanged(int layout) {
        session.applyDualCamDisplay();
        presenter.topBar();
    }

    @Override
    public void onHdrBalanceToggled(boolean enabled) {
        session.applyHdrBalance();
    }

    @Override
    public void onWatermarkToggled(boolean enabled) {
        presenter.topBarAndControls();
    }

    @Override
    public void onRawPhotoToggled(boolean enabled) {
        presenter.topBar();
        if (state.isStillMode()) session.reopen();
    }

    @Override
    public void onHighRes48Toggled(boolean enabled) {
        presenter.topBar();
        if (state.isStillMode()) session.reopen();
    }

    @Override
    public void onCrashLogRequested() {
        File crash = CrashLogger.logFile(activity);
        if (crash == null || !crash.exists()) return;
        try {
            String text = new String(Files.readAllBytes(crash.toPath()), StandardCharsets.UTF_8);
            view.dialog("Last Crash Log")
                    .message(text)
                    .button("OK", GlassDialog.Style.PRIMARY, null)
                    .button("Hapus", GlassDialog.Style.DANGER, crash::delete)
                    .show();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCameraReportRequested() {
        String report = CapabilityReport.describe(
                state.cameras(),
                DeviceName.marketing(),
                session.health().getDualLensStatus(),
                session.isDualLensLive());
        view.dialog("Kamera HP Ini")
                .message(report)
                .button("Tutup", GlassDialog.Style.PRIMARY, null)
                .button("Tes Kamera", GlassDialog.Style.PLAIN, this::runSelfTest)
                .button("Bagikan", GlassDialog.Style.PLAIN, () -> share(report))
                .show();
    }

    @Override
    public void onCheckUpdateRequested() {
        if (downloadingUpdate || checkingUpdate) return;
        if (availableUpdate != null) {
            showUpdateDialog(availableUpdate, CrashLogger.versionName(activity));
            return;
        }
        checkForUpdates(false);
    }

    /** Quietly checks GitHub Releases at most once per 24h on app launch. */
    public void checkUpdateQuietly() {
        if (!AppUpdater.shouldAutoCheck(activity)) return;
        view.postDelayed(() -> {
            if (activity.isFinishing() || state.isRecording()) return;
            checkForUpdates(true);
        }, 2500L);
    }

    private void checkForUpdates(boolean quiet) {
        if (checkingUpdate || downloadingUpdate) return;
        checkingUpdate = true;
        if (!quiet) {
            setUpdateUi("Mengecek update…", 0xCCFFFFFF, -1, null, false);
        }
        final String currentVer = CrashLogger.versionName(activity);
        new Thread(() -> {
            try {
                ReleaseInfo info = AppUpdater.fetchLatest();
                AppUpdater.markChecked(activity);
                activity.runOnUiThread(() -> {
                    checkingUpdate = false;
                    if (activity.isFinishing()) return;
                    if (!info.isNewerThan(currentVer)) {
                        availableUpdate = null;
                        if (!quiet) {
                            setUpdateUi("Sudah versi terbaru (v" + currentVer + ")",
                                    0xFF30D158, -1, "Ketuk untuk cek ulang", true);
                        }
                        return;
                    }
                    availableUpdate = info;
                    setUpdateUi("Update tersedia · " + info.tagName,
                            0xFFFFD60A, -1, "Ketuk untuk lihat & pasang pembaruan", true);
                    if (quiet && (state.isRecording() || AppUpdater.isSkipped(activity, info.version))) {
                        return;
                    }
                    showUpdateDialog(info, currentVer);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    checkingUpdate = false;
                    if (!quiet && !activity.isFinishing()) {
                        String err = e.getMessage() != null ? e.getMessage() : "Koneksi gagal";
                        setUpdateUi("Gagal cek update · Coba lagi",
                                0xFFFF6961, -1, err, true);
                    }
                });
            }
        }, "CineZoomUpdater").start();
    }

    private void showUpdateDialog(ReleaseInfo info, String currentVer) {
        StringBuilder msg = new StringBuilder();
        msg.append("Versi terpasang: v").append(currentVer).append('\n');
        msg.append("Versi terbaru: v").append(info.version);
        if (info.apkBytes > 0) {
            msg.append(String.format(Locale.US, " (%.1f MB)", info.apkBytes / (1024.0 * 1024.0)));
        }
        if (info.notes != null && !info.notes.isEmpty()) {
            String notes = info.notes.length() > 600 ? info.notes.substring(0, 600) + "..." : info.notes;
            msg.append("\n\n").append(notes);
        }
        view.dialog("Update Tersedia · " + info.tagName)
                .message(msg.toString())
                .button("Update Sekarang", GlassDialog.Style.PRIMARY, () -> startUpdateDownload(info))
                .button("Lewati Versi Ini", GlassDialog.Style.PLAIN, () -> AppUpdater.skipVersion(activity, info.version))
                .button("Nanti", GlassDialog.Style.PLAIN, null)
                .show();
    }

    private void startUpdateDownload(ReleaseInfo info) {
        if (downloadingUpdate) return;
        if (!AppUpdater.canInstallPackages(activity)) {
            setUpdateUi("Update tersedia · " + info.tagName,
                    0xFFFFD60A, -1, "Izinkan 'Install unknown apps' dulu, lalu ketuk lagi", true);
            activity.startActivity(AppUpdater.installPermissionIntent(activity));
            return;
        }
        downloadingUpdate = true;
        setUpdateUi("Mengunduh " + info.tagName + " · 0%",
                0xFFFFD60A, 0, "Verifikasi SHA-256 otomatis setelah selesai", false);
        ProcessingNotifier.showUpdateProgress(activity, "Mengunduh CineZoom " + info.tagName, "0%", 0);
        new Thread(() -> {
            try {
                AppUpdater.downloadVerifyAndInstall(activity, info, pct -> {
                    ProcessingNotifier.showUpdateProgress(
                            activity,
                            "Mengunduh CineZoom " + info.tagName,
                            pct >= 100 ? "Memverifikasi SHA-256…" : (pct + "%"),
                            pct);
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing()) return;
                        if (pct >= 100) {
                            setUpdateUi("Memverifikasi SHA-256…",
                                    0xFFFFD60A, 100, "Menyiapkan pemasangan…", false);
                        } else {
                            setUpdateUi("Mengunduh " + info.tagName + " · " + pct + "%",
                                    0xFFFFD60A, pct, "Mengunduh paket pembaruan…", false);
                        }
                    });
                });
                ProcessingNotifier.clearUpdateProgress(activity);
                activity.runOnUiThread(() -> {
                    downloadingUpdate = false;
                    setUpdateUi("Membuka installer " + info.tagName + "…",
                            0xFF30D158, 100, "SHA-256 cocok · konfirmasi pemasangan", true);
                });
            } catch (Exception e) {
                ProcessingNotifier.clearUpdateProgress(activity);
                activity.runOnUiThread(() -> {
                    downloadingUpdate = false;
                    String err = e.getMessage() != null ? e.getMessage() : "Unduhan terputus";
                    setUpdateUi("Update gagal · Coba lagi",
                            0xFFFF6961, -1, err, true);
                });
            }
        }, "CineZoomUpdateDL").start();
    }

    private void share(String report) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, report);
        activity.startActivity(Intent.createChooser(send, "Bagikan laporan kamera"));
    }

    /** Opens every camera once, remembers which ones work, and shows the updated report. */
    private void runSelfTest() {
        DeviceCameras cameras = state.cameras();
        if (cameras == null || testing || state.isRecording()) return;
        testing = true;
        final List<String> ids = new ArrayList<>();
        for (DeviceCameras.Entry e : cameras.entries) ids.add(e.profile.cameraId);
        final String mainId = cameras.main != null ? cameras.main.cameraId : null;
        final String uwId = cameras.ultrawide != null ? cameras.ultrawide.cameraId : null;
        Toast.makeText(activity, "Mengetes " + ids.size() + " kamera...", Toast.LENGTH_SHORT).show();
        session.closeCamera();
        new Thread(() -> {
            CameraSelfTest.Result result = new CameraSelfTest(activity).run(ids, mainId, uwId);
            activity.runOnUiThread(() -> {
                testing = false;
                // The app left the foreground or nothing opened at all: keep what was known before.
                if (session.gl() == null || result.passed.isEmpty()) {
                    Toast.makeText(activity, "Tes kamera dibatalkan", Toast.LENGTH_SHORT).show();
                    if (session.gl() != null) session.reopen();
                    return;
                }
                session.health().saveTestResults(result.passed, result.failed);
                session.health().setDualLensStatus(result.dualMainUwStatus);
                if (result.dualMainUwStatus == id.ginkgo.cinezoom.camera.CameraHealthStore.DUAL_PASSED
                        && session.camera() != null) {
                    session.camera().resetDualLensRejection();
                }
                session.rediscover();
                String dualNote = "";
                if (result.dualMainUwStatus == id.ginkgo.cinezoom.camera.CameraHealthStore.DUAL_PASSED) {
                    dualNote = " · Dual-Lens OK";
                } else if (result.dualMainUwStatus == id.ginkgo.cinezoom.camera.CameraHealthStore.DUAL_FAILED) {
                    dualNote = " · Dual-Lens ditolak HAL";
                }
                Toast.makeText(activity, result.passed.size() + " kamera berfungsi, "
                        + result.failed.size() + " gagal" + dualNote, Toast.LENGTH_LONG).show();
                onCameraReportRequested();
            });
        }, "CineZoomSelfTest").start();
    }

    @Override
    public void onDismissed() {
        view.removeSettings();
        livePhoto.sync();
        scanner.sync();
        view.scheduleGlassSync();
    }
}
