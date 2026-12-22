package id.ginkgo.cinezoom.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import id.ginkgo.cinezoom.gl.PersonSegmenter;
import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.model.AppSettings;

/**
 * High-quality Photo Post-Processor for CineZoom (Ginkgo Optics):
 * 1. Portrait Mode optical background bokeh via real GeoS + Guided-Filter PersonSegmenter (zero blur when empty!).
 * 2. Tuned Leica color profiles + 3D Cinema LUT / Dual LUT Stacking (1:1 parity with OpenGL preview & MP4).
 * 3. Custom Ginkgo Optics white frame watermark with bespoke vector Ginkgo leaf + aperture emblem & EXIF telemetry.
 * 4. Safe Scoped-Storage EXIF embedding (writes EXIF in temp file before MediaStore commit + OOM fallback).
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
        public boolean mirrorFront = false;
        public float digitalCropZoom = 1.0f;

        // Processing options
        public boolean portraitBokeh = false;
        public float portraitFStop = 2.0f;
        public float subjectNormX = 0.5f;
        public float subjectNormY = 0.45f;
        public float subjectNormW = 0.28f;
        public float subjectNormH = 0.25f;
        public boolean isFaceTracked = false;
        public boolean manualSubjectTapped = false;

        public int leicaFilter = AppSettings.LEICA_OFF;
        public byte[] composedLutRgba = null;
        public boolean leicaWatermark = true;
        public int photoAspectRatio = AppSettings.ASPECT_4_3;
        public LivePhotoBuffer.CaptureTicket livePhotoTicket = null;

        public PhotoMeta copy() {
            PhotoMeta m = new PhotoMeta();
            m.iso = this.iso;
            m.exposureNs = this.exposureNs;
            m.focalMm = this.focalMm;
            m.apertureF = this.apertureF;
            m.isUltrawide = this.isUltrawide;
            m.isFront = this.isFront;
            m.mirrorFront = this.mirrorFront;
            m.digitalCropZoom = this.digitalCropZoom;
            m.portraitBokeh = this.portraitBokeh;
            m.portraitFStop = this.portraitFStop;
            m.subjectNormX = this.subjectNormX;
            m.subjectNormY = this.subjectNormY;
            m.subjectNormW = this.subjectNormW;
            m.subjectNormH = this.subjectNormH;
            m.isFaceTracked = this.isFaceTracked;
            m.manualSubjectTapped = this.manualSubjectTapped;
            m.leicaFilter = this.leicaFilter;
            m.composedLutRgba = this.composedLutRgba;
            m.leicaWatermark = this.leicaWatermark;
            m.photoAspectRatio = this.photoAspectRatio;
            m.livePhotoTicket = this.livePhotoTicket;
            return m;
        }
    }

    public static Uri processAndSave(Context ctx, byte[] jpegBytes, PhotoMeta meta) throws Exception {
        if (meta == null) meta = new PhotoMeta();
        boolean needsCrop = meta.photoAspectRatio != AppSettings.ASPECT_4_3;
        boolean needsDigitalZoom = meta.digitalCropZoom > 1.02f;
        boolean hasLut = meta.composedLutRgba != null && meta.composedLutRgba.length >= LutManager.ATLAS_BYTES;
        boolean needsProcessing = meta.portraitBokeh
                || meta.leicaFilter != AppSettings.LEICA_OFF
                || hasLut
                || meta.leicaWatermark
                || meta.isFront
                || needsCrop
                || needsDigitalZoom;

        if (!needsProcessing) {
            return finalizeAndSave(ctx, jpegBytes, meta);
        }

        // Read EXIF orientation so watermark & portrait bokeh always align upright
        int exifOrientation = ExifInterface.ORIENTATION_NORMAL;
        try {
            ExifInterface srcExif = new ExifInterface(new ByteArrayInputStream(jpegBytes));
            exifOrientation = srcExif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Exception e) {
            Log.w(TAG, "Source EXIF read skipped", e);
        }

        // Decode bounds safely
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return finalizeAndSave(ctx, jpegBytes, meta);
        }

        // Cap >4096px so 48MP photos never OOM on 3GB/4GB RAM devices
        int sample = 1;
        while ((bounds.outWidth / sample) > 4096 || (bounds.outHeight / sample) > 4096) {
            sample *= 2;
        }

        Bitmap work = null;
        try {
            work = decodeAndOrientSafely(jpegBytes, sample, exifOrientation);
            if (work == null) {
                return finalizeAndSave(ctx, jpegBytes, meta);
            }

            // 0a. Ultrawide GPU-matched digital zoom crop (e.g. 0.7x / 0.8x / 0.9x)
            if (needsDigitalZoom) {
                Bitmap zoomed = cropDigitalZoom(work, meta.digitalCropZoom);
                if (zoomed != work) {
                    work.recycle();
                    work = zoomed;
                }
            }

            // 0b. Aspect Ratio Center Crop (4:3, 16:9, or 1:1)
            if (needsCrop) {
                Bitmap cropped = cropToAspectRatio(work, meta.photoAspectRatio);
                if (cropped != work) {
                    work.recycle();
                    work = cropped;
                }
            }

            // 1. Portrait Mode Optical Bokeh (real PersonSegmenter — zero blur when empty!)
            if (meta.portraitBokeh) {
                applyPortraitBokeh(work, meta);
            }

            // 2. Leica Color Grading Filter
            if (meta.leicaFilter != AppSettings.LEICA_OFF) {
                applyLeicaFilter(work, meta.leicaFilter);
            }

            // 2b. 3D Cinema LUT / Dual LUT Stack (exact trilinear 1:1 match with GL preview & MP4)
            if (hasLut) {
                LutManager.applyLutToBitmap(work, meta.composedLutRgba);
            }

            // 2c. Selfie mirror: this device's front HAL already outputs the mirrored (preview-like) JPEG,
            // so un-mirror it when the user wants a non-mirrored (rear-camera-like) result.
            if (meta.isFront && !meta.mirrorFront) {
                android.graphics.Matrix mm = new android.graphics.Matrix();
                mm.postScale(-1f, 1f, work.getWidth() / 2f, work.getHeight() / 2f);
                Bitmap mirrored = Bitmap.createBitmap(work, 0, 0, work.getWidth(), work.getHeight(), mm, true);
                if (mirrored != work) {
                    work.recycle();
                    work = mirrored;
                }
            }

            // 3. Ginkgo Optics Watermark Frame
            if (meta.leicaWatermark) {
                Bitmap framed = addGinkgoWatermark(work, meta);
                if (framed != null && framed != work) {
                    work.recycle();
                    work = framed;
                }
            }

            // Encode JPEG with embedded EXIF in cache temp file BEFORE committing to MediaStore
            // (eliminates Android 11-16 Scoped Storage ExifInterface post-commit write failures)
            byte[] outBytes = compressWithExif(ctx, work, meta);
            return finalizeAndSave(ctx, outBytes, meta);
        } catch (OutOfMemoryError oom) {
            Log.e(TAG, "OOM during photo post-process, falling back to original JPEG", oom);
            if (work != null && !work.isRecycled()) {
                work.recycle();
                work = null;
            }
            System.gc();
            return finalizeAndSave(ctx, jpegBytes, meta);
        } finally {
            if (work != null && !work.isRecycled()) {
                work.recycle();
            }
        }
    }

    private static Uri finalizeAndSave(Context ctx, byte[] finalJpeg, PhotoMeta meta) throws Exception {
        if (meta != null && meta.livePhotoTicket != null) {
            LivePhotoBuffer.CaptureResultData live = meta.livePhotoTicket.await(2600L);
            if (live != null && live.mp4Bytes != null && live.mp4Bytes.length >= 4096) {
                byte[] motionPhotoBytes = LivePhotoBuffer.packageMotionPhotoJpeg(
                        finalJpeg, live.mp4Bytes, live.presentationTimestampUs);
                String mvName = MediaStoreHelper.timestampName("MVIMG", "jpg");
                return MediaStoreHelper.savePhotoBytes(ctx, motionPhotoBytes, mvName, "image/jpeg");
            }
        }
        String name = MediaStoreHelper.timestampName((meta != null && meta.portraitBokeh) ? "PRT" : "IMG", "jpg");
        return MediaStoreHelper.savePhotoBytes(ctx, finalJpeg, name, "image/jpeg");
    }

    private static Bitmap decodeAndOrientSafely(byte[] jpegBytes, int initialSample, int exifOrientation) {
        int sample = Math.max(1, initialSample);
        boolean needsTransform = exifOrientation != ExifInterface.ORIENTATION_NORMAL
                && exifOrientation != ExifInterface.ORIENTATION_UNDEFINED;

        for (int attempt = 0; attempt < 3; attempt++) {
            Bitmap decoded = null;
            try {
                BitmapFactory.Options decOpts = new BitmapFactory.Options();
                decOpts.inSampleSize = sample;
                decOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                // Directly mutable when no rotation needed -> avoids a 48MB duplicate allocation!
                decOpts.inMutable = !needsTransform;
                decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, decOpts);
                if (decoded == null) return null;

                Bitmap work = decoded;
                if (needsTransform) {
                    Matrix m = buildExifMatrix(exifOrientation);
                    if (!m.isIdentity()) {
                        Bitmap transformed = Bitmap.createBitmap(
                                decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), m, true);
                        if (transformed != decoded) decoded.recycle();
                        work = transformed;
                    }
                }
                if (!work.isMutable()) {
                    Bitmap mut = work.copy(Bitmap.Config.ARGB_8888, true);
                    work.recycle();
                    work = mut;
                }
                return work;
            } catch (OutOfMemoryError oom) {
                Log.w(TAG, "Decode/orient OOM at sample=" + sample + ", retrying smaller", oom);
                if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                sample *= 2;
                System.gc();
            }
        }
        return null;
    }

    private static Matrix buildExifMatrix(int orientation) {
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.setScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.setRotate(180f);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.setRotate(180f);
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.setRotate(90f);
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.setRotate(90f);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.setRotate(-90f);
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.setRotate(270f);
                break;
            default:
                break;
        }
        return m;
    }

    private static byte[] compressWithExif(Context ctx, Bitmap bmp, PhotoMeta meta) throws Exception {
        File tmp = null;
        try {
            tmp = File.createTempFile("cinezoom_out_", ".jpg", ctx.getCacheDir());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 96, fos);
                fos.flush();
            }
            try {
                ExifInterface exif = new ExifInterface(tmp.getAbsolutePath());
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));
                exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER != null ? Build.MANUFACTURER : "Xiaomi");
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL != null ? Build.MODEL : "Redmi Note 8");
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "CineZoom Ginkgo Optics");
                int safeIso = Math.max(50, meta.iso);
                long safeExpNs = Math.max(10_000L, meta.exposureNs);
                float safeAp = (meta.portraitBokeh ? meta.portraitFStop : meta.apertureF);
                if (safeAp <= 0.5f || Float.isNaN(safeAp)) safeAp = 1.8f;
                float safeFocal = (meta.focalMm > 0.5f && !Float.isNaN(meta.focalMm)) ? meta.focalMm : 4.74f;

                exif.setAttribute("PhotographicSensitivity", String.valueOf(safeIso));
                exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.6f", safeExpNs / 1e9));
                exif.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", safeAp));
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, Math.round(safeFocal * 100) + "/100");
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,
                        new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date()));
                exif.saveAttributes();
            } catch (Exception e) {
                Log.w(TAG, "Temp EXIF embed skipped", e);
            }

            byte[] buf = new byte[(int) tmp.length()];
            try (FileInputStream fis = new FileInputStream(tmp)) {
                int off = 0;
                while (off < buf.length) {
                    int n = fis.read(buf, off, buf.length - off);
                    if (n < 0) break;
                    off += n;
                }
            }
            return buf;
        } catch (Exception e) {
            Log.w(TAG, "Cache JPEG path failed, compressing in memory", e);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512 * 1024);
            bmp.compress(Bitmap.CompressFormat.JPEG, 96, baos);
            return baos.toByteArray();
        } finally {
            if (tmp != null && tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    private static Bitmap cropToAspectRatio(Bitmap src, int aspectMode) {
        int w = src.getWidth();
        int h = src.getHeight();
        boolean isPortrait = h >= w;
        float targetRatio; // target W/H
        if (aspectMode == AppSettings.ASPECT_1_1) {
            targetRatio = 1.0f;
        } else if (aspectMode == AppSettings.ASPECT_16_9) {
            targetRatio = isPortrait ? (9f / 16f) : (16f / 9f);
        } else {
            return src;
        }

        float curRatio = w / (float) Math.max(1, h);
        if (Math.abs(curRatio - targetRatio) < 0.015f) return src;

        int newW = w;
        int newH = h;
        if (curRatio > targetRatio) {
            newW = Math.max(64, Math.round(h * targetRatio));
        } else {
            newH = Math.max(64, Math.round(w / targetRatio));
        }
        int x = Math.max(0, (w - newW) / 2);
        int y = Math.max(0, (h - newH) / 2);
        Bitmap cropped = Bitmap.createBitmap(src, x, y, newW, newH);
        if (!cropped.isMutable()) {
            Bitmap mut = cropped.copy(Bitmap.Config.ARGB_8888, true);
            cropped.recycle();
            return mut;
        }
        return cropped;
    }

    private static Bitmap cropDigitalZoom(Bitmap src, float zoom) {
        if (zoom <= 1.02f) return src;
        int w = src.getWidth();
        int h = src.getHeight();
        int newW = Math.max(64, Math.round(w / zoom));
        int newH = Math.max(64, Math.round(h / zoom));
        int x = Math.max(0, (w - newW) / 2);
        int y = Math.max(0, (h - newH) / 2);
        Bitmap cropped = Bitmap.createBitmap(src, x, y, newW, newH);
        if (!cropped.isMutable()) {
            Bitmap mut = cropped.copy(Bitmap.Config.ARGB_8888, true);
            cropped.recycle();
            return mut;
        }
        return cropped;
    }

    /**
     * Real Edge-Preserving Portrait Mode Optical Bokeh:
     * 1. Zero blur when pointing at an empty scene (only activates if a face is detected OR user tapped a subject!).
     * 2. Uses PersonSegmenter (GeoS Geodesic Foreground Propagation + Guided Image Filter) so bokeh hugs
     *    actual hair, head, shoulders, and foreground contours instead of a fake circle/oval.
     * 3. Background-weighted 2-pass optical blur so sharp foreground colors NEVER bleed a milky halo outward!
     */
    private static void applyPortraitBokeh(Bitmap src, PhotoMeta meta) {
        int w = src.getWidth();
        int h = src.getHeight();
        int smallW = Math.max(160, Math.min(260, w / 10));
        smallW = smallW & ~1; // even width for FaceDetector compatibility
        int smallH = Math.max(160, Math.round(smallW * (h / (float) Math.max(1, w))));

        Bitmap smallSrc = Bitmap.createScaledBitmap(src, smallW, smallH, true);
        int[] srcPx = new int[smallW * smallH];
        smallSrc.getPixels(srcPx, 0, smallW, 0, 0, smallW, smallH);
        smallSrc.recycle();

        boolean hasFace = meta.isFaceTracked;
        boolean hasManual = meta.manualSubjectTapped;
        // Front-camera Camera2 JPEGs are unmirrored while live preview was mirrored -> flip X!
        float subjX = meta.isFront ? (1.0f - meta.subjectNormX) : meta.subjectNormX;
        float subjY = meta.subjectNormY;
        float subjW = meta.subjectNormW;
        float subjH = meta.subjectNormH;

        // If Camera2 HAL didn't report a face at shutter time and user didn't tap, check photo with FaceDetector
        if (!hasFace && !hasManual) {
            float[] det = new float[4];
            if (PersonSegmenter.detectFace(srcPx, smallW, smallH, det)) {
                hasFace = true;
                subjX = det[0];
                subjY = det[1];
                subjW = det[2];
                subjH = det[3];
            } else {
                // Empty scene / no subject -> keep photo 100% sharp (NO default round blur!)
                return;
            }
        }

        float[] mask = new float[smallW * smallH];
        boolean ok = PersonSegmenter.computeMask(
                srcPx, smallW, smallH,
                hasFace, hasManual,
                subjX, subjY, subjW, subjH,
                mask);
        if (!ok) return;

        // Background-Weighted 2-Pass Separable Optical Blur (foreground NEVER bleeds halo into background!)
        float fFactor = Math.max(0.25f, Math.min(1.0f, (8.5f - meta.portraitFStop) / 7.1f));
        int radius = Math.max(5, Math.round(7 + fFactor * 14));
        int[] blurredBg = weightedBackgroundBlur(srcPx, mask, smallW, smallH, radius);
        blurredBg = weightedBackgroundBlur(blurredBg, mask, smallW, smallH, Math.max(3, radius * 2 / 3));

        // Pack final RGBA overlay (RGB = clean background bokeh, Alpha = refined contour mask * fStop strength)
        float strength = Math.max(0.38f, Math.min(0.98f, fFactor * 0.97f));
        for (int i = 0; i < blurredBg.length; i++) {
            float m = mask[i];
            float smoothM = m * m * (3f - 2f * m) * strength;
            int a = Math.max(0, Math.min(255, Math.round(smoothM * 255f)));
            blurredBg[i] = (a << 24) | (blurredBg[i] & 0x00FFFFFF);
        }

        Bitmap bokehOverlay = Bitmap.createBitmap(smallW, smallH, Bitmap.Config.ARGB_8888);
        bokehOverlay.setPixels(blurredBg, 0, smallW, 0, 0, smallW, smallH);

        Canvas outC = new Canvas(src);
        Paint compPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        outC.drawBitmap(bokehOverlay, null, new Rect(0, 0, w, h), compPaint);
        bokehOverlay.recycle();
    }

    /** Background-weighted separable box blur: prevents foreground subject colors from bleeding into bokeh */
    private static int[] weightedBackgroundBlur(int[] src, float[] bgMask, int w, int h, int radius) {
        int[] tmp = new int[w * h];
        int[] dst = new int[w * h];
        float[] tmpW = new float[w * h];
        if (radius < 1 || w < 4 || h < 4) return src.clone();

        // Horizontal pass
        for (int y = 0; y < h; y++) {
            int row = y * w;
            float rSum = 0f, gSum = 0f, bSum = 0f, wSum = 0f;
            for (int i = -radius; i <= radius; i++) {
                int idx = row + Math.max(0, Math.min(w - 1, i));
                float wt = 0.08f + bgMask[idx];
                int p = src[idx];
                rSum += ((p >> 16) & 0xFF) * wt;
                gSum += ((p >> 8) & 0xFF) * wt;
                bSum += (p & 0xFF) * wt;
                wSum += wt;
            }
            for (int x = 0; x < w; x++) {
                float inv = 1f / Math.max(0.001f, wSum);
                int r = Math.max(0, Math.min(255, Math.round(rSum * inv)));
                int g = Math.max(0, Math.min(255, Math.round(gSum * inv)));
                int b = Math.max(0, Math.min(255, Math.round(bSum * inv)));
                tmp[row + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                tmpW[row + x] = 0.08f + bgMask[row + x];

                int outIdx = row + Math.max(0, x - radius);
                int inIdx = row + Math.min(w - 1, x + radius + 1);
                float wOut = 0.08f + bgMask[outIdx];
                float wIn = 0.08f + bgMask[inIdx];
                int pOut = src[outIdx];
                int pIn = src[inIdx];
                rSum += ((pIn >> 16) & 0xFF) * wIn - ((pOut >> 16) & 0xFF) * wOut;
                gSum += ((pIn >> 8) & 0xFF) * wIn - ((pOut >> 8) & 0xFF) * wOut;
                bSum += (pIn & 0xFF) * wIn - (pOut & 0xFF) * wOut;
                wSum += wIn - wOut;
            }
        }

        // Vertical pass
        for (int x = 0; x < w; x++) {
            float rSum = 0f, gSum = 0f, bSum = 0f, wSum = 0f;
            for (int i = -radius; i <= radius; i++) {
                int idx = Math.max(0, Math.min(h - 1, i)) * w + x;
                float wt = tmpW[idx];
                int p = tmp[idx];
                rSum += ((p >> 16) & 0xFF) * wt;
                gSum += ((p >> 8) & 0xFF) * wt;
                bSum += (p & 0xFF) * wt;
                wSum += wt;
            }
            for (int y = 0; y < h; y++) {
                float inv = 1f / Math.max(0.001f, wSum);
                int r = Math.max(0, Math.min(255, Math.round(rSum * inv)));
                int g = Math.max(0, Math.min(255, Math.round(gSum * inv)));
                int b = Math.max(0, Math.min(255, Math.round(bSum * inv)));
                dst[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;

                int outIdx = Math.max(0, y - radius) * w + x;
                int inIdx = Math.min(h - 1, y + radius + 1) * w + x;
                float wOut = tmpW[outIdx];
                float wIn = tmpW[inIdx];
                int pOut = tmp[outIdx];
                int pIn = tmp[inIdx];
                rSum += ((pIn >> 16) & 0xFF) * wIn - ((pOut >> 16) & 0xFF) * wOut;
                gSum += ((pIn >> 8) & 0xFF) * wIn - ((pOut >> 8) & 0xFF) * wOut;
                bSum += (pIn & 0xFF) * wIn - (pOut & 0xFF) * wOut;
                wSum += wIn - wOut;
            }
        }
        return dst;
    }

    private static void applyLeicaFilter(Bitmap bmp, int mode) {
        ColorMatrix cm = new ColorMatrix();
        boolean addVignette = false;
        float vignetteAlpha = 0.28f;
        float vignetteInnerStop = 0.54f;

        switch (mode) {
            case AppSettings.LEICA_VIBRANT: {
                // Leica Vibrant: luminous clean colors, punchy contrast, warm highlight glow
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(1.26f);
                ColorMatrix contrast = new ColorMatrix(new float[]{
                        1.09f, 0.01f, 0, 0, -6f,
                        0, 1.07f, 0, 0, -5f,
                        0, 0, 1.04f, 0, -4f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(contrast);
                addVignette = true;
                vignetteAlpha = 0.14f;
                vignetteInnerStop = 0.62f;
                break;
            }
            case AppSettings.LEICA_AUTHENTIC: {
                // Refined Leica Authentic:
                // - Restrained natural saturation (0.89), deep velvety shadows (-22 toe),
                //   sculpted micro-contrast (1.20), warm highlight roll-off, subtle optical vignette
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(0.89f);
                ColorMatrix tone = new ColorMatrix(new float[]{
                        1.21f, 0.025f, -0.015f, 0, -23f,
                        0.005f, 1.18f, 0.005f, 0, -21f,
                        -0.01f, 0.01f, 1.11f, 0, -14f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(tone);
                addVignette = true;
                vignetteAlpha = 0.38f;
                vignetteInnerStop = 0.46f;
                break;
            }
            case AppSettings.LEICA_BW_NAT: {
                // Filmic Leica Monochrome Natural
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(0f);
                ColorMatrix tone = new ColorMatrix(new float[]{
                        1.15f, 0, 0, 0, -14f,
                        0, 1.15f, 0, 0, -14f,
                        0, 0, 1.12f, 0, -12f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(tone);
                addVignette = true;
                vignetteAlpha = 0.22f;
                vignetteInnerStop = 0.54f;
                break;
            }
            case AppSettings.LEICA_BW_HC: {
                // Dramatic Leica Monochrome High Contrast
                ColorMatrix sat = new ColorMatrix();
                sat.setSaturation(0f);
                ColorMatrix tone = new ColorMatrix(new float[]{
                        1.46f, 0, 0, 0, -52f,
                        0, 1.46f, 0, 0, -52f,
                        0, 0, 1.46f, 0, -52f,
                        0, 0, 0, 1f, 0
                });
                cm.postConcat(sat);
                cm.postConcat(tone);
                addVignette = true;
                vignetteAlpha = 0.38f;
                vignetteInnerStop = 0.45f;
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
            int midColor = Color.argb(Math.round(vignetteAlpha * 0.35f * 255f), 0, 0, 0);
            int edgeColor = Color.argb(Math.round(vignetteAlpha * 255f), 0, 0, 0);
            Paint vp = new Paint(Paint.ANTI_ALIAS_FLAG);
            vp.setShader(new RadialGradient(
                    w * 0.5f, h * 0.5f, r,
                    new int[]{0x00000000, 0x00000000, midColor, edgeColor},
                    new float[]{0f, vignetteInnerStop, (vignetteInnerStop + 1f) * 0.52f, 1.0f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, vp);
        }
    }

    /**
     * Original Ginkgo Optics Bottom Frame Watermark:
     * - Crisp pure-white gallery mat with subtle top hairline separator
     * - Responsive auto-fit typography so narrow portrait photos NEVER overlap or drop the logo
     * - Bespoke vector Ginkgo Leaf + Aperture Ring optical emblem (no external bitmap needed!)
     */
    private static Bitmap addGinkgoWatermark(Bitmap photo, PhotoMeta meta) {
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

        String deviceName = Build.MODEL != null ? Build.MODEL.toUpperCase(Locale.US) : "REDMI NOTE 8";
        if (deviceName.contains("NOTE 8") || "ginkgo".equalsIgnoreCase(Build.DEVICE)) {
            deviceName = "REDMI NOTE 8";
        }
        String subLine = "GINKGO OPTICS";

        int eqMm = meta.isUltrawide ? 13 : (meta.isFront ? 24 : 26);
        float fVal = meta.portraitBokeh ? meta.portraitFStop : meta.apertureF;
        if (fVal <= 0.5f || Float.isNaN(fVal)) fVal = 1.8f;
        int safeIso = Math.max(50, meta.iso);
        String shutterStr = formatShutterSpeed(meta.exposureNs);
        String exifLine = String.format(Locale.US, "%dmm  f/%.1f  %s  ISO%d", eqMm, fVal, shutterStr, safeIso);
        String dateLine = new SimpleDateFormat("yyyy.MM.dd  HH:mm", Locale.US).format(new Date());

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
        drawGinkgoOpticsLogo(c, emblemCx, barCenterY, emblemR);

        return out;
    }

    /**
     * Original Vector Emblem for Ginkgo Optics (Redmi Note 8 'ginkgo'):
     * A precision crimson optical badge containing a symmetrical twin-lobed Ginkgo biloba leaf
     * fused with a minimalist aperture lens ring at its center.
     */
    public static void drawGinkgoOpticsLogo(Canvas c, float cx, float cy, float r) {
        // 1. Subtle drop shadow for optical depth on white matte frame
        Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowPaint.setColor(0x1F000000);
        c.drawCircle(cx, cy + r * 0.05f, r * 1.02f, shadowPaint);

        // 2. Signature crimson-obsidian radial optical disc
        Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        discPaint.setShader(new LinearGradient(
                cx - r * 0.6f, cy - r,
                cx + r * 0.6f, cy + r,
                new int[]{0xFFE81D27, 0xFFC80C17, 0xFF9F0812},
                new float[]{0f, 0.58f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, discPaint);

        // 3. Delicate inner metallic optical ring
        Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(0x52FFFFFF);
        ringPaint.setStrokeWidth(Math.max(1f, r * 0.055f));
        c.drawCircle(cx, cy, r * 0.88f, ringPaint);

        // 4. Stylized symmetrical Ginkgo biloba fan leaf (two lobes + top cleft + slender stem)
        Path leaf = new Path();
        float stemTopY = cy + r * 0.24f;
        float stemBotY = cy + r * 0.60f;
        float topNotchY = cy - r * 0.25f;
        float lobeTopY = cy - r * 0.58f;
        float wingX = r * 0.58f;
        float wingY = cy - r * 0.14f;

        // Start at base of leaf fan
        leaf.moveTo(cx, stemTopY);
        // Left outer sweep up to left lobe crest
        leaf.cubicTo(
                cx - r * 0.30f, cy + r * 0.14f,
                cx - wingX, cy + r * 0.04f,
                cx - wingX * 0.90f, wingY);
        leaf.cubicTo(
                cx - r * 0.50f, cy - r * 0.44f,
                cx - r * 0.26f, lobeTopY,
                cx - r * 0.08f, lobeTopY + r * 0.06f);
        // Signature Ginkgo central V-cleft
        leaf.quadTo(cx - r * 0.02f, cy - r * 0.42f, cx, topNotchY);
        leaf.quadTo(cx + r * 0.02f, cy - r * 0.42f, cx + r * 0.08f, lobeTopY + r * 0.06f);
        // Right lobe crest down to right outer sweep
        leaf.cubicTo(
                cx + r * 0.26f, lobeTopY,
                cx + r * 0.50f, cy - r * 0.44f,
                cx + wingX * 0.90f, wingY);
        leaf.cubicTo(
                cx + wingX, cy + r * 0.04f,
                cx + r * 0.30f, cy + r * 0.14f,
                cx, stemTopY);
        leaf.close();

        Paint leafPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        leafPaint.setColor(Color.WHITE);
        leafPaint.setStyle(Paint.Style.FILL);
        c.drawPath(leaf, leafPaint);

        // Slender tapering petiole stem curving delicately downward
        Paint stemPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        stemPaint.setColor(Color.WHITE);
        stemPaint.setStyle(Paint.Style.STROKE);
        stemPaint.setStrokeWidth(Math.max(1.2f, r * 0.095f));
        stemPaint.setStrokeCap(Paint.Cap.ROUND);
        Path stem = new Path();
        stem.moveTo(cx, stemTopY - r * 0.04f);
        stem.quadTo(cx + r * 0.02f, cy + r * 0.44f, cx - r * 0.07f, stemBotY);
        c.drawPath(stem, stemPaint);

        // 5. Cut-out aperture lens iris ring in the heart of the Ginkgo leaf (crimson core + gold glint)
        float irisCy = cy - r * 0.06f;
        Paint irisCutPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        irisCutPaint.setColor(0xFFC80C17);
        c.drawCircle(cx, irisCy, r * 0.155f, irisCutPaint);

        Paint irisCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        irisCorePaint.setColor(Color.WHITE);
        c.drawCircle(cx, irisCy, r * 0.072f, irisCorePaint);

        // Subtle leaf-vein / shutter-blade accent lines radiating from iris
        Paint veinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        veinPaint.setColor(0x45C80C17);
        veinPaint.setStrokeWidth(Math.max(0.8f, r * 0.032f));
        veinPaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx - r * 0.14f, irisCy - r * 0.10f, cx - r * 0.34f, cy - r * 0.34f, veinPaint);
        c.drawLine(cx + r * 0.14f, irisCy - r * 0.10f, cx + r * 0.34f, cy - r * 0.34f, veinPaint);
    }

    private static String formatShutterSpeed(long exposureNs) {
        if (exposureNs <= 0L) return "1/100s";
        if (exposureNs >= 950_000_000L) {
            double sec = exposureNs / 1_000_000_000.0;
            if (Math.abs(sec - Math.round(sec)) < 0.08) {
                return Math.round(sec) + "s";
            }
            return String.format(Locale.US, "%.1fs", sec);
        }
        int denom = (int) Math.max(1, Math.round(1_000_000_000.0 / exposureNs));
        return "1/" + denom + "s";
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
