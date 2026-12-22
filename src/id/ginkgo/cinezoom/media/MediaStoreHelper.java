package id.ginkgo.cinezoom.media;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import id.ginkgo.cinezoom.model.MediaItem;

public class MediaStoreHelper {
    public static final String RELATIVE_PATH = Environment.DIRECTORY_DCIM + "/CineZoom";

    public static class PendingFile {
        public final Uri uri;
        public final ParcelFileDescriptor pfd;
        public final String displayName;

        public PendingFile(Uri uri, ParcelFileDescriptor pfd, String displayName) {
            this.uri = uri;
            this.pfd = pfd;
            this.displayName = displayName;
        }
    }

    public static String timestampName(String prefix, String ext) {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        return prefix + "_" + ts + "." + ext;
    }

    public static PendingFile createPendingVideo(Context ctx, String displayName) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
        cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH);
        cv.put(MediaStore.Video.Media.IS_PENDING, 1);

        Uri uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new RuntimeException("Failed to create MediaStore video entry");
        ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw");
        if (pfd == null) throw new RuntimeException("Failed to open video file descriptor");
        return new PendingFile(uri, pfd, displayName);
    }

    public static void finalizePendingVideo(Context ctx, PendingFile pf, boolean success) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            if (pf.pfd != null) pf.pfd.close();
        } catch (Exception ignored) {
        }
        if (success) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.IS_PENDING, 0);
            cr.update(pf.uri, cv, null, null);
        } else {
            cr.delete(pf.uri, null, null);
        }
    }

    public static Uri savePhotoBytes(Context ctx, byte[] data, String displayName, String mimeType) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        cv.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH);
        cv.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new RuntimeException("Failed to create MediaStore image entry");
        try (OutputStream os = cr.openOutputStream(uri)) {
            if (os == null) throw new RuntimeException("Failed to open image output stream");
            os.write(data);
            os.flush();
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Images.Media.IS_PENDING, 0);
        cr.update(uri, done, null, null);
        return uri;
    }

    public static PendingFile createPendingImage(Context ctx, String displayName, String mimeType) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        cv.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
        cv.put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH);
        cv.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new RuntimeException("Failed to create MediaStore image entry");
        ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw");
        if (pfd == null) throw new RuntimeException("Failed to open image fd");
        return new PendingFile(uri, pfd, displayName);
    }

    public static void finalizePendingImage(Context ctx, PendingFile pf, boolean success) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            if (pf.pfd != null) pf.pfd.close();
        } catch (Exception ignored) {
        }
        if (success) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(pf.uri, cv, null, null);
        } else {
            cr.delete(pf.uri, null, null);
        }
    }

    public static List<MediaItem> queryCineZoomMedia(Context ctx) {
        List<MediaItem> items = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();

        String sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
        String[] args = new String[]{"%DCIM/CineZoom%"};

        // Images
        String[] imgCols = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT
        };
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, imgCols, sel, args,
                MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    items.add(new MediaItem(id, uri, c.getString(1), c.getString(2), false,
                            c.getLong(3), c.getLong(4), c.getInt(5), c.getInt(6), 0L));
                }
            }
        } catch (Exception ignored) {
        }

        // Videos
        String[] vidCols = {
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DURATION
        };
        try (Cursor c = cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, vidCols, sel, args,
                MediaStore.Video.Media.DATE_ADDED + " DESC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                    items.add(new MediaItem(id, uri, c.getString(1), c.getString(2), true,
                            c.getLong(3), c.getLong(4), c.getInt(5), c.getInt(6), c.getLong(7)));
                }
            }
        } catch (Exception ignored) {
        }

        Collections.sort(items, (a, b) -> Long.compare(b.dateAddedSec, a.dateAddedSec));
        return items;
    }
}
