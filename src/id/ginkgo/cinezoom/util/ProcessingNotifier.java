package id.ginkgo.cinezoom.util;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import id.ginkgo.cinezoom.R;

/**
 * Silent GCam-style status bar / notification center progress indicator for background photo,
 * video, panorama, and app-update processing so the camera viewfinder stays completely clean.
 */
public final class ProcessingNotifier {
    private static final String CHANNEL_ID = "cinezoom_processing";
    private static final String CHANNEL_NAME = "Pemrosesan Foto & Video";
    private static final int ID_PHOTO = 4101;
    private static final int ID_VIDEO = 4102;
    private static final int ID_UPDATE = 4103;

    private static volatile boolean channelCreated = false;

    private ProcessingNotifier() {}

    public static void showPhotoProcessing(Context context, String detail) {
        String text = (detail != null && !detail.isEmpty()) ? detail : "Menyimpan hasil ke galeri…";
        notifyProgress(context, ID_PHOTO, "Memproses foto…", text, -1);
    }

    public static void clearPhotoProcessing(Context context) {
        cancel(context, ID_PHOTO);
    }

    /** @param percent 0..100 for determinate bar, or negative for indeterminate */
    public static void showVideoProcessing(Context context, String title, int percent) {
        String safeTitle = (title != null && !title.isEmpty()) ? title : "Memproses video…";
        String sub = percent >= 0 ? (Math.min(100, percent) + "%") : "Menyimpan ke galeri…";
        notifyProgress(context, ID_VIDEO, safeTitle, sub, percent);
    }

    public static void clearVideoProcessing(Context context) {
        cancel(context, ID_VIDEO);
    }

    public static void showUpdateProgress(Context context, String title, String detail, int percent) {
        notifyProgress(context, ID_UPDATE, title, detail, percent);
    }

    public static void clearUpdateProgress(Context context) {
        cancel(context, ID_UPDATE);
    }

    private static void notifyProgress(Context context, int id, String title, String text, int percent) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 33
                && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);

        boolean indeterminate = percent < 0;
        int clamped = indeterminate ? 0 : Math.max(0, Math.min(100, percent));
        Notification.Builder b = new Notification.Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_camera)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setProgress(indeterminate ? 0 : 100, clamped, indeterminate);
        try {
            nm.notify(id, b.build());
        } catch (SecurityException ignored) {
        }
    }

    private static void cancel(Context context, int id) {
        if (context == null) return;
        NotificationManager nm = (NotificationManager) context.getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.cancel(id);
            } catch (Exception ignored) {
            }
        }
    }

    private static void ensureChannel(NotificationManager nm) {
        if (channelCreated) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Status pemrosesan foto, video, dan update di latar belakang");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
        channelCreated = true;
    }
}
