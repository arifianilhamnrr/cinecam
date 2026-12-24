package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import id.ginkgo.cinezoom.camera.CameraSelfTest;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CapabilityReport;
import id.ginkgo.cinezoom.model.DeviceCameras;
import id.ginkgo.cinezoom.util.CrashLogger;
import id.ginkgo.cinezoom.util.DeviceName;
import id.ginkgo.cinezoom.view.CameraScreenView;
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
                crash != null && crash.exists(), this);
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
            dialog().setTitle("Last Crash Log")
                    .setMessage(text)
                    .setPositiveButton("OK", null)
                    .setNegativeButton("Hapus", (d, w) -> crash.delete())
                    .show();
        } catch (Exception ignored) {
        }
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert);
    }

    @Override
    public void onCameraReportRequested() {
        String report = CapabilityReport.describe(state.cameras(), DeviceName.marketing());
        dialog().setTitle("Kamera HP Ini")
                .setMessage(report)
                .setPositiveButton("Tutup", null)
                .setNeutralButton("Tes Kamera", (d, w) -> runSelfTest())
                .setNegativeButton("Bagikan", (d, w) -> share(report))
                .show();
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
        Toast.makeText(activity, "Mengetes " + ids.size() + " kamera...", Toast.LENGTH_SHORT).show();
        session.closeCamera();
        new Thread(() -> {
            CameraSelfTest.Result result = new CameraSelfTest(activity).run(ids);
            activity.runOnUiThread(() -> {
                testing = false;
                // The app left the foreground or nothing opened at all: keep what was known before.
                if (session.gl() == null || result.passed.isEmpty()) {
                    Toast.makeText(activity, "Tes kamera dibatalkan", Toast.LENGTH_SHORT).show();
                    if (session.gl() != null) session.reopen();
                    return;
                }
                session.health().saveTestResults(result.passed, result.failed);
                session.rediscover();
                Toast.makeText(activity, result.passed.size() + " kamera berfungsi, "
                        + result.failed.size() + " gagal", Toast.LENGTH_LONG).show();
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
