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

import id.ginkgo.cinezoom.controller.GestureController;
import id.ginkgo.cinezoom.controller.OrientationController;
import id.ginkgo.cinezoom.controller.ScreenController;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.util.CrashLogger;

/** The camera screen's entry point: lifecycle, permissions and hardware keys only. */
public class MainActivity extends Activity {
    private static final int REQ_PERMS = 101;

    private AppSettings settings;
    private ScreenController screen;
    private boolean holdingVolume = false;
    private OrientationController orientation;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLogger.install(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        settings = new AppSettings(this);
        screen = new ScreenController(this, settings);
        setContentView(screen.view());
        screen.start();
        new GestureController(this, screen);
        orientation = new OrientationController(this, screen);
        screen.restoreLastMode();

        if (hasRequiredPermissions()) {
            screen.session().open();
        } else {
            requestRequiredPermissions();
        }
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
                && settings.isVolumeShutterEnabled() && !screen.view().isSettingsOpen()) {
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
        if (!screen.onBack()) super.onBackPressed();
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
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        requestPermissions(perms.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_PERMS) return;
        if (hasRequiredPermissions()) {
            screen.session().open();
        } else {
            Toast.makeText(this, getString(R.string.perm_needed), Toast.LENGTH_LONG).show();
        }
    }
}
