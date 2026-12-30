package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

/** An even white border with a wider caption strip underneath, like a mounted print. */
final class GalleryFrame implements WatermarkRenderer {
    private static int border(int width, int height) {
        return Math.max(16, Math.round(Math.min(width, height) * 0.035f));
    }

    @Override
    public int[] photoOrigin(int width, int height) {
        int b = border(width, height);
        return new int[]{b, b};
    }

    @Override
    public Bitmap render(Bitmap photo, WatermarkInfo info) {
        int w = photo.getWidth();
        int h = photo.getHeight();
        int shortSide = Math.min(w, h);
        int border = border(w, h);
        int caption = Math.max(100, Math.round(shortSide * 0.13f));

        Bitmap out = Bitmap.createBitmap(w + border * 2, h + border + caption, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xFFF7F5F0);
        c.drawBitmap(photo, border, border, null);

        float center = out.getWidth() * 0.5f;
        float top = border + h;
        Paint title = Text.paint(0xFF222222, caption * 0.27f, Typeface.SERIF, Typeface.ITALIC, Paint.Align.CENTER);
        Paint data = Text.paint(0xFF77736A, caption * 0.15f, Typeface.SANS_SERIF, Typeface.NORMAL, Paint.Align.CENTER);
        String exposure = info.exposureLine("   ") + "   ·   " + info.date();
        Text.fit(title, info.deviceName, w * 0.9f);
        Text.fit(data, exposure, w);
        c.drawText(info.deviceName, center, top + caption * 0.45f, title);
        c.drawText(exposure, center, top + caption * 0.74f, data);
        return out;
    }
}
