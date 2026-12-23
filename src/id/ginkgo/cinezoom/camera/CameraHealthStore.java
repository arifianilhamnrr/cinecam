package id.ginkgo.cinezoom.camera;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Remembers which camera IDs passed or failed the self test on this firmware. Cameras that
 * fail while shooting are only skipped until the app restarts.
 */
public final class CameraHealthStore {
    private static final String KEY_PASSED = "passed";
    private static final String KEY_FAILED = "failed";
    private static final Set<String> SESSION_FAILED = new HashSet<>();

    private final SharedPreferences prefs;

    public CameraHealthStore(Context context) {
        prefs = context.getSharedPreferences("camera_health_" + Integer.toHexString(
                String.valueOf(Build.FINGERPRINT).hashCode()), Context.MODE_PRIVATE);
    }

    public boolean hasPassed(String id) {
        return read(KEY_PASSED).contains(id);
    }

    public boolean hasFailed(String id) {
        return SESSION_FAILED.contains(id) || read(KEY_FAILED).contains(id);
    }

    public void markSessionFailure(String id) {
        SESSION_FAILED.add(id);
    }

    public void saveTestResults(Set<String> passed, Set<String> failed) {
        SESSION_FAILED.clear();
        prefs.edit().putStringSet(KEY_PASSED, passed).putStringSet(KEY_FAILED, failed).apply();
    }

    private Set<String> read(String key) {
        return prefs.getStringSet(key, Collections.<String>emptySet());
    }
}
