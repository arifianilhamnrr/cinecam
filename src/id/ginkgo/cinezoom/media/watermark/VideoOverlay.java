package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

/**
 * A watermark prepared for video: a transparent picture to lay over the encoded frame, plus
 * the rectangle inside it where the camera image goes. Frame styles make that rectangle
 * smaller than the video, so a Live Photo clip carries the very same frame as its still.
 */
public final class VideoOverlay {
    public final Bitmap bitmap;
    public final Rect content;

    private VideoOverlay(Bitmap bitmap, Rect content) {
        this.bitmap = bitmap;
        this.content = content;
    }

    /**
     * @param width  camera image as the viewer will see it
     * @param height camera image as the viewer will see it
     */
    public static VideoOverlay create(WatermarkRenderer renderer, WatermarkInfo info, int width, int height) {
        Bitmap blank = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Bitmap drawn = renderer.render(blank, info);
        if (drawn == blank) return new VideoOverlay(blank, new Rect(0, 0, width, height));

        // A frame style: punch the hole where the moving picture shows through
        int[] origin = renderer.photoOrigin(width, height);
        Rect content = new Rect(origin[0], origin[1], origin[0] + width, origin[1] + height);
        Paint clear = new Paint();
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        new Canvas(drawn).drawRect(content, clear);
        blank.recycle();
        return new VideoOverlay(drawn, content);
    }

    /**
     * The frame of a finished photo, scaled down, with a hole where its picture is.
     *
     * @param origin top left corner of the picture inside the photo
     */
    public static VideoOverlay fromStill(Bitmap still, int[] origin, int pictureW, int pictureH, int width, int height) {
        float sx = width / (float) still.getWidth();
        float sy = height / (float) still.getHeight();
        Bitmap small = Bitmap.createScaledBitmap(still, width, height, true).copy(Bitmap.Config.ARGB_8888, true);
        small.setHasAlpha(true);
        Rect hole = new Rect(Math.round(origin[0] * sx), Math.round(origin[1] * sy),
                Math.round((origin[0] + pictureW) * sx), Math.round((origin[1] + pictureH) * sy));
        Paint clear = new Paint();
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        new Canvas(small).drawRect(hole, clear);
        return new VideoOverlay(small, hole);
    }

    /** Nothing on top of the picture. */
    public static VideoOverlay empty(int width, int height) {
        return new VideoOverlay(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888), new Rect(0, 0, width, height));
    }

    /** Scales to sizes video encoders accept (multiples of 16). */
    public VideoOverlay aligned() {
        int w = (bitmap.getWidth() + 8) / 16 * 16;
        int h = (bitmap.getHeight() + 8) / 16 * 16;
        if (w == bitmap.getWidth() && h == bitmap.getHeight()) return this;
        float sx = w / (float) bitmap.getWidth();
        float sy = h / (float) bitmap.getHeight();
        Rect scaled = new Rect(Math.round(content.left * sx), Math.round(content.top * sy),
                Math.round(content.right * sx), Math.round(content.bottom * sy));
        return new VideoOverlay(Bitmap.createScaledBitmap(bitmap, w, h, true), scaled);
    }

    /**
     * Turns the overlay the opposite way of the player's rotation, for files that store the
     * picture sideways and say so in their header.
     *
     * @param degrees 0, 90 or 270 clockwise, as the player will apply it
     */
    public VideoOverlay counterRotated(int degrees) {
        if (degrees % 360 == 0) return this;
        Matrix m = new Matrix();
        m.postRotate(-degrees);
        Bitmap turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), m, true);
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        Rect r;
        switch (degrees % 360) {
            case 90: r = new Rect(content.top, w - content.right, content.bottom, w - content.left); break;
            case 180: r = new Rect(w - content.right, h - content.bottom, w - content.left, h - content.top); break;
            default: r = new Rect(h - content.bottom, content.left, h - content.top, content.right); break;
        }
        return new VideoOverlay(turned, r);
    }
}
