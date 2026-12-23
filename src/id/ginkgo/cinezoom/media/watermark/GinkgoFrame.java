package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.util.Locale;

/** White bottom mat with the Ginkgo Optics emblem and exposure data. */
final class GinkgoFrame implements WatermarkRenderer {

    /**
     * Original Ginkgo Optics Bottom Frame Watermark:
     * - Crisp pure-white gallery mat with subtle top hairline separator
     * - Responsive auto-fit typography so narrow portrait photos NEVER overlap or drop the logo
     * - Bespoke vector Ginkgo Leaf + Aperture Ring optical emblem (no external bitmap needed!)
     */
    @Override
    public Bitmap render(Bitmap photo, WatermarkInfo info) {
        int w = photo.getWidth();
        int h = photo.getHeight();
        int shortSide = Math.min(w, h);
        int barH = Math.max(96, Math.round(shortSide * 0.125f));

        Bitmap out = Bitmap.createBitmap(w, h + barH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xFFFAFAFC);
        c.drawBitmap(photo, 0f, 0f, null);

        // Subtle hairline between image and matte frame
        Paint hairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        hairPaint.setColor(0x16000000);
        hairPaint.setStrokeWidth(Math.max(1f, shortSide * 0.0012f));
        c.drawLine(0f, h, w, h, hairPaint);

        float padX = Math.max(24f, w * 0.042f);
        float barTop = h;
        float barCenterY = barTop + barH * 0.5f;

        String deviceName = info.deviceName.toUpperCase(Locale.US);
        String subLine = "GINKGO OPTICS";
        String exifLine = info.exposureLine("  ");
        String dateLine = info.date();

        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(0xFF111114);
        titlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titlePaint.setLetterSpacing(0.03f);

        Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        subPaint.setColor(0xFF72727A);
        subPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        subPaint.setLetterSpacing(0.07f);

        Paint metaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        metaPaint.setColor(0xFF151519);
        metaPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        metaPaint.setTextAlign(Paint.Align.RIGHT);

        Paint datePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        datePaint.setColor(0xFF84848D);
        datePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        datePaint.setTextAlign(Paint.Align.RIGHT);

        // Initial font sizes proportional to bar height
        float titleSize = barH * 0.255f;
        float subSize = barH * 0.145f;
        float metaSize = barH * 0.195f;
        float dateSize = barH * 0.145f;
        float emblemR = barH * 0.23f;

        titlePaint.setTextSize(titleSize);
        subPaint.setTextSize(subSize);
        metaPaint.setTextSize(metaSize);
        datePaint.setTextSize(dateSize);

        // Auto-fit scale so left block + Ginkgo emblem + divider + right EXIF block NEVER overlap!
        float leftW = Math.max(titlePaint.measureText(deviceName), subPaint.measureText(subLine));
        float rightW = Math.max(metaPaint.measureText(exifLine), datePaint.measureText(dateLine));
        float gapGap = Math.max(18f, shortSide * 0.024f);
        float centerReserve = emblemR * 2f + gapGap * 2.4f;
        float availW = w - padX * 2f;
        float neededW = leftW + centerReserve + rightW;
        if (neededW > availW && neededW > 1f) {
            float scale = Math.max(0.62f, availW / neededW);
            titlePaint.setTextSize(titleSize * scale);
            subPaint.setTextSize(subSize * scale);
            metaPaint.setTextSize(metaSize * scale);
            datePaint.setTextSize(dateSize * scale);
            emblemR *= Math.max(0.76f, scale);
            gapGap *= scale;
            rightW = Math.max(metaPaint.measureText(exifLine), datePaint.measureText(dateLine));
        }

        // Draw left block
        c.drawText(deviceName, padX, barCenterY - barH * 0.05f, titlePaint);
        c.drawText(subLine, padX, barCenterY + barH * 0.20f, subPaint);

        // Draw right EXIF + date block
        float rightX = w - padX;
        c.drawText(exifLine, rightX, barCenterY - barH * 0.05f, metaPaint);
        c.drawText(dateLine, rightX, barCenterY + barH * 0.20f, datePaint);

        // Draw thin vertical divider + Original Ginkgo Optics Vector Emblem left of EXIF block
        float divX = rightX - rightW - gapGap;
        Paint divPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        divPaint.setColor(0xFFD4D4DC);
        divPaint.setStrokeWidth(Math.max(1.4f, shortSide * 0.0018f));
        c.drawLine(divX, barCenterY - barH * 0.24f, divX, barCenterY + barH * 0.24f, divPaint);

        float emblemCx = divX - gapGap * 0.85f - emblemR;
        GinkgoEmblem.draw(c, emblemCx, barCenterY, emblemR);

        return out;
    }
}
