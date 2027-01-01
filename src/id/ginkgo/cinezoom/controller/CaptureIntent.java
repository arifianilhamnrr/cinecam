package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

/**
 * Parses third-party & system camera intents (STILL_IMAGE_CAMERA, STILL_IMAGE_CAMERA_SECURE,
 * VIDEO_CAMERA, IMAGE_CAPTURE, IMAGE_CAPTURE_SECURE, VIDEO_CAPTURE) and delivers captured
 * photo/video results back to calling apps such as WhatsApp or Telegram.
 */
public final class CaptureIntent {
    private static final String TAG = "CineZoom.CaptureIntent";

    public enum Kind {
        NONE,
        STILL_CAMERA,
        VIDEO_CAMERA,
        IMAGE_CAPTURE,
        VIDEO_CAPTURE
    }

    public final Kind kind;
    public final boolean secure;
    public final Uri extraOutput;
    public final int durationLimitSec;

    private CaptureIntent(Kind kind, boolean secure, Uri extraOutput, int durationLimitSec) {
        this.kind = kind;
        this.secure = secure;
        this.extraOutput = extraOutput;
        this.durationLimitSec = durationLimitSec;
    }

    public static CaptureIntent none() {
        return new CaptureIntent(Kind.NONE, false, null, 0);
    }

    @SuppressWarnings("deprecation")
    public static CaptureIntent from(Intent intent) {
        if (intent == null || intent.getAction() == null) return none();
        String action = intent.getAction();
        boolean secure = MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE.equals(action)
                || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(action);
        Uri out = intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT);
        if (out == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
            ClipData.Item item = intent.getClipData().getItemAt(0);
            if (item != null) out = item.getUri();
        }
        int dur = Math.max(0, intent.getIntExtra(MediaStore.EXTRA_DURATION_LIMIT, 0));

        if (MediaStore.ACTION_IMAGE_CAPTURE.equals(action)
                || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(action)) {
            return new CaptureIntent(Kind.IMAGE_CAPTURE, secure, out, 0);
        }
        if (MediaStore.ACTION_VIDEO_CAPTURE.equals(action)) {
            return new CaptureIntent(Kind.VIDEO_CAPTURE, false, out, dur);
        }
        if (MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA.equals(action)
                || MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE.equals(action)) {
            return new CaptureIntent(Kind.STILL_CAMERA, secure, null, 0);
        }
        if (MediaStore.INTENT_ACTION_VIDEO_CAMERA.equals(action)) {
            return new CaptureIntent(Kind.VIDEO_CAMERA, false, null, 0);
        }
        return none();
    }

    public boolean isExternalCapture() {
        return kind == Kind.IMAGE_CAPTURE || kind == Kind.VIDEO_CAPTURE;
    }

    public boolean isPhotoCapture() {
        return kind == Kind.IMAGE_CAPTURE;
    }

    public boolean isVideoCapture() {
        return kind == Kind.VIDEO_CAPTURE;
    }

    /**
     * Copies or packages the saved MediaStore photo/video into the calling app's expected result,
     * calls {@link Activity#setResult(int, Intent)} and finishes on the UI thread.
     */
    public void deliverResult(Activity activity, Uri savedUri, Consumer<String> onError) {
        if (savedUri == null) {
            if (onError != null) onError.accept("Media tidak ditemukan");
            return;
        }
        new Thread(() -> {
            try {
                ContentResolver cr = activity.getContentResolver();
                if (extraOutput != null) {
                    try (InputStream in = cr.openInputStream(savedUri);
                         OutputStream out = cr.openOutputStream(extraOutput, "wt")) {
                        if (in == null || out == null) {
                            throw new IllegalStateException("Tidak bisa membuka stream output");
                        }
                        byte[] buf = new byte[32 * 1024];
                        int r;
                        while ((r = in.read(buf)) >= 0) {
                            if (r > 0) out.write(buf, 0, r);
                        }
                        out.flush();
                    }
                    // Clean up our temporary MediaStore copy once caller's EXTRA_OUTPUT has the file
                    try {
                        cr.delete(savedUri, null, null);
                    } catch (Exception ignored) {
                    }
                    Intent res = new Intent();
                    if (isVideoCapture()) {
                        res.setData(extraOutput);
                    }
                    activity.runOnUiThread(() -> {
                        activity.setResult(Activity.RESULT_OK, res);
                        activity.finish();
                    });
                } else if (isPhotoCapture()) {
                    Bitmap thumb = decodeInlineThumbnail(cr, savedUri, 512);
                    Intent res = new Intent();
                    if (thumb != null) res.putExtra("data", thumb);
                    res.setData(savedUri);
                    res.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.runOnUiThread(() -> {
                        activity.setResult(Activity.RESULT_OK, res);
                        activity.finish();
                    });
                } else {
                    Intent res = new Intent();
                    res.setData(savedUri);
                    res.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.runOnUiThread(() -> {
                        activity.setResult(Activity.RESULT_OK, res);
                        activity.finish();
                    });
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed delivering capture result", e);
                activity.runOnUiThread(() -> {
                    if (onError != null) onError.accept("Gagal mengirim hasil: " + e.getMessage());
                });
            }
        }, "CineZoomIntentDeliver").start();
    }

    private static Bitmap decodeInlineThumbnail(ContentResolver cr, Uri uri, int maxSide) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) {
                if (in != null) BitmapFactory.decodeStream(in, null, bounds);
            }
            int sample = 1;
            int big = Math.max(bounds.outWidth, bounds.outHeight);
            while (big / (sample * 2) >= maxSide) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = cr.openInputStream(uri)) {
                if (in == null) return null;
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) return null;

            int orient = ExifInterface.ORIENTATION_NORMAL;
            try (InputStream in = cr.openInputStream(uri)) {
                if (in != null) {
                    orient = new ExifInterface(in).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                }
            } catch (Exception ignored) {
            }
            Bitmap upright = applyExifOrientation(bmp, orient);
            if (upright != bmp) bmp.recycle();

            int w = upright.getWidth();
            int h = upright.getHeight();
            int curMax = Math.max(w, h);
            if (curMax > maxSide) {
                float scale = maxSide / (float) curMax;
                Bitmap scaled = Bitmap.createScaledBitmap(
                        upright, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
                if (scaled != upright) upright.recycle();
                return scaled;
            }
            return upright;
        } catch (Exception e) {
            Log.w(TAG, "Inline thumbnail decode failed", e);
            return null;
        }
    }

    private static Bitmap applyExifOrientation(Bitmap src, int orientation) {
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90f); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180f); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270f); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1f, 1f); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1f, -1f); break;
            default: return src;
        }
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }
}
