package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.util.Locale;

/** Black bar: camera name with an orange accent on the left, exposure columns on the right. */
final class CineFrame implements WatermarkRenderer {
    private static final int ACCENT = 0xFFF26A1B;

    @Override
    public Bitmap render(Bitmap photo, WatermarkInfo info) {
        int w = photo.getWidth();
        int h = photo.getHeight();
        int barH = Math.max(96, Math.round(Math.min(w, h) * 0.13f));

        Bitmap out = Bitmap.createBitmap(w, h + barH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xFF0B0B0C);
        c.drawBitmap(photo, 0f, 0f, null);

        float pad = w * 0.04f;
        float upper = h + barH * 0.46f;
        float lower = h + barH * 0.72f;

        Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
        accent.setColor(ACCENT);
        float stripe = Math.max(4f, w * 0.006f);
        c.drawRect(pad, h + barH * 0.26f, pad + stripe, h + barH * 0.76f, accent);

        String name = info.deviceName.toUpperCase(Locale.US);
        float nameX = pad + stripe * 3f;
        Paint title = Text.paint(0xFFFFFFFF, barH * 0.23f, Typeface.SANS_SERIF, Typeface.BOLD, Paint.Align.LEFT);
        title.setLetterSpacing(0.08f);
        Paint sub = Text.paint(0xFF8E8E93, barH * 0.13f, Typeface.MONOSPACE, Typeface.NORMAL, Paint.Align.LEFT);
        Text.fit(title, name, w * 0.40f);
        c.drawText(name, nameX, upper, title);
        c.drawText(info.date(), nameX, lower, sub);

        String[] values = {info.focal(), info.apertureText(), info.shutter(), info.isoText().substring(3)};
        String[] labels = {"FOCAL", "IRIS", "SHUTTER", "ISO"};
        float column = w * 0.46f / values.length;
        Paint value = Text.paint(0xFFFFFFFF, barH * 0.20f, Typeface.MONOSPACE, Typeface.BOLD, Paint.Align.CENTER);
        Paint label = Text.paint(ACCENT, barH * 0.11f, Typeface.SANS_SERIF, Typeface.BOLD, Paint.Align.CENTER);
        label.setLetterSpacing(0.12f);
        for (String v : values) Text.fit(value, v, column * 0.9f);
        for (String l : labels) Text.fit(label, l, column * 0.9f);
        float x = w - pad - column * (values.length - 0.5f);
        for (int i = 0; i < values.length; i++, x += column) {
            c.drawText(values[i], x, upper, value);
            c.drawText(labels[i], x, lower, label);
        }
        return out;
    }
}
