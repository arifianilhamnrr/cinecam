package id.ginkgo.cinezoom.media;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.util.List;

import id.ginkgo.cinezoom.media.burst.BurstMerger;
import id.ginkgo.cinezoom.media.burst.Picture;

/** Decodes the frames of a burst one by one and merges them. */
final class BurstProcessor {
    private static final String TAG = "CineZoom.Burst";

    private BurstProcessor() {}

    /** Wraps a bitmap; reading different rows from several threads is fine. */
    private static final class BitmapPicture implements Picture {
        private final Bitmap bitmap;

        BitmapPicture(Bitmap bitmap) {
            this.bitmap = bitmap;
        }

        @Override
        public int width() {
            return bitmap.getWidth();
        }

        @Override
        public int height() {
            return bitmap.getHeight();
        }

        @Override
        public void read(int[] into, int firstRow, int rows) {
            bitmap.getPixels(into, 0, bitmap.getWidth(), 0, firstRow, bitmap.getWidth(), rows);
        }

        @Override
        public void write(int[] from, int firstRow, int rows) {
            bitmap.setPixels(from, 0, bitmap.getWidth(), 0, firstRow, bitmap.getWidth(), rows);
        }
    }

    /** The sharpest frame becomes the reference; hand shake makes some softer than others. */
    static int sharpest(List<byte[]> frames) {
        int best = 0;
        double most = -1;
        for (int i = 0; i < frames.size(); i++) {
            BitmapFactory.Options small = new BitmapFactory.Options();
            small.inSampleSize = 4;
            Bitmap b = BitmapFactory.decodeByteArray(frames.get(i), 0, frames.get(i).length, small);
            if (b == null) continue;
            int w = b.getWidth();
            int[] row = new int[w];
            long sum = 0;
            for (int y = 0; y < b.getHeight(); y += 4) {
                b.getPixels(row, 0, w, 0, y, w, 1);
                for (int x = 2; x < w; x++) {
                    int d = (row[x] >> 8 & 0xFF) - (row[x - 2] >> 8 & 0xFF);
                    sum += d * d;
                }
            }
            b.recycle();
            // An early frame is closer to the moment the shutter was pressed
            double sharp = sum * (1.0 - 0.02 * i);
            if (sharp > most) {
                most = sharp;
                best = i;
            }
        }
        return best;
    }

    /**
     * @param reference index of the frame everything else is fitted to
     * @return the merged picture, not yet turned upright, or null when memory does not allow it
     */
    static Bitmap merge(List<byte[]> frames, int reference, int sample) {
        long started = System.currentTimeMillis();
        Bitmap result = null;
        Bitmap other = null;
        try {
            result = decode(frames.get(reference), sample, null);
            if (result == null) return null;
            BitmapPicture target = new BitmapPicture(result);
            int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
            try (BurstMerger merger = new BurstMerger(target, threads)) {
                for (int i = 0; i < frames.size(); i++) {
                    if (i == reference) continue;
                    Bitmap next = decode(frames.get(i), sample, other);
                    if (next == null) continue;
                    other = next;
                    merger.add(new BitmapPicture(other));
                }
                if (other != null) {
                    other.recycle();
                    other = null;
                }
                merger.finish(target);
                Log.i(TAG, merger.frames() + " frames merged in " + (System.currentTimeMillis() - started) + " ms");
            }
            return result;
        } catch (OutOfMemoryError | RuntimeException e) {
            Log.w(TAG, "Merging failed, keeping a single frame", e);
            if (other != null) other.recycle();
            if (result != null) result.recycle();
            return null;
        }
    }

    private static Bitmap decode(byte[] jpeg, int sample, Bitmap reuse) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inMutable = true;
        options.inBitmap = reuse;
        try {
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        } catch (IllegalArgumentException e) {
            options.inBitmap = null; // the memory did not fit after all
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        }
    }
}
