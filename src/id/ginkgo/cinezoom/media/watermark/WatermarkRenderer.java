package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;

/** One watermark design. */
public interface WatermarkRenderer {
    /**
     * @param photo the finished, upright picture
     * @return a new framed bitmap, or {@code photo} itself after drawing on it
     */
    Bitmap render(Bitmap photo, WatermarkInfo info);

    /** Where the photo's top left corner lands in a framed result. */
    default int[] photoOrigin(int width, int height) {
        return new int[]{0, 0};
    }
}
