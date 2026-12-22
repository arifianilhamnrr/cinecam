package id.ginkgo.cinezoom;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.model.MediaItem;
import id.ginkgo.cinezoom.ui.LiquidGlassDrawable;

/**
 * iOS 27 Liquid Glass Mini-Gallery for DCIM/CineZoom:
 * Swipe left/right across photos & videos, built-in video playback, Share, Delete, and EXIF/FPS Info.
 */
public class GalleryActivity extends Activity {
    private List<MediaItem> items = new ArrayList<>();
    private int currentIndex = 0;

    private ImageView imageView;
    private VideoView videoView;
    private TextView emptyView;
    private TextView titleView;
    private GestureDetector swipeDetector;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        loadMediaList();
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Edge-to-edge Media Stage
        FrameLayout stage = new FrameLayout(this);

        imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stage.addView(imageView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        videoView = new VideoView(this);
        MediaController mc = new MediaController(this);
        mc.setAnchorView(videoView);
        videoView.setMediaController(mc);
        stage.addView(videoView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        emptyView = new TextView(this);
        emptyView.setText(R.string.gallery_empty);
        emptyView.setTextColor(0xAAFFFFFF);
        emptyView.setTextSize(14.5f);
        emptyView.setGravity(Gravity.CENTER);
        stage.addView(emptyView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        swipeDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (items.size() <= 1) return false;
                if (Math.abs(vx) > Math.abs(vy) && Math.abs(vx) > 250f) {
                    if (vx < 0 && currentIndex < items.size() - 1) {
                        currentIndex++;
                        showCurrentItem();
                        return true;
                    } else if (vx > 0 && currentIndex > 0) {
                        currentIndex--;
                        showCurrentItem();
                        return true;
                    }
                }
                return false;
            }
        });
        stage.setOnTouchListener((v, ev) -> {
            swipeDetector.onTouchEvent(ev);
            return true;
        });

        root.addView(stage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Floating Liquid Glass Top Bar
        FrameLayout topBar = new FrameLayout(this);
        topBar.setPadding(dp(14), dp(38), dp(14), dp(10));

        ImageView backBtn = makeCircleIconBtn(R.drawable.ic_back, d);
        backBtn.setOnClickListener(v -> finish());
        topBar.addView(backBtn, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.START | Gravity.CENTER_VERTICAL));

        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(13f);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setGravity(Gravity.CENTER);
        titleView.setPadding(dp(14), dp(7), dp(14), dp(7));
        titleView.setBackground(LiquidGlassDrawable.pill(d, false, false));
        topBar.addView(titleView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        ImageView infoBtn = makeCircleIconBtn(R.drawable.ic_info, d);
        infoBtn.setOnClickListener(v -> showInfoDialog());
        topBar.addView(infoBtn, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END | Gravity.CENTER_VERTICAL));

        root.addView(topBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Floating Liquid Glass Bottom Action Pill
        LinearLayout botPill = new LinearLayout(this);
        botPill.setOrientation(LinearLayout.HORIZONTAL);
        botPill.setGravity(Gravity.CENTER);
        botPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        botPill.setBackground(LiquidGlassDrawable.pill(d, false, false));
        botPill.setElevation(dp(6));

        ImageView prevBtn = makePillIconBtn(R.drawable.ic_back);
        prevBtn.setOnClickListener(v -> {
            if (currentIndex > 0) {
                currentIndex--;
                showCurrentItem();
            }
        });

        ImageView shareBtn = makePillIconBtn(R.drawable.ic_share);
        shareBtn.setOnClickListener(v -> shareCurrent());

        ImageView delBtn = makePillIconBtn(R.drawable.ic_delete);
        delBtn.setOnClickListener(v -> confirmDeleteCurrent());

        ImageView nextBtn = makePillIconBtn(R.drawable.ic_chevron_right);
        nextBtn.setOnClickListener(v -> {
            if (currentIndex < items.size() - 1) {
                currentIndex++;
                showCurrentItem();
            }
        });

        botPill.addView(prevBtn);
        botPill.addView(shareBtn);
        botPill.addView(delBtn);
        botPill.addView(nextBtn);

        FrameLayout.LayoutParams bpLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bpLp.bottomMargin = dp(28);
        root.addView(botPill, bpLp);

        setContentView(root);
    }

    private void loadMediaList() {
        new Thread(() -> {
            List<MediaItem> found = MediaStoreHelper.queryCineZoomMedia(this);
            runOnUiThread(() -> {
                items = found;
                if (currentIndex >= items.size()) currentIndex = Math.max(0, items.size() - 1);
                showCurrentItem();
            });
        }).start();
    }

    private void showCurrentItem() {
        videoView.stopPlayback();
        if (items.isEmpty()) {
            titleView.setText("Gallery · v" + getAppVersionName());
            emptyView.setVisibility(View.VISIBLE);
            imageView.setVisibility(View.GONE);
            videoView.setVisibility(View.GONE);
            return;
        }
        emptyView.setVisibility(View.GONE);
        MediaItem item = items.get(currentIndex);
        titleView.setText((currentIndex + 1) + " / " + items.size() + " · " + (item.isVideo ? "VIDEO" : "PHOTO"));

        if (item.isVideo) {
            imageView.setVisibility(View.GONE);
            videoView.setVisibility(View.VISIBLE);
            videoView.setVideoURI(item.uri);
            videoView.setOnPreparedListener(mp -> {
                mp.setLooping(true);
                videoView.start();
            });
        } else {
            videoView.setVisibility(View.GONE);
            imageView.setVisibility(View.VISIBLE);
            loadPhotoAsync(item);
        }
    }

