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
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import id.ginkgo.cinezoom.segmentation.SceneSegmenter;
import id.ginkgo.cinezoom.segmentation.Segmenters;
import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.ClipLayout;
import id.ginkgo.cinezoom.model.ExposureBlend;
import id.ginkgo.cinezoom.gl.GyroStabilizer;
import id.ginkgo.cinezoom.gl.LiveClipFramer;
import id.ginkgo.cinezoom.media.watermark.VideoOverlay;
import id.ginkgo.cinezoom.media.watermark.WatermarkInfo;
import id.ginkgo.cinezoom.media.watermark.WatermarkRenderer;
import id.ginkgo.cinezoom.media.watermark.Watermarks;
import id.ginkgo.cinezoom.model.WatermarkStyle;
import id.ginkgo.cinezoom.util.DeviceName;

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
        /** 35mm equivalent of the lens that took the photo, 0 when unknown. */
        public float equivalentFocalMm = 0f;
        public boolean isFront = false;
        public boolean flipFront = false;
        public boolean isUltrawide = false;
        public float[] auxColorGain = null;
        /** Spend more time on a better portrait blur. */
        public boolean finishing = false;
        /** Take several frames and merge them for more detail and less noise. */
        public boolean multiFrame = false;
        public WatermarkStyle watermarkStyle = WatermarkStyle.GINKGO;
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
        /** The clip arrives unmirrored; turn it over to match a mirrored selfie. */
        public boolean mirrorClip = false;
        /** Camera timestamps of the frames. */
        public long[] takenNs = null;
        /** Place in a series taken with the shutter held, 0 for a single photo. */
        public int seriesNumber = 0;
        /** The frame that became the photo. */
        int reference = 0;
        /** When the shutter was pressed. */
        public long pressedMs = System.currentTimeMillis();

        /** Set when this shot is one half of a double exposure. */
        public DoubleExposure doubleExposure = null;
        public ExposureBlend exposureBlend = ExposureBlend.AVERAGE;
        /** Clockwise degrees from the phone's portrait view to the upright picture. */
        public int exposureTurn = 0;

        public PhotoMeta copy() {
            PhotoMeta m = new PhotoMeta();
            m.iso = this.iso;
            m.exposureNs = this.exposureNs;
            m.focalMm = this.focalMm;
            m.apertureF = this.apertureF;
            m.equivalentFocalMm = this.equivalentFocalMm;
            m.isFront = this.isFront;
            m.flipFront = this.flipFront;
            m.isUltrawide = this.isUltrawide;
            m.auxColorGain = this.auxColorGain != null ? this.auxColorGain.clone() : null;
            m.finishing = this.finishing;
            m.multiFrame = this.multiFrame;
            m.watermarkStyle = this.watermarkStyle;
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
            m.mirrorClip = this.mirrorClip;
            m.seriesNumber = this.seriesNumber;
            m.takenNs = this.takenNs;
            m.pressedMs = this.pressedMs;
            m.doubleExposure = this.doubleExposure;
            m.exposureBlend = this.exposureBlend;
            m.exposureTurn = this.exposureTurn;
            return m;
        }
    }

    /** @return the saved photo, or null when it was kept as the first half of a double exposure. */
    public static Uri processAndSave(Context ctx, byte[] jpegBytes, PhotoMeta meta) throws Exception {
        return processAndSave(ctx, java.util.Collections.singletonList(jpegBytes), meta);
    }

    /** @param frames one JPEG, or a burst of the same scene to merge */
    public static Uri processAndSave(Context ctx, List<byte[]> frames, PhotoMeta meta) throws Exception {
        if (meta == null) meta = new PhotoMeta();
        boolean burst = frames.size() > 1;
        int reference = burst ? BurstProcessor.sharpest(frames) : 0;
        final byte[] jpegBytes = frames.get(reference);
        meta.reference = reference;
        boolean needsCrop = meta.photoAspectRatio != AppSettings.ASPECT_4_3;
        boolean needsDigitalZoom = meta.digitalCropZoom > 1.02f;
        boolean hasLut = meta.composedLutRgba != null && meta.composedLutRgba.length >= LutManager.ATLAS_BYTES;
        boolean needsProcessing = burst
                || meta.isUltrawide
                || meta.portraitBokeh
                || meta.doubleExposure != null
                || meta.leicaFilter != AppSettings.LEICA_OFF
                || hasLut
                || meta.leicaWatermark
                || (meta.isFront && meta.flipFront)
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

        // Up to 20 MP fits into memory; 48MP photos would not on 3GB/4GB RAM devices
        int sample = 1;
        while ((bounds.outWidth / sample) * (long) (bounds.outHeight / sample) > 20_500_000L) {
            sample *= 2;
        }

        Bitmap work = null;
        try {
            if (burst) {
                work = BurstProcessor.merge(frames, reference, sample);
                if (work != null) work = orient(work, exifOrientation);
            }
            if (work == null) work = decodeAndOrientSafely(jpegBytes, sample, exifOrientation);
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

            // 0c. Ultrawide software detail recovery + Main-matched color/contrast grading
            if (meta.isUltrawide) {
                applyUltrawideEnhance(work, meta.auxColorGain);
            }

            // 1. Portrait Mode Optical Bokeh (real PersonSegmenter — zero blur when empty!)
            if (meta.portraitBokeh) {
                applyPortraitBokeh(ctx, work, meta);
            }

            // Mirrored before blending, so that both halves match the viewfinder
            boolean flip = meta.isFront && meta.flipFront;
            if (meta.doubleExposure != null) {
                if (flip) work = mirrored(work);
                flip = false;
                if (!meta.doubleExposure.add(work, meta.exposureTurn, meta.exposureBlend)) {
                    work = null; // now owned by the double exposure
                    return null;
                }
            }

            // 2. Leica Color Grading Filter
            if (meta.leicaFilter != AppSettings.LEICA_OFF) {
                applyLeicaFilter(work, meta.leicaFilter);
            }

            // 2b. 3D Cinema LUT / Dual LUT Stack (exact trilinear 1:1 match with GL preview & MP4)
            if (hasLut) {
                LutManager.applyLutToBitmap(work, meta.composedLutRgba);
            }

            // 2c. Selfie mirror: some front HALs already mirror the JPEG and most do not; flip
            // whenever the file does not yet match what the user chose.
            if (flip) work = mirrored(work);

            // 3. Ginkgo Optics Watermark Frame
            int pictureW = work.getWidth(), pictureH = work.getHeight();
            boolean framedStill = false;
            if (meta.leicaWatermark) {
                Bitmap framed = Watermarks.of(meta.watermarkStyle).render(work, captionFor(meta));
                if (framed != null && framed != work) {
                    work.recycle();
                    work = framed;
                    framedStill = true;
                }
            }

            // Encode JPEG with embedded EXIF in cache temp file BEFORE committing to MediaStore
            // (eliminates Android 11-16 Scoped Storage ExifInterface post-commit write failures)
            byte[] outBytes = compressWithExif(ctx, work, meta);
            VideoOverlay overlay = null;
            if (meta.livePhotoTicket != null && (meta.leicaWatermark || meta.mirrorClip)) {
                overlay = overlayFor(work, framedStill, pictureW, pictureH, meta);
            }
            work.recycle();
            work = null; // room for the video encoder
            return finalizeAndSave(ctx, outBytes, meta, overlay);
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

    /** @return the picture flipped left to right; the original is recycled. */
    private static Bitmap mirrored(Bitmap picture) {
        Matrix flip = new Matrix();
        flip.postScale(-1f, 1f, picture.getWidth() / 2f, picture.getHeight() / 2f);
        Bitmap out = Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), picture.getHeight(), flip, true);
        if (out != picture) picture.recycle();
        if (out.isMutable()) return out;
        Bitmap editable = out.copy(Bitmap.Config.ARGB_8888, true);
        out.recycle();
        return editable;
    }

    /** Applies the chosen look and watermark to a stitched panorama and saves it. */
    public static Uri savePanorama(Context ctx, Bitmap panorama, PhotoMeta meta) throws Exception {
        Bitmap work = panorama;
        if (meta.leicaFilter != AppSettings.LEICA_OFF) applyLeicaFilter(work, meta.leicaFilter);
        if (meta.composedLutRgba != null && meta.composedLutRgba.length >= LutManager.ATLAS_BYTES) {
            LutManager.applyLutToBitmap(work, meta.composedLutRgba);
        }
        if (meta.leicaWatermark) {
            Bitmap framed = Watermarks.of(meta.watermarkStyle).render(work, captionFor(meta));
            if (framed != work) {
                work.recycle();
                work = framed;
            }
        }
        byte[] jpeg = compressWithExif(ctx, work, meta);
        work.recycle();
        return MediaStoreHelper.savePhotoBytes(ctx, jpeg,
                MediaStoreHelper.timestampName("PANO", "jpg"), "image/jpeg");
    }

    /** The frame of the finished still in the size of a video, open where the picture goes. */
    private static VideoOverlay overlayFor(Bitmap still, boolean framed, int pictureW, int pictureH, PhotoMeta meta) {
        int[] size = ClipLayout.sizeLike(still.getWidth(), still.getHeight());
        WatermarkRenderer style = Watermarks.of(meta.watermarkStyle);
        if (framed) return VideoOverlay.fromStill(still, style.photoOrigin(pictureW, pictureH), pictureW, pictureH, size[0], size[1]);
        if (meta.leicaWatermark) return VideoOverlay.create(style, captionFor(meta), size[0], size[1]);
        return VideoOverlay.empty(size[0], size[1]);
    }

    /** Puts the clip into the frame of the still; without success the bare clip has to do. */
    private static byte[] frameClip(Context ctx, byte[] clip, VideoOverlay overlay, boolean mirror) {
        File in = null, out = null;
        try {
            in = File.createTempFile("live_in_", ".mp4", ctx.getCacheDir());
            out = File.createTempFile("live_out_", ".mp4", ctx.getCacheDir());
            Files.write(in.toPath(), clip);
            long started = System.currentTimeMillis();
            LiveClipFramer.process(in, overlay.bitmap, overlay.content, mirror, out);
            Log.i(TAG, "Live Photo framed in " + (System.currentTimeMillis() - started) + " ms");
            return Files.readAllBytes(out.toPath());
        } catch (Throwable e) {
            Log.w(TAG, "Live Photo keeps its bare clip", e);
            return clip;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            if (in != null) in.delete();
            //noinspection ResultOfMethodCallIgnored
            if (out != null) out.delete();
        }
    }

    private static Uri finalizeAndSave(Context ctx, byte[] finalJpeg, PhotoMeta meta) throws Exception {
        return finalizeAndSave(ctx, finalJpeg, meta, null);
    }

    private static Uri finalizeAndSave(Context ctx, byte[] finalJpeg, PhotoMeta meta, VideoOverlay overlay)
            throws Exception {
        if (meta != null && meta.livePhotoTicket != null) {
            LivePhotoBuffer.CaptureResultData live = meta.livePhotoTicket.await(2600L);
            if (live != null && live.mp4Bytes != null && live.mp4Bytes.length >= 4096) {
                byte[] clip = overlay == null ? live.mp4Bytes
                        : frameClip(ctx, live.mp4Bytes, overlay, meta.mirrorClip);
                long moment = live.presentationTimestampUs;
                if (meta.takenNs != null && meta.reference < meta.takenNs.length) {
                    // The clock of the camera may differ from System.nanoTime by the time asleep
                    long taken = GyroStabilizer.sinceBoot(meta.takenNs[meta.reference])
                            - (SystemClock.elapsedRealtimeNanos() - System.nanoTime());
                    moment = Math.max(0L, Math.min(live.durationUs, meta.livePhotoTicket.momentOf(taken)));
                }
                byte[] motionPhotoBytes = LivePhotoBuffer.packageMotionPhotoJpeg(finalJpeg, clip, moment);
                String mvName = MediaStoreHelper.timestampName("MVIMG", "jpg");
                return MediaStoreHelper.savePhotoBytes(ctx, motionPhotoBytes, mvName, "image/jpeg");
            }
        }
        if (meta != null && meta.seriesNumber > 0) {
            return MediaStoreHelper.savePhotoBytes(ctx, finalJpeg, String.format(Locale.US, "BURST_%s_%02d.jpg",
                    new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(meta.pressedMs)),
                    meta.seriesNumber), "image/jpeg");
        }
        String name = MediaStoreHelper.timestampName(meta == null ? "IMG"
                : meta.doubleExposure != null ? "DBL" : meta.portraitBokeh ? "PRT" : "IMG", "jpg");
        return MediaStoreHelper.savePhotoBytes(ctx, finalJpeg, name, "image/jpeg");
    }

    /** Turns a picture upright; the given one is recycled when a new one is made. */
    private static Bitmap orient(Bitmap picture, int exifOrientation) {
        Matrix m = buildExifMatrix(exifOrientation);
        if (m.isIdentity()) return picture;
        Bitmap turned = Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), picture.getHeight(), m, true);
        if (turned != picture) picture.recycle();
        if (turned.isMutable()) return turned;
        Bitmap editable = turned.copy(Bitmap.Config.ARGB_8888, true);
        turned.recycle();
        return editable;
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
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL != null ? Build.MODEL : "Android");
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
                        new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(meta.pressedMs)));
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
     * Portrait mode background blur. A tapped object stays sharp; otherwise the people, or
     * the object in the middle. Nothing is blurred when none of those is found.
     * The finishing option works at a higher resolution, checks every result twice and
     * renders round lens-like highlights.
     */
    private static void applyPortraitBokeh(Context ctx, Bitmap src, PhotoMeta meta) {
        int w = src.getWidth();
        int h = src.getHeight();
        int longSide = Math.max(w, h);

        float analysisScale = Math.min(1f, (meta.finishing ? 1600f : 1024f) / longSide);
        int analysisW = Math.max(16, Math.round(w * analysisScale));
        int analysisH = Math.max(16, Math.round(h * analysisScale));
        float maskScale = Math.min(1f, (meta.finishing ? 1280f : 768f) / longSide);
        int smallW = Math.max(16, Math.round(w * maskScale));
        int smallH = Math.max(16, Math.round(h * maskScale));

        // The subject is in preview coordinates; flip X when the JPEG is still mirrored differently.
        float subjX = (meta.isFront && meta.flipFront) ? (1.0f - meta.subjectNormX) : meta.subjectNormX;
        SceneSegmenter.Target target = new SceneSegmenter.Target(meta.manualSubjectTapped, meta.isFaceTracked,
                subjX, meta.subjectNormY, meta.subjectNormW, meta.subjectNormH);

        float[] mask = new float[smallW * smallH];
        if (!Segmenters.create(ctx, meta.finishing)
                .segment(pixelsAt(src, analysisW, analysisH), analysisW, analysisH, target, smallW, smallH, mask)
                .found) {
            return;
        }
        int[] srcPx = pixelsAt(src, smallW, smallH);

        float fFactor = Math.max(0.25f, Math.min(1.0f, (8.5f - meta.portraitFStop) / 7.1f));
        int radius = Math.max(5, Math.round((7 + fFactor * 14) * Math.min(smallW, smallH) / 260f));
        int[] blurredBg;
        if (meta.finishing) {
            blurredBg = LensBlur.apply(srcPx, mask, smallW, smallH, Math.round(radius * 0.9f));
        } else {
            // Background-weighted 2-pass blur, so the subject never leaves a halo
            blurredBg = weightedBackgroundBlur(srcPx, mask, smallW, smallH, radius);
            blurredBg = weightedBackgroundBlur(blurredBg, mask, smallW, smallH, Math.max(3, radius * 2 / 3));
        }

        // Pack as overlay: RGB = blurred background, alpha = matte times aperture strength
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

    private static int[] pixelsAt(Bitmap src, int w, int h) {
        Bitmap scaled = Bitmap.createScaledBitmap(src, w, h, true);
        int[] px = new int[w * h];
        scaled.getPixels(px, 0, w, 0, 0, w, h);
        if (scaled != src) scaled.recycle();
        return px;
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
                float wt = 0.01f + bgMask[idx];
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
                tmpW[row + x] = 0.01f + bgMask[row + x];

                int outIdx = row + Math.max(0, x - radius);
                int inIdx = row + Math.min(w - 1, x + radius + 1);
                float wOut = 0.01f + bgMask[outIdx];
                float wIn = 0.01f + bgMask[inIdx];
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

    private static WatermarkInfo captionFor(PhotoMeta meta) {
        int focal = meta.equivalentFocalMm > 0f
                ? Math.round(meta.equivalentFocalMm) : (meta.isFront ? 24 : 26);
        float aperture = meta.portraitBokeh ? meta.portraitFStop : meta.apertureF;
        return new WatermarkInfo(DeviceName.marketing(), focal, aperture, meta.iso,
                meta.exposureNs, new Date(meta.pressedMs));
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

    /**
     * Software detail recovery (noise-cored luminance unsharp mask) + Main-matched color/contrast
     * grading for soft 8MP Ultrawide stills. Uses a 3-row sliding window (~40KB RAM, zero OOM risk).
     */
    private static void applyUltrawideEnhance(Bitmap bmp, float[] gain) {
        if (bmp == null || !bmp.isMutable()) return;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 4 || h < 4) return;

        float gR = (gain != null && gain.length >= 3) ? gain[0] : id.ginkgo.cinezoom.model.HdrBalanceMath.DEFAULT_UW_R;
        float gG = (gain != null && gain.length >= 3) ? gain[1] : id.ginkgo.cinezoom.model.HdrBalanceMath.DEFAULT_UW_G;
        float gB = (gain != null && gain.length >= 3) ? gain[2] : id.ginkgo.cinezoom.model.HdrBalanceMath.DEFAULT_UW_B;

        // Precompute highlight-safe filmic LUT matching GlVideoEngine (lifts shadows gently without blowing out windows)
        float[] lumaScaleLut = new float[256];
        lumaScaleLut[0] = 1.0f;
        for (int i = 1; i < 256; i++) {
            float lIn = i / 255.0f;
            float lOut = id.ginkgo.cinezoom.model.HdrBalanceMath.filmicLuma(lIn, 0.28f, 0.45f);
            lumaScaleLut[i] = lOut / lIn;
        }

        int[] prevRow = new int[w];
        int[] curRow = new int[w];
        int[] nextRow = new int[w];
        int[] outRow = new int[w];

        bmp.getPixels(curRow, 0, w, 0, 0, w, 1);
        System.arraycopy(curRow, 0, prevRow, 0, w);

        for (int y = 0; y < h; y++) {
            if (y + 1 < h) {
                bmp.getPixels(nextRow, 0, w, 0, y + 1, w, 1);
            } else {
                System.arraycopy(curRow, 0, nextRow, 0, w);
            }

            for (int x = 0; x < w; x++) {
                int p = curRow[x];
                int r = (p >> 16) & 0xFF;
                int g = (p >> 8) & 0xFF;
                int b = p & 0xFF;

                int pL = curRow[x > 0 ? x - 1 : 0];
                int pR = curRow[x + 1 < w ? x + 1 : w - 1];
                int pU = prevRow[x];
                int pD = nextRow[x];

                // Luminance high-pass (0..255) with noise coring (< 2.5) and halo clamp (±30)
                float lC = 0.299f * r + 0.587f * g + 0.114f * b;
                float lAvg = 0.25f * (
                        (0.299f * ((pL >> 16) & 0xFF) + 0.587f * ((pL >> 8) & 0xFF) + 0.114f * (pL & 0xFF))
                        + (0.299f * ((pR >> 16) & 0xFF) + 0.587f * ((pR >> 8) & 0xFF) + 0.114f * (pR & 0xFF))
                        + (0.299f * ((pU >> 16) & 0xFF) + 0.587f * ((pU >> 8) & 0xFF) + 0.114f * (pU & 0xFF))
                        + (0.299f * ((pD >> 16) & 0xFF) + 0.587f * ((pD >> 8) & 0xFF) + 0.114f * (pD & 0xFF))
                );
                float hp = lC - lAvg;
                float absHp = Math.abs(hp);
                float boost = 0f;
                if (absHp > 2.5f) {
                    float sig = (absHp - 2.5f) * (hp >= 0f ? 1f : -1f);
                    boost = Math.max(-30f, Math.min(30f, sig * 0.62f));
                }

                // Match GL matchAuxColor + applyHdrBalance: highlight-safe WB gain + soft shoulder + gentle saturation
                float fr = softShoulder255(Math.max(0f, (r + boost) * gR));
                float fg = softShoulder255(Math.max(0f, (g + boost) * gG));
                float fb = softShoulder255(Math.max(0f, (b + boost) * gB));
                int lIdx = Math.max(0, Math.min(255, Math.round(0.299f * fr + 0.587f * fg + 0.114f * fb)));
                float scale = lumaScaleLut[lIdx];
                fr = Math.max(0f, Math.min(255f, fr * scale));
                fg = Math.max(0f, Math.min(255f, fg * scale));
                fb = Math.max(0f, Math.min(255f, fb * scale));
                float lOut = 0.299f * fr + 0.587f * fg + 0.114f * fb;
                fr = lOut + (fr - lOut) * 1.04f;
                fg = lOut + (fg - lOut) * 1.04f;
                fb = lOut + (fb - lOut) * 1.04f;

                int ir = Math.max(0, Math.min(255, Math.round(fr)));
                int ig = Math.max(0, Math.min(255, Math.round(fg)));
                int ib = Math.max(0, Math.min(255, Math.round(fb)));
                outRow[x] = (p & 0xFF000000) | (ir << 16) | (ig << 8) | ib;
            }
            bmp.setPixels(outRow, 0, w, 0, y, w, 1);

            // Rotate row buffers without allocating
            int[] tmp = prevRow;
            prevRow = curRow;
            curRow = nextRow;
            nextRow = tmp;
        }
    }

    private static float softShoulder255(float v) {
        float knee = 209.1f; // 0.82 * 255
        if (v <= knee) return v;
        float over = (v - knee) / 255f;
        return Math.min(255f, knee + (over / (1f + over * 2.2f)) * 255f);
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
