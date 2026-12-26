package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

/** "Shot on <phone>" with the date, lower left. */
final class ShotOnStamp implements WatermarkRenderer {
    @Override
    public Bitmap render(Bitmap frame, WatermarkInfo info) {
        float unit = Math.min(frame.getWidth(), frame.getHeight());
        float pad = unit * 0.045f;
        Paint title = Text.paint(0xF2FFFFFF, unit * 0.040f, Typeface.SANS_SERIF, Typeface.BOLD, Paint.Align.LEFT);
        Paint date = Text.paint(0xCCFFFFFF, unit * 0.023f, Typeface.SANS_SERIF, Typeface.NORMAL, Paint.Align.LEFT);
        title.setShadowLayer(unit * 0.008f, 0f, unit * 0.002f, 0xAA000000);
        date.setShadowLayer(unit * 0.006f, 0f, unit * 0.002f, 0xAA000000);
        String text = "Shot on " + info.deviceName;
        Text.fit(title, text, frame.getWidth() - 2f * pad);

        Canvas c = new Canvas(frame);
        c.drawText(text, pad, frame.getHeight() - pad - unit * 0.038f, title);
        c.drawText(info.date(), pad, frame.getHeight() - pad, date);
        return frame;
    }
}