    private void loadPhotoAsync(MediaItem item) {
        new Thread(() -> {
            Bitmap bmp = null;
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                try (InputStream is = getContentResolver().openInputStream(item.uri)) {
                    BitmapFactory.decodeStream(is, null, opts);
                }
                int sample = 1;
                while ((opts.outWidth / sample) > 2048 || (opts.outHeight / sample) > 2048) {
                    sample *= 2;
                }
                BitmapFactory.Options dec = new BitmapFactory.Options();
                dec.inSampleSize = sample;
                try (InputStream is = getContentResolver().openInputStream(item.uri)) {
                    bmp = BitmapFactory.decodeStream(is, null, dec);
                }
                if (bmp != null) {
                    int rot = readExifRotation(item);
                    if (rot != 0) {
                        Matrix m = new Matrix();
                        m.postRotate(rot);
                        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                    }
                }
            } catch (Exception ignored) {
            }
            final Bitmap finalBmp = bmp;
            runOnUiThread(() -> {
                if (finalBmp != null) {
                    imageView.setImageBitmap(finalBmp);
                } else {
                    imageView.setImageDrawable(null);
                }
            });
        }).start();
    }

    private int readExifRotation(MediaItem item) {
        try (InputStream is = getContentResolver().openInputStream(item.uri)) {
            if (is == null) return 0;
            ExifInterface exif = new ExifInterface(is);
            int orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (orient == ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (orient == ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (orient == ExifInterface.ORIENTATION_ROTATE_270) return 270;
        } catch (Exception ignored) {
        }
        return 0;
    }

    private void showInfoDialog() {
        if (items.isEmpty()) return;
        MediaItem item = items.get(currentIndex);
        StringBuilder sb = new StringBuilder();
        sb.append("Nama: ").append(item.displayName).append("\n");
        sb.append("Ukuran: ").append(String.format(Locale.US, "%.2f MB", item.sizeBytes / (1024f * 1024f))).append("\n");
        sb.append("Resolusi: ").append(item.width).append(" × ").append(item.height).append("\n");
        sb.append("Tanggal: ").append(new SimpleDateFormat("dd MMM yyyy HH:mm:ss", Locale.US)
                .format(new Date(item.dateAddedSec * 1000L))).append("\n");

        if (item.isVideo) {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(this, item.uri);
                String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                String bitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
                String frames = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
                if (dur != null) {
                    long ms = Long.parseLong(dur);
                    sb.append("Durasi: ").append(String.format(Locale.US, "%.1f detik", ms / 1000f)).append("\n");
                    if (frames != null && ms > 0) {
                        float fps = (Long.parseLong(frames) * 1000f) / ms;
                        sb.append("Rata-rata FPS: ").append(String.format(Locale.US, "%.1f fps", fps)).append("\n");
                    }
                }
                if (bitrate != null) {
                    sb.append("Bitrate: ").append(String.format(Locale.US, "%.1f Mbps", Long.parseLong(bitrate) / 1_000_000f)).append("\n");
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    mmr.release();
                } catch (Exception ignored) {
                }
            }
        } else {
            try (InputStream is = getContentResolver().openInputStream(item.uri)) {
                if (is != null) {
                    ExifInterface exif = new ExifInterface(is);
                    String iso = exif.getAttribute("PhotographicSensitivity");
                    if (iso == null) iso = exif.getAttribute("ISOSpeedRatings");
                    String exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
                    String focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH);
                    String fnum = exif.getAttribute(ExifInterface.TAG_F_NUMBER);
                    if (iso != null) sb.append("ISO: ").append(iso).append("\n");
                    if (exp != null) sb.append("Shutter: ").append(exp).append(" s\n");
                    if (fnum != null) sb.append("Aperture: f/").append(fnum).append("\n");
                    if (focal != null) sb.append("Focal: ").append(focal).append(" mm\n");
                }
            } catch (Exception ignored) {
            }
        }

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Detail Media")
                .setMessage(sb.toString().trim())
                .setPositiveButton("OK", null)
                .show();
    }

    private void shareCurrent() {
        if (items.isEmpty()) return;
        MediaItem item = items.get(currentIndex);
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(item.mimeType != null ? item.mimeType : (item.isVideo ? "video/mp4" : "image/*"));
        intent.putExtra(Intent.EXTRA_STREAM, item.uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "Bagikan " + item.displayName));
    }

    private void confirmDeleteCurrent() {
        if (items.isEmpty()) return;
        MediaItem item = items.get(currentIndex);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Hapus media?")
                .setMessage(item.displayName)
                .setPositiveButton("Hapus", (d, w) -> {
                    try {
                        int deleted = getContentResolver().delete(item.uri, null, null);
                        if (deleted > 0) {
                            Toast.makeText(this, "Terhapus", Toast.LENGTH_SHORT).show();
                            loadMediaList();
                        }
                    } catch (Exception e) {
                        Toast.makeText(this, "Gagal hapus: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private ImageView makeCircleIconBtn(int resId, float density) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(dp(9), dp(9), dp(9), dp(9));
        iv.setBackground(LiquidGlassDrawable.pill(density, false, false));
        iv.setElevation(dp(4));
        return iv;
    }

    private ImageView makePillIconBtn(int resId) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(dp(14), dp(8), dp(14), dp(8));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(54), dp(36)));
        return iv;
    }

    private String getAppVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0.1.0";
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
