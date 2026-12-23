package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;

/** Two lines of text on the picture itself; the photo keeps its size. */
final class MinimalStamp implements WatermarkRenderer {
    @Override
    public Bitmap render(Bitmap photo, WatermarkInfo info) {
        int w = photo.getWidth();
        int h = photo.getHeight();
        float unit = Math.min(w, h);
        float pad = unit * 0.04f;

        Paint title = Text.paint(0xFFFFFFFF, unit * 0.032f, Typeface.SANS_SERIF, Typeface.BOLD, Paint.Align.LEFT);
        Paint data = Text.paint(0xE6FFFFFF, unit * 0.022f, Typeface.SANS_SERIF, Typeface.NORMAL, Paint.Align.LEFT);
        title.setShadowLayer(unit * 0.006f, 0f, unit * 0.002f, 0x99000000);
        data.setShadowLayer(unit * 0.005f, 0f, unit * 0.002f, 0x99000000);
        String exposure = info.exposureLine("  ");
        Text.fit(title, info.deviceName, w - pad * 2f);
        Text.fit(data, exposure, w - pad * 2f);

        Canvas c = new Canvas(photo);
        // A soft shade keeps the white text readable on bright sand or sky
        float shadeTop = h - unit * 0.18f;
        Paint shade = new Paint();
        shade.setShader(new LinearGradient(0f, shadeTop, 0f, h, 0x00000000, 0x73000000, Shader.TileMode.CLAMP));
        c.drawRect(0f, shadeTop, w, h, shade);
        c.drawText(info.deviceName, pad, h - pad - unit * 0.035f, title);
        c.drawText(exposure, pad, h - pad, data);
        return photo;
    }
}
