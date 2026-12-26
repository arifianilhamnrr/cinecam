package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.util.Locale;

/** A tall white mat with a centered, widely spaced serif signature and a quiet data line. */
final class MasterFrame implements WatermarkRenderer {
    @Override
    public Bitmap render(Bitmap photo, WatermarkInfo info) {
        int w = photo.getWidth();
        int h = photo.getHeight();
        int barH = Math.max(120, Math.round(Math.min(w, h) * 0.17f));

        Bitmap out = Bitmap.createBitmap(w, h + barH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xFFFFFFFF);
        c.drawBitmap(photo, 0f, 0f, null);

        String signature = "GINKGO";
        String data = info.deviceName + "  |  " + info.exposureLine("  ");

        Paint title = Text.paint(0xFF141414, barH * 0.30f, Typeface.SERIF, Typeface.BOLD, Paint.Align.CENTER);
        title.setLetterSpacing(0.28f);
        Paint line = Text.paint(0xFF6B6B70, barH * 0.13f, Typeface.SANS_SERIF, Typeface.NORMAL, Paint.Align.CENTER);
        line.setLetterSpacing(0.04f);
        Text.fit(title, signature, w * 0.8f);
        Text.fit(line, data, w * 0.92f);

        c.drawText(signature, w * 0.5f, h + barH * 0.48f, title);
        c.drawText(data.toUpperCase(Locale.US), w * 0.5f, h + barH * 0.76f, line);
        return out;
    }
}
