package id.ginkgo.cinezoom;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import id.ginkgo.cinezoom.controller.CaptureIntent;
import id.ginkgo.cinezoom.controller.GestureController;
import id.ginkgo.cinezoom.controller.OrientationController;
import id.ginkgo.cinezoom.controller.ScreenController;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.util.CrashLogger;

/** The camera screen's entry point: lifecycle, permissions and hardware keys only. */
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 101;
    private static final int REQ_NOTIF = 102;

    private AppSettings settings;
    private ScreenController screen;
    private boolean holdingVolume = false;
    private OrientationController orientation;
    private CaptureIntent captureIntent = CaptureIntent.none();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLogger.install(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        settings = new AppSettings(this);
        screen = new ScreenController(this, settings);
        setContentView(screen.view());
        new GestureController(this, screen);
        orientation = new OrientationController(this, screen);
        if (!applyCameraIntent(getIntent(), false)) {
            screen.restoreLastMode();
        }
        screen.start();

        if (hasRequiredPermissions()) {
            screen.session().open();
            requestNotificationPermissionIfNeeded();
        } else {
            requestRequiredPermissions();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyCameraIntent(intent, true);
    }

    private boolean applyCameraIntent(Intent intent, boolean fromNewIntent) {
        CaptureIntent parsed = CaptureIntent.from(intent);
        this.captureIntent = parsed;
        setShowWhenLocked(parsed.secure);
        if (parsed.kind != CaptureIntent.Kind.NONE) {
            setTurnScreenOn(true);
        }
        return screen.applyCaptureIntent(parsed, fromNewIntent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        orientation.resume();
        screen.session().resume();
        screen.refreshThumbnail();
        if (hasRequiredPermissions()) screen.session().openOrResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        orientation.pause();
        screen.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        screen.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
                && settings.isVolumeShutterEnabled() && !screen.view().isSettingsOpen()
                && !screen.view().isCaptureConfirmShowing()) {
            if (event.getRepeatCount() == 0) screen.onShutter();
            if (event.getRepeatCount() == 1) holdingVolume = screen.onShutterHeld();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (holdingVolume && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            holdingVolume = false;
            screen.onShutterReleased();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (screen.onBack()) return;
        if (captureIntent.isExternalCapture()) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        super.onBackPressed();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        screen.onActivityResult(requestCode, resultCode, data);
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
            perms.add(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        requestPermissions(perms.toArray(new String[0]), REQ_PERMS);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (captureIntent.secure || captureIntent.isExternalCapture()) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences p = getSharedPreferences("cinezoom_prefs", MODE_PRIVATE);
        if (p.getBoolean("notif_perm_asked", false)) return;
        p.edit().putBoolean("notif_perm_asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_NOTIF) return;
        if (requestCode != REQ_PERMS) return;
        if (hasRequiredPermissions()) {
            screen.session().open();
        } else {
            Toast.makeText(this, getString(R.string.perm_needed), Toast.LENGTH_LONG).show();
        }
    }
}
