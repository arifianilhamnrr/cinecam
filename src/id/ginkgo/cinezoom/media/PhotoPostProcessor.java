package id.ginkgo.cinezoom.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import id.ginkgo.cinezoom.model.AppSettings;

/**
 * High-quality Photo Post-Processor for CineZoom:
 * 1. Fast Portrait Mode creamy optical background bokeh (2-pass blur + organic head/shoulders or focus-plane mask).
 * 2. Authentic Leica color profiles (Vibrant, Authentic + signature vignette, B&W Natural, B&W High Contrast).
 * 3. Iconic Xiaomi x Leica white bottom frame watermark with real EXIF metadata (26mm, f/1.8, shutter, ISO, date).
 * 4. Preserves EXIF metadata in the final saved JPEG inside DCIM/CineZoom.
 */
public class PhotoPostProcessor {
    private static final String TAG = "CineZoom.PhotoProc";

    public static class PhotoMeta {
        public int iso = 100;
        public long exposureNs = 10_000_000L; // 1/100s
        public float focalMm = 4.74f;
        public float apertureF = 1.79f;
        public boolean isUltrawide = false;
        public boolean isFront = false;

        // Processing options
        public boolean portraitBokeh = false;
        public float portraitFStop = 2.0f;
        public float subjectNormX = 0.5f;
        public float subjectNormY = 0.45f;
        public float subjectNormW = 0.28f;
        public float subjectNormH = 0.25f;
        public boolean isFaceTracked = false;

        public int leicaFilter = AppSettings.LEICA_OFF;
        public boolean leicaWatermark = true;
    }

    public static Uri processAndSave(Context ctx, byte[] jpegBytes, PhotoMeta meta) throws Exception {
        boolean needsProcessing = meta.portraitBokeh
                || meta.leicaFilter != AppSettings.LEICA_OFF
                || meta.leicaWatermark;

        String name = MediaStoreHelper.timestampName(meta.portraitBokeh ? "PRT" : "IMG", "jpg");
        if (!needsProcessing) {
            return MediaStoreHelper.savePhotoBytes(ctx, jpegBytes, name, "image/jpeg");
        }

        // Read EXIF orientation so watermark & portrait bokeh always align upright
        int rotDeg = 0;
        try {
            ExifInterface srcExif = new ExifInterface(new ByteArrayInputStream(jpegBytes));
            int orient = srcExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (orient == ExifInterface.ORIENTATION_ROTATE_90) rotDeg = 90;
            else if (orient == ExifInterface.ORIENTATION_ROTATE_180) rotDeg = 180;
            else if (orient == ExifInterface.ORIENTATION_ROTATE_270) rotDeg = 270;
        } catch (Exception ignored) {
        }

        // Decode safely (cap >4200px to 1/2 sample so 48MP never OOMs on 3/4GB RAM)
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, bounds);
        int sample = 1;
        while ((bounds.outWidth / sample) > 4200 || (bounds.outHeight / sample) > 4200) {
            sample *= 2;
        }

