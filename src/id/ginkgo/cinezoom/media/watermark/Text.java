package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Paint;
import android.graphics.Typeface;

/** Text paints for the frames. */
final class Text {
    private Text() {}

    static Paint paint(int color, float size, Typeface family, int style, Paint.Align align) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setTypeface(Typeface.create(family, style));
        p.setTextAlign(align);
        return p;
    }

    /** Shrinks the text until it is at most {@code maxWidth} wide. */
    static void fit(Paint paint, String text, float maxWidth) {
        float width = paint.measureText(text);
        if (width > maxWidth && width > 0f) paint.setTextSize(paint.getTextSize() * maxWidth / width);
    }
}
