package id.ginkgo.cinezoom.util;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;

import id.ginkgo.cinezoom.model.ReleaseInfo;

/**
 * Checks GitHub Releases for newer CineZoom builds, verifies SHA-256 against SHA256SUMS.txt,
 * and streams the APK straight into Android's native PackageInstaller session.
 */
public final class AppUpdater {
    public static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/arifianilhamnrr/cinecam/releases/latest";

    private static final String PREFS = "cinezoom_updater";
    private static final String KEY_LAST_CHECK = "last_check_ms";
    private static final String KEY_SKIPPED_VER = "skipped_version";
    private static final long AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000;

    public interface ProgressCallback {
        void onProgress(int percent);
    }

    private AppUpdater() {}

    public static boolean shouldAutoCheck(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long last = p.getLong(KEY_LAST_CHECK, 0L);
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS;
    }

    public static void markChecked(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
    }

    public static boolean isSkipped(Context context, String version) {
        String skipped = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SKIPPED_VER, "");
        return version != null && version.equals(skipped);
    }

    public static void skipVersion(Context context, String version) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SKIPPED_VER, version == null ? "" : version).apply();
    }

    public static ReleaseInfo fetchLatest() throws Exception {
        String json = httpGetString(LATEST_RELEASE_API, "application/vnd.github+json");
        return ReleaseInfo.parseGitHubReleaseJson(json);
    }

    public static boolean canInstallPackages(Context context) {
        return context.getPackageManager().canRequestPackageInstalls();
    }

    public static Intent installPermissionIntent(Context context) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.getPackageName()));
    }

    /**
     * Downloads the release APK, verifies SHA-256 if SHA256SUMS.txt is present in the release,
     * and commits it to Android's native PackageInstaller.
     */
    public static void downloadVerifyAndInstall(Context context, ReleaseInfo info,
                                                ProgressCallback progressCb) throws IOException {
        if (info == null || info.apkUrl == null || info.apkUrl.isEmpty()) {
            throw new IOException("Asset APK tidak ditemukan di rilisan GitHub.");
        }

        String expectedSha = null;
        if (info.sha256Url != null && !info.sha256Url.isEmpty()) {
            try {
                String sums = httpGetString(info.sha256Url, "text/plain");
                expectedSha = ReleaseInfo.parseExpectedSha256(sums, info.apkName);
            } catch (Exception ignored) {
                // Continue if checksum file temporarily unreachable
            }
        }

        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        if (info.apkBytes > 0) params.setSize(info.apkBytes);

        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = null;
        boolean committed = false;
        try {
            session = installer.openSession(sessionId);
            String actualSha = streamApkIntoSession(info.apkUrl, info.apkBytes, session, progressCb);
            if (expectedSha != null && !expectedSha.equalsIgnoreCase(actualSha)) {
                throw new IOException("Verifikasi SHA-256 gagal! File unduhan korup.");
            }

            Intent intent = new Intent(context, UpdateInstallReceiver.class);
            intent.setAction(UpdateInstallReceiver.ACTION_INSTALL_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(context, sessionId, intent, flags);

            session.commit(pi.getIntentSender());
            committed = true;
        } finally {
            if (session != null) {
                if (!committed) {
                    try { session.abandon(); } catch (Exception ignored) {}
                }
                try { session.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static String streamApkIntoSession(String urlStr, long knownTotal,
                                               PackageInstaller.Session session,
                                               ProgressCallback progressCb) throws IOException {
        HttpURLConnection conn = openConnection(urlStr, "application/octet-stream");
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + " saat mengunduh APK");
            }
            long total = conn.getContentLengthLong();
            if (total <= 0) total = knownTotal;

            MessageDigest md;
            try {
                md = MessageDigest.getInstance("SHA-256");
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }

            try (InputStream in = conn.getInputStream();
                 OutputStream out = session.openWrite("cinezoom_update.apk", 0, total > 0 ? total : -1)) {
                byte[] buf = new byte[32 * 1024];
                long done = 0;
                int lastPct = -1;
                int r;
                while ((r = in.read(buf)) >= 0) {
                    if (r == 0) continue;
                    md.update(buf, 0, r);
                    out.write(buf, 0, r);
                    done += r;
                    if (progressCb != null && total > 0) {
                        int pct = (int) Math.min(100, (done * 100L) / total);
                        if (pct != lastPct && (pct - lastPct >= 5 || pct == 100)) {
                            lastPct = pct;
                            progressCb.onProgress(pct);
                        }
                    }
                }
                session.fsync(out);
            }
            return toHex(md.digest());
        } finally {
            conn.disconnect();
        }
    }

    private static String httpGetString(String urlStr, String accept) throws IOException {
        HttpURLConnection conn = openConnection(urlStr, accept);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) >= 0) {
                    out.write(buf, 0, r);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openConnection(String urlStr, String accept) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(12_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", "CineZoom-Android");
        if (accept != null) conn.setRequestProperty("Accept", accept);
        return conn;
    }

    private static String toHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }
}
