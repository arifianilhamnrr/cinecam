package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.util.Locale;

/** Accent bar, the phone's name in heavy capitals and a small caption, lower left. */
final class ActionStamp implements WatermarkRenderer {
    @Override
    public Bitmap render(Bitmap frame, WatermarkInfo info) {
        float unit = Math.min(frame.getWidth(), frame.getHeight());
        float pad = unit * 0.045f;
        float bottom = frame.getHeight() - pad;

        Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
        accent.setColor(0xFFFFD60A);
        Paint name = Text.paint(0xFFFFFFFF, unit * 0.044f, Typeface.create("sans-serif-condensed", Typeface.BOLD),
                Typeface.BOLD_ITALIC, Paint.Align.LEFT);
        Paint caption = Text.paint(0xE6FFFFFF, unit * 0.022f, Typeface.SANS_SERIF, Typeface.BOLD, Paint.Align.LEFT);
        caption.setLetterSpacing(0.22f);
        name.setShadowLayer(unit * 0.008f, 0f, unit * 0.002f, 0xAA000000);
        caption.setShadowLayer(unit * 0.006f, 0f, unit * 0.002f, 0xAA000000);

        float bar = unit * 0.009f;
        float textX = pad + bar * 2.4f;
        String text = info.deviceName.toUpperCase(Locale.US);
        Text.fit(name, text, frame.getWidth() - textX - pad);

        Canvas c = new Canvas(frame);
        c.drawRect(pad, bottom - unit * 0.078f, pad + bar, bottom, accent);
        c.drawText(text, textX, bottom - unit * 0.034f, name);
        c.drawText("SHOT ON CINEZOOM", textX, bottom - unit * 0.003f, caption);
        return frame;
    }
}
