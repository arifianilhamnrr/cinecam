package id.ginkgo.cinezoom.media;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Keeps the photos of a series on disk until each one has been finished. They come much faster
 * than they can be processed, and would not all fit into memory.
 */
public final class SeriesStore {
    private static final String TAG = "CineZoom.Series";

    private SeriesStore() {}

    private static File folder(Context context) {
        return new File(context.getFilesDir(), "series");
    }

    public static File put(Context context, byte[] jpeg, long takenMs, int number) throws IOException {
        File folder = folder(context);
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("No room for the series");
        File file = new File(folder, String.format(Locale.US, "%d_%03d.jpg", takenMs, number));
        Files.write(file.toPath(), jpeg);
        return file;
    }

    /** Saves what was left over when the app was closed in the middle of a series, as it is. */
    public static void rescue(Context context) {
        File[] left = folder(context).listFiles();
        if (left == null) return;
        for (File file : left) {
            try {
                MediaStoreHelper.savePhotoBytes(context, Files.readAllBytes(file.toPath()),
                        "BURST_" + file.getName(), "image/jpeg");
                Files.delete(file.toPath());
            } catch (Exception e) {
                Log.w(TAG, "Could not save " + file.getName(), e);
            }
        }
    }
}
