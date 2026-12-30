package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.Locale;

/** Camera data in monospace along the bottom, over a soft shade. */
final class CineStamp implements WatermarkRenderer {
    @Override
    public Bitmap render(Bitmap frame, WatermarkInfo info) {
        int w = frame.getWidth();
        int h = frame.getHeight();
        float unit = Math.min(w, h);
        float pad = unit * 0.04f;

        Canvas c = new Canvas(frame);
        Paint shade = new Paint();
        float shadeTop = h - unit * 0.16f;
        shade.setShader(new LinearGradient(0f, shadeTop, 0f, h, 0x00000000, 0x8C000000, Shader.TileMode.CLAMP));
        c.drawRect(0f, shadeTop, w, h, shade);

        Paint data = Text.paint(0xF2FFFFFF, unit * 0.028f, Typeface.MONOSPACE, Typeface.BOLD, Paint.Align.CENTER);
        Paint name = Text.paint(0xFFFFD60A, unit * 0.022f, Typeface.MONOSPACE, Typeface.BOLD, Paint.Align.CENTER);
        String line = info.exposureLine("   ");
        String top = info.deviceName.toUpperCase(Locale.US) + "  ·  " + info.date();
        Text.fit(data, line, w - 2f * pad);
        Text.fit(name, top, w - 2f * pad);
        c.drawText(top, w / 2f, h - pad - unit * 0.042f, name);
        c.drawText(line, w / 2f, h - pad, data);
        return frame;
    }
}
