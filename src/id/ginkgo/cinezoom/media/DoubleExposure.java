package id.ginkgo.cinezoom.media;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;

import id.ginkgo.cinezoom.model.ExposureBlend;

/** Keeps the first picture of a double exposure until the second one arrives. */
public final class DoubleExposure {
    private Bitmap first;
    private int firstTurn;

    public synchronized boolean hasFirst() {
        return first != null;
    }

    public synchronized void clear() {
        if (first != null) first.recycle();
        first = null;
    }

    /**
     * Stores the first picture, or blends it into the second.
     *
     * @param picture upright, cropped and mirrored as it will be saved; must be mutable
     * @param turn    clockwise degrees from the phone's portrait view to this picture
     * @return true when {@code picture} now holds the finished double exposure, false when it
     *         was kept as the first one (and must not be recycled by the caller)
     */
    synchronized boolean add(Bitmap picture, int turn, ExposureBlend blend) {
        if (first == null) {
            first = picture;
            firstTurn = turn;
            return false;
        }
        int w = picture.getWidth();
        int h = picture.getHeight();
        Bitmap under = fit(first, turn - firstTurn, w, h);
        int[] a = new int[w];
        int[] b = new int[w];
        for (int y = 0; y < h; y++) {
            under.getPixels(a, 0, w, 0, y, w, 1);
            picture.getPixels(b, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) b[x] = blend.mix(a[x], b[x]);
            picture.setPixels(b, 0, w, 0, y, w, 1);
        }
        if (under != first) under.recycle();
        first.recycle();
        first = null;
        return true;
    }

    /** Turned as it was seen in the viewfinder, then filling {@code w x h} from the center. */
    private static Bitmap fit(Bitmap source, int degrees, int w, int h) {
        int turn = ((degrees % 360) + 360) % 360;
        if (turn == 0 && source.getWidth() == w && source.getHeight() == h) return source;
        boolean sideways = turn == 90 || turn == 270;
        float sw = sideways ? source.getHeight() : source.getWidth();
        float sh = sideways ? source.getWidth() : source.getHeight();
        float scale = Math.max(w / sw, h / sh);
        Matrix m = new Matrix();
        m.postTranslate(-source.getWidth() / 2f, -source.getHeight() / 2f);
        m.postRotate(turn);
        m.postScale(scale, scale);
        m.postTranslate(w / 2f, h / 2f);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(source, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }
}