        BitmapFactory.Options decOpts = new BitmapFactory.Options();
        decOpts.inSampleSize = sample;
        decOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, decOpts);
        if (decoded == null) {
            return MediaStoreHelper.savePhotoBytes(ctx, jpegBytes, name, "image/jpeg");
        }

        Bitmap work = decoded;
        if (rotDeg != 0) {
            Matrix m = new Matrix();
            m.postRotate(rotDeg);
            Bitmap rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), m, true);
            if (rotated != decoded) decoded.recycle();
            work = rotated;
        }
        if (!work.isMutable()) {
            Bitmap mut = work.copy(Bitmap.Config.ARGB_8888, true);
            work.recycle();
            work = mut;
        }

        try {
            // 1. Portrait Mode Optical Bokeh
            if (meta.portraitBokeh) {
                applyPortraitBokeh(work, meta);
            }

            // 2. Leica Color Grading Filter
            if (meta.leicaFilter != AppSettings.LEICA_OFF) {
                applyLeicaFilter(work, meta.leicaFilter);
            }

            // 3. Leica White Bottom Watermark Frame
            Bitmap finalBmp = meta.leicaWatermark ? addLeicaWatermark(work, meta) : work;
            if (finalBmp != work) {
                work.recycle();
                work = finalBmp;
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream(jpegBytes.length);
            work.compress(Bitmap.CompressFormat.JPEG, 96, baos);
            byte[] outBytes = baos.toByteArray();

            Uri uri = MediaStoreHelper.savePhotoBytes(ctx, outBytes, name, "image/jpeg");
            writeExifMetadata(ctx, uri, meta);
            return uri;
        } finally {
            if (work != null && !work.isRecycled()) {
                work.recycle();
            }
        }
    }

    private static void applyPortraitBokeh(Bitmap src, PhotoMeta meta) {
        int w = src.getWidth();
        int h = src.getHeight();
        int smallW = Math.max(120, w / 8);
        int smallH = Math.max(120, h / 8);

        Bitmap blurred = Bitmap.createScaledBitmap(src, smallW, smallH, true);
        float fFactor = Math.max(0.25f, Math.min(1.0f, (8.5f - meta.portraitFStop) / 7.1f));
        int radius = Math.max(4, Math.round(6 + fFactor * 14));
        fastBoxBlur(blurred, radius);
        fastBoxBlur(blurred, Math.max(3, radius * 2 / 3)); // 2nd pass approximates true Gaussian bokeh!

        // Build sharp subject alpha mask at small size for smooth feathering
        Bitmap maskBmp = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888);
        Canvas mc = new Canvas(maskBmp);
        mc.drawColor(Color.WHITE); // full blur everywhere initially

        Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));

        float cx = meta.subjectNormX * smallW;
        float cy = meta.subjectNormY * smallH;
        float rx = Math.max(smallW * 0.16f, meta.subjectNormW * smallW * 0.85f);
        float ry = Math.max(smallH * 0.16f, meta.subjectNormH * smallH * 0.85f);

        // Erase blur over head / tapped subject with wide creamy radial feather
        float headR = Math.max(rx, ry) * 1.45f;
        clearPaint.setShader(new RadialGradient(
                cx, cy, Math.max(10f, headR),
                new int[]{0xFFFFFFFF, 0xEEFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.48f, 1.0f},
                Shader.TileMode.CLAMP));
        mc.drawCircle(cx, cy, headR, clearPaint);

        if (meta.isFaceTracked) {
            // Keep shoulders & torso sharp below the face
            float torsoCy = cy + ry * 2.15f;
            float torsoR = Math.max(rx * 2.4f, ry * 2.3f);
            clearPaint.setShader(new RadialGradient(
                    cx, torsoCy, Math.max(10f, torsoR),
                    new int[]{0xFFFFFFFF, 0xDDFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.50f, 1.0f},
                    Shader.TileMode.CLAMP));
            mc.drawCircle(cx, torsoCy, torsoR, clearPaint);
        }

        // Apply mask onto blurred bitmap
        Paint maskApply = new Paint(Paint.ANTI_ALIAS_FLAG);
        maskApply.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        Canvas bc = new Canvas(blurred);
        bc.drawBitmap(maskBmp, 0f, 0f, maskApply);
        maskBmp.recycle();

        // Composite creamy blurred background onto sharp source photo
        Canvas outC = new Canvas(src);
        Paint compPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        int alpha = Math.round(255f * Math.max(0.35f, Math.min(0.98f, fFactor * 0.96f)));
        compPaint.setAlpha(alpha);
        outC.drawBitmap(blurred, null, new android.graphics.Rect(0, 0, w, h), compPaint);
        blurred.recycle();
    }

    private static void applyLeicaFilter(Bitmap bmp, int mode) {
        ColorMatrix cm = new ColorMatrix();
        boolean addVignette = false;
        float vignetteAlpha = 0.28f;

        switch (mode) {
            case AppSettings.LEICA_VIBRANT: {
                // Punchy rich colors, gentle contrast lift, warm highlights
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(1.24f);
                ColorMatrix contrast = new ColorMatrix(new float[]{
                        1.08f, 0, 0, 0, -6f,
                        0, 1.06f, 0, 0, -5f,
                        0, 0, 1.04f, 0, -4f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(contrast);
                addVignette = true;
                vignetteAlpha = 0.14f;
                break;
            }
            case AppSettings.LEICA_AUTHENTIC: {
                // Leica Authentic signature: slightly muted natural palette, deep moody shadows, micro-contrast, optical vignette
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(0.92f);
                ColorMatrix tone = new ColorMatrix(new float[]{
                        1.14f, 0.02f, 0, 0, -18f,
                        0, 1.12f, 0, 0, -16f,
                        0, 0, 1.07f, 0, -12f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(tone);
                addVignette = true;
                vignetteAlpha = 0.34f;
                break;
            }
            case AppSettings.LEICA_BW_NAT: {
                // Filmic Leica Monochrome Natural
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(0f);
                ColorMatrix tone = new ColorMatrix(new float[]{
                        1.12f, 0, 0, 0, -12f,
                        0, 1.12f, 0, 0, -12f,
                        0, 0, 1.10f, 0, -10f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(tone);
                addVignette = true;
                vignetteAlpha = 0.20f;
                break;
            }
            case AppSettings.LEICA_BW_HC: {
                // Dramatic Leica Monochrome High Contrast
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(0f);
                ColorMatrix tone = new ColorMatrix(new float[]{
                        1.42f, 0, 0, 0, -48f,
                        0, 1.42f, 0, 0, -48f,
                        0, 0, 1.42f, 0, -48f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(tone);
                addVignette = true;
                vignetteAlpha = 0.36f;
                break;
            }
            default:
                return;
        }

        Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(copy, 0f, 0f, p);
        copy.recycle();

        if (addVignette) {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            float r = (float) Math.hypot(w * 0.5f, h * 0.5f);
            int edgeColor = Color.argb(Math.round(vignetteAlpha * 255f), 0, 0, 0);
            Paint vp = new Paint(Paint.ANTI_ALIAS_FLAG);
            vp.setShader(new RadialGradient(
                    w * 0.5f, h * 0.5f, r,
                    new int[]{0x00000000, 0x00000000, edgeColor},
                    new float[]{0f, 0.56f, 1.0f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, vp);
        }
    }

    private static Bitmap addLeicaWatermark(Bitmap photo, PhotoMeta meta) {
        int w = photo.getWidth();
        int h = photo.getHeight();
        int shortSide = Math.min(w, h);
        int barH = Math.max(96, Math.round(shortSide * 0.125f));

        Bitmap out = Bitmap.createBitmap(w, h + barH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        c.drawBitmap(photo, 0f, 0f, null);

        float padX = shortSide * 0.045f;
        float barTop = h;
        float barCenterY = barTop + barH * 0.5f;

        // Left side: Model name + CINEZOOM subtitle
        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(0xFF111114);
        titlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titlePaint.setTextSize(barH * 0.27f);
        titlePaint.setLetterSpacing(0.03f);

        Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        subPaint.setColor(0xFF76767C);
        subPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        subPaint.setTextSize(barH * 0.165f);
        subPaint.setLetterSpacing(0.08f);

        String deviceName = Build.MODEL != null ? Build.MODEL.toUpperCase(Locale.US) : "REDMI NOTE 8";
        if (deviceName.contains("NOTE 8") || "ginkgo".equalsIgnoreCase(Build.DEVICE)) {
            deviceName = "REDMI NOTE 8";
        }
        String filterTag = getFilterShortLabel(meta.leicaFilter);
        String subLine = "CINEZOOM" + (filterTag.isEmpty() ? "  OPTICS" : ("  ·  " + filterTag));

        c.drawText(deviceName, padX, barCenterY - barH * 0.04f, titlePaint);
        c.drawText(subLine, padX, barCenterY + barH * 0.21f, subPaint);

        // Right side: Camera EXIF readout + timestamp
        Paint metaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        metaPaint.setColor(0xFF151518);
        metaPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        metaPaint.setTextSize(barH * 0.21f);
        metaPaint.setTextAlign(Paint.Align.RIGHT);

        Paint datePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        datePaint.setColor(0xFF88888F);
        datePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        datePaint.setTextSize(barH * 0.155f);
        datePaint.setTextAlign(Paint.Align.RIGHT);

        int eqMm = meta.isUltrawide ? 13 : (meta.isFront ? 24 : 26);
        int denom = (int) Math.max(1, Math.round(1_000_000_000.0 / Math.max(1L, meta.exposureNs)));
        float fVal = meta.portraitBokeh ? meta.portraitFStop : meta.apertureF;
        String exifLine = String.format(Locale.US, "%dmm   f/%.1f   1/%ds   ISO%d", eqMm, fVal, denom, meta.iso);
        String dateLine = new SimpleDateFormat("yyyy.MM.dd  HH:mm", Locale.US).format(new Date());

        float rightX = w - padX;
        c.drawText(exifLine, rightX, barCenterY - barH * 0.05f, metaPaint);
        c.drawText(dateLine, rightX, barCenterY + barH * 0.20f, datePaint);

        // Signature Leica-style red emblem dot + thin vertical divider left of EXIF block
        float exifWidth = Math.max(metaPaint.measureText(exifLine), datePaint.measureText(dateLine));
        float divX = rightX - exifWidth - shortSide * 0.028f;
        if (divX > padX + titlePaint.measureText(deviceName) + barH * 0.7f) {
            Paint divPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            divPaint.setColor(0xFFD6D6DC);
            divPaint.setStrokeWidth(Math.max(1.5f, shortSide * 0.0018f));
            c.drawLine(divX, barCenterY - barH * 0.24f, divX, barCenterY + barH * 0.24f, divPaint);

            // Iconic red lens badge circle
            float dotR = barH * 0.21f;
            float dotCx = divX - shortSide * 0.026f - dotR;
            Paint redDot = new Paint(Paint.ANTI_ALIAS_FLAG);
            redDot.setColor(0xFFE30613);
            c.drawCircle(dotCx, barCenterY, dotR, redDot);

            Paint dotText = new Paint(Paint.ANTI_ALIAS_FLAG);
            dotText.setColor(Color.WHITE);
            dotText.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC));
            dotText.setTextSize(dotR * 0.76f);
            dotText.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = dotText.getFontMetrics();
            c.drawText("Cine", dotCx, barCenterY - (fm.ascent + fm.descent) * 0.5f, dotText);
        }

        return out;
    }

    private static void writeExifMetadata(Context ctx, Uri uri, PhotoMeta meta) {
        try (ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "rw")) {
            if (pfd == null) return;
            ExifInterface exif = new ExifInterface(pfd.getFileDescriptor());
            exif.setAttribute(ExifInterface.TAG_MAKE, "Xiaomi");
            exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL != null ? Build.MODEL : "Redmi Note 8");
            exif.setAttribute("PhotographicSensitivity", String.valueOf(meta.iso));
            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.6f", meta.exposureNs / 1e9));
            exif.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", meta.portraitBokeh ? meta.portraitFStop : meta.apertureF));
            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, Math.round(meta.focalMm * 100) + "/100");
            exif.saveAttributes();
        } catch (Exception e) {
            Log.w(TAG, "EXIF write skipped", e);
        }
    }

    /** Fast O(W*H) separable box blur (2 passes = smooth Gaussian bokeh!) */
    private static void fastBoxBlur(Bitmap bmp, int radius) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (radius < 1 || w < 4 || h < 4) return;
        int[] src = new int[w * h];
        int[] tmp = new int[w * h];
        bmp.getPixels(src, 0, w, 0, 0, w, h);
        int div = radius * 2 + 1;

        // Horizontal pass
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -radius; i <= radius; i++) {
                int p = src[row + Math.max(0, Math.min(w - 1, i))];
                rSum += (p >> 16) & 0xFF;
                gSum += (p >> 8) & 0xFF;
                bSum += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = 0xFF000000 | ((rSum / div) << 16) | ((gSum / div) << 8) | (bSum / div);
                int pOut = src[row + Math.max(0, x - radius)];
                int pIn = src[row + Math.min(w - 1, x + radius + 1)];
                rSum += ((pIn >> 16) & 0xFF) - ((pOut >> 16) & 0xFF);
                gSum += ((pIn >> 8) & 0xFF) - ((pOut >> 8) & 0xFF);
                bSum += (pIn & 0xFF) - (pOut & 0xFF);
            }
        }

        // Vertical pass
        for (int x = 0; x < w; x++) {
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -radius; i <= radius; i++) {
                int p = tmp[Math.max(0, Math.min(h - 1, i)) * w + x];
                rSum += (p >> 16) & 0xFF;
                gSum += (p >> 8) & 0xFF;
                bSum += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                src[y * w + x] = 0xFF000000 | ((rSum / div) << 16) | ((gSum / div) << 8) | (bSum / div);
                int pOut = tmp[Math.max(0, y - radius) * w + x];
                int pIn = tmp[Math.min(h - 1, y + radius + 1) * w + x];
                rSum += ((pIn >> 16) & 0xFF) - ((pOut >> 16) & 0xFF);
                gSum += ((pIn >> 8) & 0xFF) - ((pOut >> 8) & 0xFF);
                bSum += (pIn & 0xFF) - (pOut & 0xFF);
            }
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h);
    }

    public static String getFilterShortLabel(int filter) {
        switch (filter) {
            case AppSettings.LEICA_VIBRANT: return "LEICA VIBRANT";
            case AppSettings.LEICA_AUTHENTIC: return "LEICA AUTHENTIC";
            case AppSettings.LEICA_BW_NAT: return "LEICA B&W NAT";
            case AppSettings.LEICA_BW_HC: return "LEICA B&W HC";
            default: return "";
        }
    }
}
