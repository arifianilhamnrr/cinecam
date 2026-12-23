package id.ginkgo.cinezoom;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import id.ginkgo.cinezoom.media.LivePhotoBuffer;
import id.ginkgo.cinezoom.media.MediaStoreHelper;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.MediaItem;
import id.ginkgo.cinezoom.util.DeviceName;
import id.ginkgo.cinezoom.view.LiquidGlassDrawable;
import id.ginkgo.cinezoom.view.ZoomableImageView;

/**
 * iOS 27 Liquid Glass Gallery & Media Viewer for DCIM/CineZoom:
 * 1. Full-screen Viewer:
 *    - Pinch-to-zoom (1x..5x), Double-tap zoom (1x <-> 2.6x), and Pan on photos (ZoomableImageView)
 *    - iPhone Photos-style Live Photo playback (Press-and-hold photo or tap floating "◉ LIVE" pill)
 *    - Single-tap anywhere to hide/show all UI buttons (immersive full-screen)
 *    - Authentic iOS floating Liquid Glass Video Player scrubber bar (Play/Pause, timeline, Mute)
 *    - Inset-safe Liquid Glass EXIF/Video Info Sheet & detached two-block Delete Sheet (zero overlap!)
 * 2. Tap top "1 / 57 · VIDEO ▾" pill -> iPhone Photos-style 3-column edge-to-edge Grid Gallery
 *    with floating Liquid Glass filter pills (Semua · Foto · Video) & multi-select Share/Delete.
 */
public class GalleryActivity extends Activity {
    private static final int REQ_MEDIA_DELETE = 301;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_PHOTOS = 1;
    private static final int FILTER_VIDEOS = 2;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private AppSettings settings;
    private float glassTint = 0.50f;

    // Live system bar insets so floating bars & modals NEVER collide with Android navigation bar
    private int sysTopInset = 0;
    private int sysBottomInset = 0;

    private List<MediaItem> allItems = new ArrayList<>();
    private List<MediaItem> filteredItems = new ArrayList<>();
    private int currentIndex = 0;
    private int activeFilter = FILTER_ALL;
    private boolean gridOpen = false;
    private boolean selectionMode = false;
    private boolean chromeVisible = true;
    private final Set<Long> selectedIds = new HashSet<>();

    // iOS Video Player & Live Photo Playback state
    private MediaPlayer activeMediaPlayer = null;
    private boolean videoMuted = false;
    private boolean videoSeeking = false;
    private int videoDurationMs = 0;
    private File currentLiveMp4File = null;
    private boolean playingLivePhoto = false;
    private boolean liveTriggeredByHold = false;

    private final ExecutorService thumbExecutor = Executors.newFixedThreadPool(3);
    private LruCache<Long, Bitmap> thumbCache;

    private FrameLayout rootLayout;

    // Layer 1: Full-Screen Media Viewer
    private FrameLayout viewerLayer;
    private ZoomableImageView imageView;
    private FrameLayout videoStage;
    private VideoView videoView;
    private TextView centerPlayBadge;
    private TextView livePhotoBadge;
    private TextView emptyView;
    private FrameLayout viewerTopBar;
    private TextView titleView;
    private LinearLayout viewerBottomDeck;
    private LinearLayout videoPlayerBar;
    private TextView vidPlayPauseBtn;
    private TextView vidCurTime;
    private SeekBar vidSeekBar;
    private TextView vidTotalTime;
    private TextView vidMuteBtn;
    private LinearLayout botPill;
    private GestureDetector videoGestureDetector;

    // Layer 2: iPhone Photos-Style 3-Column Grid Gallery
    private FrameLayout gridLayer;
    private GridView gridView;
    private GalleryGridAdapter gridAdapter;
    private FrameLayout gridTopBar;
    private TextView gridEmptyView;
    private TextView gridHeaderTitle;
    private TextView gridHeaderSubtitle;
    private TextView gridSelectBtn;
    private LinearLayout gridFilterPill;
    private TextView filterAllBtn, filterPhotoBtn, filterVideoBtn;
    private LinearLayout gridSelectActionPill;
    private TextView gridBatchShareBtn, gridBatchDeleteBtn;

    // Layer 3: Active Liquid Glass Modal Overlay (Info Sheet or Delete Sheet)
    private FrameLayout activeGlassModal;

    private final Runnable videoProgressTick = new Runnable() {
        @Override
        public void run() {
            if (videoView != null && videoView.getVisibility() == View.VISIBLE && !gridOpen) {
                try {
                    if (!videoSeeking && videoView.isPlaying()) {
                        int pos = videoView.getCurrentPosition();
                        int dur = Math.max(1, videoDurationMs > 0 ? videoDurationMs : videoView.getDuration());
                        videoDurationMs = dur;
                        vidSeekBar.setMax(dur);
                        vidSeekBar.setProgress(Math.min(dur, Math.max(0, pos)));
                        vidCurTime.setText(formatDurationClock(pos));
                        vidTotalTime.setText(formatDurationClock(dur));
                    }
                } catch (Exception ignored) {
                }
                mainHandler.postDelayed(this, 80L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = new AppSettings(this);
        glassTint = settings.getLiquidGlassTint();

        sysTopInset = dp(30);
        sysBottomInset = dp(20);

        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int cacheKb = Math.min(20 * 1024, Math.max(6 * 1024, maxKb / 8));
        thumbCache = new LruCache<Long, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };

        buildUi();
        loadMediaList();
    }

    @Override
    protected void onPause() {
        super.onPause();
        mainHandler.removeCallbacks(videoProgressTick);
        if (playingLivePhoto) {
            stopLivePhotoPlaybackImmediate();
        } else if (videoView != null && videoView.isPlaying()) {
            videoView.pause();
            updateVideoPlayUi(false);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(videoProgressTick);
        thumbExecutor.shutdownNow();
        if (thumbCache != null) thumbCache.evictAll();
        cleanupLivePhotoCache();
    }

    private void cleanupLivePhotoCache() {
        try {
            File[] files = getCacheDir().listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f != null && f.getName().startsWith("live_play_") && f.getName().endsWith(".mp4")) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (activeGlassModal != null) {
            dismissGlassModal();
            return;
        }
        if (gridOpen && selectionMode) {
            exitSelectionMode();
            return;
        }
        if (gridOpen && !allItems.isEmpty()) {
            closeGridView();
            return;
        }
        if (imageView != null && imageView.getVisibility() == View.VISIBLE && imageView.isZoomed()) {
            imageView.resetZoom();
            return;
        }
        super.onBackPressed();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_DELETE) {
            if (resultCode == RESULT_OK) {
                Toast.makeText(this, "Media terhapus", Toast.LENGTH_SHORT).show();
                exitSelectionMode();
                loadMediaList();
            }
        }
    }

    // ==================== UI Construction ====================

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        buildViewerLayer(d);
        buildGridLayer(d);

        rootLayout.addView(viewerLayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        rootLayout.addView(gridLayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        gridLayer.setVisibility(View.GONE);

        // Apply real Android status & navigation bar insets so NOTHING ever collides with bottom nav bar!
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                sysTopInset = Math.max(dp(24), bars.top);
                sysBottomInset = Math.max(dp(16), bars.bottom);
            }
            applySystemBarInsets();
            return insets;
        });

        setContentView(rootLayout);
        applySystemBarInsets();
    }

    private void applySystemBarInsets() {
        int topPad = sysTopInset + dp(10);
        int botMargin = sysBottomInset + dp(14);

        if (viewerTopBar != null) {
            viewerTopBar.setPadding(dp(14), topPad, dp(14), dp(10));
        }
        if (livePhotoBadge != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) livePhotoBadge.getLayoutParams();
            if (lp != null) {
                lp.topMargin = topPad + dp(50);
                livePhotoBadge.setLayoutParams(lp);
            }
        }
        if (viewerBottomDeck != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) viewerBottomDeck.getLayoutParams();
            if (lp != null) {
                lp.bottomMargin = botMargin;
                viewerBottomDeck.setLayoutParams(lp);
            }
        }
        if (gridTopBar != null) {
            gridTopBar.setPadding(dp(14), topPad, dp(14), dp(10));
        }
        if (gridView != null) {
            gridView.setPadding(0, topPad + dp(58), 0, botMargin + dp(68));
        }
        if (gridFilterPill != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) gridFilterPill.getLayoutParams();
            if (lp != null) {
                lp.bottomMargin = botMargin;
                gridFilterPill.setLayoutParams(lp);
            }
        }
        if (gridSelectActionPill != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) gridSelectActionPill.getLayoutParams();
            if (lp != null) {
                lp.bottomMargin = botMargin;
                gridSelectActionPill.setLayoutParams(lp);
            }
        }
    }

    private void buildViewerLayer(float d) {
        viewerLayer = new FrameLayout(this);
        viewerLayer.setBackgroundColor(Color.BLACK);

        // Edge-to-edge Photo Viewer (Pinch-to-zoom, Double-tap zoom, Pan, Press-and-Hold Live Photo!)
        imageView = new ZoomableImageView(this);
        imageView.setInteractionListener(new ZoomableImageView.InteractionListener() {
            @Override
            public void onSingleTap() {
                if (playingLivePhoto) {
                    stopLivePhotoPlayback();
                    return;
                }
                toggleViewerChrome();
            }

            @Override
            public void onSwipeNext() {
                if (currentIndex < allItems.size() - 1) {
                    currentIndex++;
                    showCurrentItem();
                }
            }

            @Override
            public void onSwipePrev() {
                if (currentIndex > 0) {
                    currentIndex--;
                    showCurrentItem();
                }
            }

            @Override
            public void onLongPressStart() {
                if (currentLiveMp4File != null && !playingLivePhoto) {
                    startLivePhotoPlayback(true);
                }
            }

            @Override
            public void onLongPressEnd() {
                if (playingLivePhoto && liveTriggeredByHold) {
                    stopLivePhotoPlayback();
                }
            }
        });
        viewerLayer.addView(imageView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Edge-to-edge Video Stage (Custom iOS Player + Live Photo Motion Playback!)
        videoStage = new FrameLayout(this);
        videoStage.setBackgroundColor(Color.BLACK);

        videoView = new VideoView(this);
        videoStage.addView(videoView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // Centered Liquid Glass Play Icon (appears cleanly when video is paused!)
        centerPlayBadge = new TextView(this);
        centerPlayBadge.setText("▶");
        centerPlayBadge.setTextColor(Color.WHITE);
        centerPlayBadge.setTextSize(26f);
        centerPlayBadge.setGravity(Gravity.CENTER);
        centerPlayBadge.setPadding(dp(4), 0, 0, 0);
        centerPlayBadge.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        centerPlayBadge.setElevation(dp(8));
        centerPlayBadge.setVisibility(View.GONE);
        centerPlayBadge.setOnClickListener(v -> toggleVideoPlayPause());
        videoStage.addView(centerPlayBadge, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER));

        videoGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (playingLivePhoto) {
                    stopLivePhotoPlayback();
                    return true;
                }
                toggleViewerChrome();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (playingLivePhoto) return true;
                toggleVideoPlayPause();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (playingLivePhoto || allItems.size() <= 1) return false;
                if (Math.abs(vx) > Math.abs(vy) * 1.2f && Math.abs(vx) > 250f) {
                    if (vx < 0 && currentIndex < allItems.size() - 1) {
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
        videoStage.setOnTouchListener((v, ev) -> {
            if (playingLivePhoto && liveTriggeredByHold) {
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    stopLivePhotoPlayback();
                }
                return true;
            }
            videoGestureDetector.onTouchEvent(ev);
            return true;
        });
        viewerLayer.addView(videoStage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setText(R.string.gallery_empty);
        emptyView.setTextColor(0xAAFFFFFF);
        emptyView.setTextSize(14.5f);
        emptyView.setGravity(Gravity.CENTER);
        viewerLayer.addView(emptyView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Floating Liquid Glass Top Bar
        viewerTopBar = new FrameLayout(this);
        viewerTopBar.setPadding(dp(14), dp(38), dp(14), dp(10));

        ImageView backBtn = makeCircleIconBtn(R.drawable.ic_back, d);
        backBtn.setOnClickListener(v -> finish());
        viewerTopBar.addView(backBtn, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.START | Gravity.CENTER_VERTICAL));

        // Tappable Counter Pill ("1 / 57 · VIDEO ▾") -> Opens iPhone-style Grid Gallery!
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(12.5f);
        titleView.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine(true);
        titleView.setPadding(dp(15), dp(8), dp(15), dp(8));
        titleView.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        titleView.setElevation(dp(4));
        titleView.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            openGridView();
        });
        viewerTopBar.addView(titleView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        ImageView infoBtn = makeCircleIconBtn(R.drawable.ic_info, d);
        infoBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            showInfoGlassSheet();
        });
        viewerTopBar.addView(infoBtn, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.END | Gravity.CENTER_VERTICAL));

        viewerLayer.addView(viewerTopBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // iPhone Photos-style Floating Liquid Glass "◉ LIVE" Badge (top-left below top bar; tap or hold photo to play!)
        livePhotoBadge = new TextView(this);
        livePhotoBadge.setText("◉ LIVE");
        livePhotoBadge.setTextColor(Color.WHITE);
        livePhotoBadge.setTextSize(11f);
        livePhotoBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        livePhotoBadge.setGravity(Gravity.CENTER);
        livePhotoBadge.setPadding(dp(11), dp(5), dp(11), dp(5));
        livePhotoBadge.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        livePhotoBadge.setElevation(dp(6));
        livePhotoBadge.setVisibility(View.GONE);
        livePhotoBadge.setOnClickListener(v -> {
            if (currentLiveMp4File == null) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (playingLivePhoto) {
                stopLivePhotoPlayback();
            } else {
                startLivePhotoPlayback(false);
            }
        });
        FrameLayout.LayoutParams lbLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lbLp.leftMargin = dp(16);
        lbLp.topMargin = dp(90);
        viewerLayer.addView(livePhotoBadge, lbLp);

        // Floating Bottom Deck: [ iOS Liquid Glass Video Player Capsule (Videos only!) ] + [ Action Pill ]
        viewerBottomDeck = new LinearLayout(this);
        viewerBottomDeck.setOrientation(LinearLayout.VERTICAL);
        viewerBottomDeck.setGravity(Gravity.CENTER_HORIZONTAL);
        viewerBottomDeck.setPadding(dp(14), 0, dp(14), 0);

        // 1. iOS-Style Floating Liquid Glass Video Scrubber Capsule
        videoPlayerBar = new LinearLayout(this);
        videoPlayerBar.setOrientation(LinearLayout.HORIZONTAL);
        videoPlayerBar.setGravity(Gravity.CENTER_VERTICAL);
        videoPlayerBar.setPadding(dp(12), dp(8), dp(12), dp(8));
        videoPlayerBar.setBackground(LiquidGlassDrawable.pill(d, false, false, Math.max(0.50f, glassTint)));
        videoPlayerBar.setElevation(dp(6));
        videoPlayerBar.setVisibility(View.GONE);

        vidPlayPauseBtn = new TextView(this);
        vidPlayPauseBtn.setText("❚❚");
        vidPlayPauseBtn.setTextColor(Color.WHITE);
        vidPlayPauseBtn.setTextSize(13f);
        vidPlayPauseBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        vidPlayPauseBtn.setGravity(Gravity.CENTER);
        vidPlayPauseBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            toggleVideoPlayPause();
        });
        videoPlayerBar.addView(vidPlayPauseBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        vidCurTime = new TextView(this);
        vidCurTime.setText("0:00");
        vidCurTime.setTextColor(0xE6FFFFFF);
        vidCurTime.setTextSize(10.5f);
        vidCurTime.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        vidCurTime.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT);
        ctLp.leftMargin = dp(2);
        videoPlayerBar.addView(vidCurTime, ctLp);

        vidSeekBar = new SeekBar(this);
        vidSeekBar.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        vidSeekBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x48FFFFFF));
        vidSeekBar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        vidSeekBar.setSplitTrack(false);
        vidSeekBar.setPadding(dp(8), 0, dp(8), 0);
        vidSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    vidCurTime.setText(formatDurationClock(progress));
                    if (videoView != null) {
                        try {
                            videoView.seekTo(progress);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                videoSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                videoSeeking = false;
                if (videoView != null) {
                    try {
                        videoView.seekTo(sb.getProgress());
                    } catch (Exception ignored) {
                    }
                }
            }
        });
        videoPlayerBar.addView(vidSeekBar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        vidTotalTime = new TextView(this);
        vidTotalTime.setText("0:00");
        vidTotalTime.setTextColor(0x99FFFFFF);
        vidTotalTime.setTextSize(10.5f);
        vidTotalTime.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        vidTotalTime.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT);
        ttLp.rightMargin = dp(4);
        videoPlayerBar.addView(vidTotalTime, ttLp);

        vidMuteBtn = new TextView(this);
        vidMuteBtn.setText("VOL");
        vidMuteBtn.setTextColor(Color.WHITE);
        vidMuteBtn.setTextSize(9.5f);
        vidMuteBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        vidMuteBtn.setGravity(Gravity.CENTER);
        vidMuteBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        vidMuteBtn.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        vidMuteBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            videoMuted = !videoMuted;
            applyVideoMuteState();
        });
        videoPlayerBar.addView(vidMuteBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(26)));

        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        vpLp.bottomMargin = dp(10);
        viewerBottomDeck.addView(videoPlayerBar, vpLp);

        // 2. Floating Liquid Glass Bottom Action Pill (Prev | Share | Delete | Next)
        botPill = new LinearLayout(this);
        botPill.setOrientation(LinearLayout.HORIZONTAL);
        botPill.setGravity(Gravity.CENTER);
        botPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        botPill.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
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
        delBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            confirmDeleteCurrentGlass();
        });

        ImageView nextBtn = makePillIconBtn(R.drawable.ic_chevron_right);
        nextBtn.setOnClickListener(v -> {
            if (currentIndex < allItems.size() - 1) {
                currentIndex++;
                showCurrentItem();
            }
        });

        botPill.addView(prevBtn);
        botPill.addView(shareBtn);
        botPill.addView(delBtn);
        botPill.addView(nextBtn);

        viewerBottomDeck.addView(botPill, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)));

        FrameLayout.LayoutParams deckLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        deckLp.bottomMargin = dp(24);
        viewerLayer.addView(viewerBottomDeck, deckLp);
    }

    private void toggleViewerChrome() {
        if (allItems.isEmpty() || activeGlassModal != null) return;
        chromeVisible = !chromeVisible;
        animateViewerChrome(chromeVisible);
    }

    private void animateViewerChrome(boolean show) {
        if (viewerTopBar == null || viewerBottomDeck == null) return;
        if (show) {
            viewerTopBar.setVisibility(View.VISIBLE);
            viewerTopBar.animate().alpha(1f).setDuration(180).start();
            viewerBottomDeck.setVisibility(View.VISIBLE);
            viewerBottomDeck.animate().alpha(1f).setDuration(180).start();
            if (livePhotoBadge != null && currentLiveMp4File != null) {
                livePhotoBadge.setVisibility(View.VISIBLE);
                livePhotoBadge.animate().alpha(1f).setDuration(180).start();
            }
        } else {
            viewerTopBar.animate().alpha(0f).setDuration(160)
                    .withEndAction(() -> viewerTopBar.setVisibility(View.GONE)).start();
            viewerBottomDeck.animate().alpha(0f).setDuration(160)
                    .withEndAction(() -> viewerBottomDeck.setVisibility(View.GONE)).start();
            if (livePhotoBadge != null && !playingLivePhoto && livePhotoBadge.getVisibility() == View.VISIBLE) {
                livePhotoBadge.animate().alpha(0f).setDuration(160)
                        .withEndAction(() -> livePhotoBadge.setVisibility(View.GONE)).start();
            }
        }
    }

    private void startLivePhotoPlayback(boolean byHold) {
        if (currentLiveMp4File == null || !currentLiveMp4File.exists() || gridOpen) return;
        playingLivePhoto = true;
        liveTriggeredByHold = byHold;

        float d = getResources().getDisplayMetrics().density;
        if (livePhotoBadge != null) {
            livePhotoBadge.performHapticFeedback(byHold ? HapticFeedbackConstants.LONG_PRESS : HapticFeedbackConstants.CLOCK_TICK);
            livePhotoBadge.setVisibility(View.VISIBLE);
            livePhotoBadge.setAlpha(1f);
            livePhotoBadge.setTextColor(0xFFFFD60A);
            livePhotoBadge.setBackground(LiquidGlassDrawable.pill(d, true, true, glassTint));
            livePhotoBadge.animate().scaleX(1.06f).scaleY(1.06f).setDuration(140)
                    .withEndAction(() -> livePhotoBadge.animate().scaleX(1f).scaleY(1f).setDuration(140).start()).start();
        }

        mainHandler.removeCallbacks(videoProgressTick);
        videoPlayerBar.setVisibility(View.GONE);
        centerPlayBadge.setVisibility(View.GONE);

        videoStage.animate().cancel();
        videoStage.setAlpha(0f);
        videoStage.setScaleX(1.0f);
        videoStage.setScaleY(1.0f);
        videoStage.setVisibility(View.VISIBLE);

        videoView.stopPlayback();
        videoView.setVideoPath(currentLiveMp4File.getAbsolutePath());
        videoView.setOnPreparedListener(mp -> {
            if (!playingLivePhoto) return;
            activeMediaPlayer = mp;
            mp.setLooping(false);
            try {
                mp.setVolume(1f, 1f);
            } catch (Exception ignored) {
            }
            videoView.start();
            videoStage.animate().alpha(1f).setDuration(140).start();
            videoStage.animate().scaleX(1.03f).scaleY(1.03f).setDuration(2200)
                    .setInterpolator(new DecelerateInterpolator(1.2f)).start();
        });
        videoView.setOnCompletionListener(mp -> {
            if (playingLivePhoto) {
                stopLivePhotoPlayback();
            }
        });
        videoView.setOnErrorListener((mp, what, extra) -> {
            if (playingLivePhoto) {
                stopLivePhotoPlayback();
            }
            return true;
        });
    }

    private void stopLivePhotoPlayback() {
        if (!playingLivePhoto) return;
        playingLivePhoto = false;
        liveTriggeredByHold = false;
        activeMediaPlayer = null;
        try {
            videoView.stopPlayback();
        } catch (Exception ignored) {
        }
        resetLiveBadgeAppearance();

        videoStage.animate().cancel();
        videoStage.animate()
                .alpha(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(170)
                .withEndAction(() -> {
                    if (!playingLivePhoto) {
                        videoStage.setVisibility(View.GONE);
                        videoStage.setAlpha(1f);
                        videoStage.setScaleX(1f);
                        videoStage.setScaleY(1f);
                    }
                }).start();
    }

    private void stopLivePhotoPlaybackImmediate() {
        playingLivePhoto = false;
        liveTriggeredByHold = false;
        activeMediaPlayer = null;
        if (videoView != null) {
            try {
                videoView.stopPlayback();
            } catch (Exception ignored) {
            }
        }
        if (videoStage != null) {
            videoStage.animate().cancel();
            videoStage.setAlpha(1f);
            videoStage.setScaleX(1f);
            videoStage.setScaleY(1f);
        }
        resetLiveBadgeAppearance();
    }

    private void resetLiveBadgeAppearance() {
        if (livePhotoBadge == null) return;
        float d = getResources().getDisplayMetrics().density;
        livePhotoBadge.setTextColor(Color.WHITE);
        livePhotoBadge.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        if (currentLiveMp4File == null || !chromeVisible) {
            livePhotoBadge.setVisibility(View.GONE);
        }
    }

    private void toggleVideoPlayPause() {
        if (playingLivePhoto || videoView == null || videoStage.getVisibility() != View.VISIBLE) return;
        try {
            if (videoView.isPlaying()) {
                videoView.pause();
                updateVideoPlayUi(false);
            } else {
                videoView.start();
                updateVideoPlayUi(true);
                mainHandler.removeCallbacks(videoProgressTick);
                mainHandler.post(videoProgressTick);
            }
        } catch (Exception ignored) {
        }
    }

    private void updateVideoPlayUi(boolean playing) {
        if (vidPlayPauseBtn != null) {
            vidPlayPauseBtn.setText(playing ? "❚❚" : "▶");
        }
        if (centerPlayBadge != null) {
            centerPlayBadge.setVisibility(playing ? View.GONE : View.VISIBLE);
        }
    }

    private void applyVideoMuteState() {
        if (activeMediaPlayer != null) {
            try {
                float vol = videoMuted ? 0f : 1f;
                activeMediaPlayer.setVolume(vol, vol);
            } catch (Exception ignored) {
            }
        }
        if (vidMuteBtn != null) {
            float d = getResources().getDisplayMetrics().density;
            vidMuteBtn.setText(videoMuted ? "MUTE" : "VOL");
            vidMuteBtn.setTextColor(videoMuted ? 0xFFFFD60A : Color.WHITE);
            vidMuteBtn.setBackground(LiquidGlassDrawable.pill(d, videoMuted, videoMuted, glassTint));
        }
    }

    /**
     * Built-in iPhone Photos (iOS 26/27) Style Edge-to-Edge 3-Column Grid Gallery.
     */
    private void buildGridLayer(float d) {
        gridLayer = new FrameLayout(this);
        gridLayer.setBackgroundColor(0xFF000000);

        gridView = new GridView(this);
        gridView.setNumColumns(3);
        int gap = dp(2);
        gridView.setHorizontalSpacing(gap);
        gridView.setVerticalSpacing(gap);
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gridView.setClipToPadding(false);
        gridView.setPadding(0, dp(104), 0, dp(100));
        gridView.setVerticalScrollBarEnabled(false);
        gridAdapter = new GalleryGridAdapter();
        gridView.setAdapter(gridAdapter);

        gridView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= filteredItems.size()) return;
            MediaItem clicked = filteredItems.get(position);
            if (selectionMode) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (selectedIds.contains(clicked.id)) {
                    selectedIds.remove(clicked.id);
                } else {
                    selectedIds.add(clicked.id);
                }
                updateSelectionUi();
                gridAdapter.notifyDataSetChanged();
            } else {
                int idxInAll = findIndexInAll(clicked.id);
                if (idxInAll >= 0) currentIndex = idxInAll;
                closeGridView();
                showCurrentItem();
            }
        });

        gridView.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= filteredItems.size()) return false;
            MediaItem clicked = filteredItems.get(position);
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (!selectionMode) {
                selectionMode = true;
                selectedIds.clear();
            }
            selectedIds.add(clicked.id);
            updateSelectionUi();
            gridAdapter.notifyDataSetChanged();
            return true;
        });

        gridLayer.addView(gridView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        gridEmptyView = new TextView(this);
        gridEmptyView.setText("Belum ada media untuk filter ini");
        gridEmptyView.setTextColor(0x99FFFFFF);
        gridEmptyView.setTextSize(14f);
        gridEmptyView.setGravity(Gravity.CENTER);
        gridEmptyView.setVisibility(View.GONE);
        gridLayer.addView(gridEmptyView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        View topFade = new View(this);
        topFade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xC8000000, 0x00000000}));
        gridLayer.addView(topFade, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(112), Gravity.TOP));

        View botFade = new View(this);
        botFade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xC8000000, 0x00000000}));
        gridLayer.addView(botFade, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(108), Gravity.BOTTOM));

        // Floating Liquid Glass Top Header Bar over Grid
        gridTopBar = new FrameLayout(this);
        gridTopBar.setPadding(dp(14), dp(38), dp(14), dp(10));

        ImageView gridBackBtn = makeCircleIconBtn(R.drawable.ic_back, d);
        gridBackBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (selectionMode) {
                exitSelectionMode();
            } else if (!allItems.isEmpty()) {
                closeGridView();
            } else {
                finish();
            }
        });
        gridTopBar.addView(gridBackBtn, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.START | Gravity.CENTER_VERTICAL));

        LinearLayout titlePill = new LinearLayout(this);
        titlePill.setOrientation(LinearLayout.VERTICAL);
        titlePill.setGravity(Gravity.CENTER);
        titlePill.setPadding(dp(18), dp(6), dp(18), dp(6));
        titlePill.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        titlePill.setElevation(dp(4));

        gridHeaderTitle = new TextView(this);
        gridHeaderTitle.setText("Galeri CineZoom");
        gridHeaderTitle.setTextColor(Color.WHITE);
        gridHeaderTitle.setTextSize(13f);
        gridHeaderTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        gridHeaderTitle.setGravity(Gravity.CENTER);
        titlePill.addView(gridHeaderTitle);

        gridHeaderSubtitle = new TextView(this);
        gridHeaderSubtitle.setText("0 item");
        gridHeaderSubtitle.setTextColor(0xB8FFFFFF);
        gridHeaderSubtitle.setTextSize(10.5f);
        gridHeaderSubtitle.setGravity(Gravity.CENTER);
        titlePill.addView(gridHeaderSubtitle);

        gridTopBar.addView(titlePill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        gridSelectBtn = new TextView(this);
        gridSelectBtn.setText("Pilih");
        gridSelectBtn.setTextColor(Color.WHITE);
        gridSelectBtn.setTextSize(12f);
        gridSelectBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        gridSelectBtn.setGravity(Gravity.CENTER);
        gridSelectBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        gridSelectBtn.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        gridSelectBtn.setElevation(dp(4));
        gridSelectBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (selectionMode) {
                exitSelectionMode();
            } else {
                selectionMode = true;
                selectedIds.clear();
                updateSelectionUi();
                gridAdapter.notifyDataSetChanged();
            }
        });
        gridTopBar.addView(gridSelectBtn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(38), Gravity.END | Gravity.CENTER_VERTICAL));

        gridLayer.addView(gridTopBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom Floating Liquid Glass Segmented Filter Pill ("Semua" | "Foto" | "Video")
        gridFilterPill = new LinearLayout(this);
        gridFilterPill.setOrientation(LinearLayout.HORIZONTAL);
        gridFilterPill.setGravity(Gravity.CENTER);
        gridFilterPill.setPadding(dp(5), dp(5), dp(5), dp(5));
        gridFilterPill.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        gridFilterPill.setElevation(dp(6));

        filterAllBtn = makeFilterTab("Semua", FILTER_ALL);
        filterPhotoBtn = makeFilterTab("Foto", FILTER_PHOTOS);
        filterVideoBtn = makeFilterTab("Video", FILTER_VIDEOS);
        gridFilterPill.addView(filterAllBtn);
        gridFilterPill.addView(filterPhotoBtn);
        gridFilterPill.addView(filterVideoBtn);

        FrameLayout.LayoutParams fpLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(46), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        fpLp.bottomMargin = dp(28);
        gridLayer.addView(gridFilterPill, fpLp);

        // Bottom Floating Liquid Glass Multi-Select Action Pill ("Bagikan" | "Hapus")
        gridSelectActionPill = new LinearLayout(this);
        gridSelectActionPill.setOrientation(LinearLayout.HORIZONTAL);
        gridSelectActionPill.setGravity(Gravity.CENTER);
        gridSelectActionPill.setPadding(dp(8), dp(6), dp(8), dp(6));
        gridSelectActionPill.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        gridSelectActionPill.setElevation(dp(6));
        gridSelectActionPill.setVisibility(View.GONE);

        gridBatchShareBtn = new TextView(this);
        gridBatchShareBtn.setText("Bagikan");
        gridBatchShareBtn.setTextColor(Color.WHITE);
        gridBatchShareBtn.setTextSize(12.5f);
        gridBatchShareBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        gridBatchShareBtn.setGravity(Gravity.CENTER);
        gridBatchShareBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        gridBatchShareBtn.setOnClickListener(v -> shareSelectedBatch());
        gridSelectActionPill.addView(gridBatchShareBtn);

        View sep = new View(this);
        sep.setBackgroundColor(0x38FFFFFF);
        gridSelectActionPill.addView(sep, new LinearLayout.LayoutParams(dp(1), dp(22)));

        gridBatchDeleteBtn = new TextView(this);
        gridBatchDeleteBtn.setText("Hapus");
        gridBatchDeleteBtn.setTextColor(0xFFFF453A);
        gridBatchDeleteBtn.setTextSize(12.5f);
        gridBatchDeleteBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        gridBatchDeleteBtn.setGravity(Gravity.CENTER);
        gridBatchDeleteBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        gridBatchDeleteBtn.setOnClickListener(v -> confirmDeleteSelectedGlass());
        gridSelectActionPill.addView(gridBatchDeleteBtn);

        FrameLayout.LayoutParams spLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, dp(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        spLp.bottomMargin = dp(28);
        gridLayer.addView(gridSelectActionPill, spLp);

        updateFilterPillHighlights();
    }

    private TextView makeFilterTab(String label, int filterType) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(18), dp(7), dp(18), dp(7));
        tv.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            activeFilter = filterType;
            rebuildFilteredList();
            updateFilterPillHighlights();
        });
        return tv;
    }

    private void updateFilterPillHighlights() {
        float d = getResources().getDisplayMetrics().density;
        styleFilterTab(filterAllBtn, activeFilter == FILTER_ALL, d);
        styleFilterTab(filterPhotoBtn, activeFilter == FILTER_PHOTOS, d);
        styleFilterTab(filterVideoBtn, activeFilter == FILTER_VIDEOS, d);
    }

    private void styleFilterTab(TextView tv, boolean active, float d) {
        if (tv == null) return;
        tv.setTextColor(active ? 0xFFFFD60A : 0xCCFFFFFF);
        if (active) {
            tv.setBackground(LiquidGlassDrawable.pill(d, true, true, glassTint));
        } else {
            tv.setBackground(null);
        }
    }

    private void openGridView() {
        if (gridOpen) return;
        gridOpen = true;
        mainHandler.removeCallbacks(videoProgressTick);
        if (playingLivePhoto) {
            stopLivePhotoPlaybackImmediate();
        } else if (videoView != null && videoView.isPlaying()) {
            videoView.pause();
            updateVideoPlayUi(false);
        }
        rebuildFilteredList();
        updateGridHeaderCounts();
        updateSelectionUi();

        gridLayer.setAlpha(0f);
        gridLayer.setScaleX(0.96f);
        gridLayer.setScaleY(0.96f);
        gridLayer.setVisibility(View.VISIBLE);
        gridLayer.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220)
                .setInterpolator(new DecelerateInterpolator(2f))
                .start();
    }

    private void closeGridView() {
        if (!gridOpen) return;
        gridOpen = false;
        exitSelectionMode();
        gridLayer.animate()
                .alpha(0f)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .setDuration(180)
                .withEndAction(() -> gridLayer.setVisibility(View.GONE))
                .start();
    }

    private void exitSelectionMode() {
        selectionMode = false;
        selectedIds.clear();
        updateSelectionUi();
        if (gridAdapter != null) gridAdapter.notifyDataSetChanged();
    }

    private void updateSelectionUi() {
        float d = getResources().getDisplayMetrics().density;
        if (selectionMode) {
            gridSelectBtn.setText("Selesai");
            gridSelectBtn.setTextColor(0xFFFFD60A);
            gridSelectBtn.setBackground(LiquidGlassDrawable.pill(d, true, true, glassTint));
            gridFilterPill.setVisibility(View.GONE);
            gridSelectActionPill.setVisibility(View.VISIBLE);
            int n = selectedIds.size();
            gridHeaderTitle.setText(n == 0 ? "Pilih Media" : (n + " Dipilih"));
            gridBatchShareBtn.setText(n > 0 ? ("Bagikan (" + n + ")") : "Bagikan");
            gridBatchDeleteBtn.setText(n > 0 ? ("Hapus (" + n + ")") : "Hapus");
            gridBatchShareBtn.setAlpha(n > 0 ? 1f : 0.4f);
            gridBatchDeleteBtn.setAlpha(n > 0 ? 1f : 0.4f);
        } else {
            gridSelectBtn.setText("Pilih");
            gridSelectBtn.setTextColor(Color.WHITE);
            gridSelectBtn.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
            gridFilterPill.setVisibility(View.VISIBLE);
            gridSelectActionPill.setVisibility(View.GONE);
            gridHeaderTitle.setText("Galeri CineZoom");
            updateGridHeaderCounts();
        }
    }

    private void updateGridHeaderCounts() {
        int photos = 0;
        int videos = 0;
        for (MediaItem m : allItems) {
            if (m.isVideo) videos++;
            else photos++;
        }
        gridHeaderSubtitle.setText(allItems.size() + " item · " + photos + " Foto, " + videos + " Video");
    }

    private void rebuildFilteredList() {
        filteredItems.clear();
        for (MediaItem m : allItems) {
            if (activeFilter == FILTER_ALL
                    || (activeFilter == FILTER_PHOTOS && !m.isVideo)
                    || (activeFilter == FILTER_VIDEOS && m.isVideo)) {
                filteredItems.add(m);
            }
        }
        if (gridAdapter != null) gridAdapter.notifyDataSetChanged();
        if (gridEmptyView != null) {
            gridEmptyView.setVisibility(filteredItems.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private int findIndexInAll(long id) {
        for (int i = 0; i < allItems.size(); i++) {
            if (allItems.get(i).id == id) return i;
        }
        return -1;
    }

    // ==================== Media Loading & Viewer ====================

    private void loadMediaList() {
        new Thread(() -> {
            List<MediaItem> found = MediaStoreHelper.queryCineZoomMedia(this);
            runOnUiThread(() -> {
                allItems = found;
                if (currentIndex >= allItems.size()) currentIndex = Math.max(0, allItems.size() - 1);
                rebuildFilteredList();
                updateGridHeaderCounts();
                showCurrentItem();
            });
        }).start();
    }

    private void showCurrentItem() {
        mainHandler.removeCallbacks(videoProgressTick);
        stopLivePhotoPlaybackImmediate();
        currentLiveMp4File = null;
        if (livePhotoBadge != null) livePhotoBadge.setVisibility(View.GONE);
        imageView.resetZoom();

        if (allItems.isEmpty()) {
            titleView.setText("Galeri · Kosong");
            emptyView.setVisibility(View.VISIBLE);
            imageView.setVisibility(View.GONE);
            videoStage.setVisibility(View.GONE);
            videoPlayerBar.setVisibility(View.GONE);
            botPill.setVisibility(View.GONE);
            chromeVisible = true;
            viewerTopBar.setVisibility(View.VISIBLE);
            viewerTopBar.setAlpha(1f);
            viewerBottomDeck.setVisibility(View.GONE);
            return;
        }

        emptyView.setVisibility(View.GONE);
        botPill.setVisibility(View.VISIBLE);
        if (chromeVisible && activeGlassModal == null) {
            viewerTopBar.setVisibility(View.VISIBLE);
            viewerTopBar.setAlpha(1f);
            viewerBottomDeck.setVisibility(View.VISIBLE);
            viewerBottomDeck.setAlpha(1f);
        }

        MediaItem item = allItems.get(currentIndex);
        boolean isLiveNamed = !item.isVideo && item.displayName != null && item.displayName.startsWith("MVIMG_");
        titleView.setText((currentIndex + 1) + " / " + allItems.size() + " · "
                + (item.isVideo ? "VIDEO" : (isLiveNamed ? "LIVE" : "FOTO")) + " ▾");

        if (item.isVideo) {
            imageView.setVisibility(View.GONE);
            videoStage.setVisibility(View.VISIBLE);
            videoPlayerBar.setVisibility(View.VISIBLE);
            videoDurationMs = (int) Math.max(1000L, item.durationMs);
            vidSeekBar.setMax(videoDurationMs);
            vidSeekBar.setProgress(0);
            vidCurTime.setText("0:00");
            vidTotalTime.setText(formatDurationClock(videoDurationMs));
            applyVideoMuteState();
            updateVideoPlayUi(true);

            videoView.setOnCompletionListener(null);
            videoView.setOnErrorListener(null);
            videoView.setVideoURI(item.uri);
            videoView.setOnPreparedListener(mp -> {
                if (playingLivePhoto) return;
                activeMediaPlayer = mp;
                mp.setLooping(true);
                videoDurationMs = Math.max(1, mp.getDuration());
                vidSeekBar.setMax(videoDurationMs);
                vidTotalTime.setText(formatDurationClock(videoDurationMs));
                applyVideoMuteState();
                if (!gridOpen) {
                    videoView.start();
                    updateVideoPlayUi(true);
                    mainHandler.removeCallbacks(videoProgressTick);
                    mainHandler.post(videoProgressTick);
                } else {
                    updateVideoPlayUi(false);
                }
            });
        } else {
            videoStage.setVisibility(View.GONE);
            videoPlayerBar.setVisibility(View.GONE);
            imageView.setVisibility(View.VISIBLE);
            loadPhotoAsync(item);
            detectLivePhotoAsync(item);
        }
    }

    private void detectLivePhotoAsync(final MediaItem item) {
        final long targetId = item.id;
        thumbExecutor.execute(() -> {
            File mp4 = LivePhotoBuffer.extractEmbeddedMp4(this, item.uri, item.id);
            if (mp4 == null || !mp4.exists()) return;
            runOnUiThread(() -> {
                if (allItems.isEmpty() || currentIndex >= allItems.size() || allItems.get(currentIndex).id != targetId) {
                    return;
                }
                currentLiveMp4File = mp4;
                titleView.setText((currentIndex + 1) + " / " + allItems.size() + " · LIVE ▾");
                if (livePhotoBadge != null && chromeVisible) {
                    livePhotoBadge.setAlpha(0f);
                    livePhotoBadge.setVisibility(View.VISIBLE);
                    livePhotoBadge.animate().alpha(1f).setDuration(200).start();
                }
            });
        });
    }

    private void loadPhotoAsync(MediaItem item) {
        final long targetId = item.id;
        new Thread(() -> {
            Bitmap bmp = null;
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                try (InputStream is = getContentResolver().openInputStream(item.uri)) {
                    BitmapFactory.decodeStream(is, null, opts);
                }
                int sample = 1;
                while ((opts.outWidth / sample) > 2560 || (opts.outHeight / sample) > 2560) {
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
                if (allItems.isEmpty() || currentIndex >= allItems.size() || allItems.get(currentIndex).id != targetId) {
                    return;
                }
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

    // ==================== iOS 27 Liquid Glass Info Sheet ====================

    private static class MediaDetailSpec {
        String cameraTitle;
        String[] chipLabels = new String[4];
        String[] chipValues = new String[4];
        String resolutionStr;
    }

    private void showInfoGlassSheet() {
        if (allItems.isEmpty()) return;
        dismissGlassModalImmediate();

        final MediaItem item = allItems.get(currentIndex);
        final float d = getResources().getDisplayMetrics().density;

        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(0x98000000);
        backdrop.setOnClickListener(v -> dismissGlassModal());

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(18), dp(10), dp(18), dp(18));
        sheet.setBackground(LiquidGlassDrawable.card(d, 28f, Math.max(0.60f, glassTint)));
        sheet.setElevation(dp(16));
        sheet.setClickable(true);

        View grabber = new View(this);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(0x66FFFFFF);
        gb.setCornerRadius(dp(2));
        grabber.setBackground(gb);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(dp(38), dp(4));
        gLp.gravity = Gravity.CENTER_HORIZONTAL;
        gLp.bottomMargin = dp(12);
        sheet.addView(grabber, gLp);

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(new SimpleDateFormat("dd MMM yyyy · HH:mm", Locale.US)
                .format(new Date(item.dateAddedSec * 1000L)));
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(16.5f);
        tvTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titleCol.addView(tvTitle);

        TextView tvFile = new TextView(this);
        tvFile.setText(item.displayName);
        tvFile.setTextColor(0xA8FFFFFF);
        tvFile.setTextSize(11.5f);
        tvFile.setSingleLine(true);
        tvFile.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleCol.addView(tvFile);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeX = new TextView(this);
        closeX.setText("✕");
        closeX.setTextColor(Color.WHITE);
        closeX.setTextSize(14f);
        closeX.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        closeX.setGravity(Gravity.CENTER);
        closeX.setBackground(LiquidGlassDrawable.pill(d, false, false, glassTint));
        closeX.setOnClickListener(v -> dismissGlassModal());
        headerRow.addView(closeX, new LinearLayout.LayoutParams(dp(34), dp(34)));
        sheet.addView(headerRow);

        // Card 1: iPhone Photos-style Camera / Video Telemetry Card
        LinearLayout techCard = new LinearLayout(this);
        techCard.setOrientation(LinearLayout.VERTICAL);
        techCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        techCard.setBackground(LiquidGlassDrawable.sheetGroup(d, 18f, glassTint));
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tcLp.topMargin = dp(14);
        sheet.addView(techCard, tcLp);

        TextView tvCamHeader = new TextView(this);
        tvCamHeader.setText(item.isVideo ? "CineZoom Video · MP4" : DeviceName.marketing());
        tvCamHeader.setTextColor(0xFFFFD60A);
        tvCamHeader.setTextSize(12.5f);
        tvCamHeader.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        techCard.addView(tvCamHeader);

        LinearLayout metricsRow = new LinearLayout(this);
        metricsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = dp(10);
        techCard.addView(metricsRow, mrLp);

        final TextView[] valViews = new TextView[4];
        final TextView[] lblViews = new TextView[4];
        String[] initLabels = item.isVideo
                ? new String[]{"KUALITAS", "FPS", "DURASI", "BITRATE"}
                : new String[]{"ISO", "SHUTTER", "APERTURE", "FOCAL"};

        for (int i = 0; i < 4; i++) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            col.setPadding(dp(4), dp(6), dp(4), dp(6));
            col.setBackground(LiquidGlassDrawable.card(d, 12f, Math.min(1f, glassTint * 0.45f)));

            TextView valTv = new TextView(this);
            valTv.setText("…");
            valTv.setTextColor(Color.WHITE);
            valTv.setTextSize(12.5f);
            valTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            valTv.setGravity(Gravity.CENTER);
            valTv.setSingleLine(true);
            col.addView(valTv);

            TextView lblTv = new TextView(this);
            lblTv.setText(initLabels[i]);
            lblTv.setTextColor(0x8EFFFFFF);
            lblTv.setTextSize(9f);
            lblTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            lblTv.setGravity(Gravity.CENTER);
            lblTv.setSingleLine(true);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(2);
            col.addView(lblTv, llp);

            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) cLp.leftMargin = dp(6);
            metricsRow.addView(col, cLp);
            valViews[i] = valTv;
            lblViews[i] = lblTv;
        }

        // Card 2: File Details List
        LinearLayout fileCard = new LinearLayout(this);
        fileCard.setOrientation(LinearLayout.VERTICAL);
        fileCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        fileCard.setBackground(LiquidGlassDrawable.sheetGroup(d, 18f, glassTint));
        LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fcLp.topMargin = dp(10);
        sheet.addView(fileCard, fcLp);

        TextView resVal = addInfoKeyValueRow(fileCard, "Dimensi",
                (item.width > 0 && item.height > 0) ? (item.width + " × " + item.height + " px") : "Memuat...", true);
        addInfoKeyValueRow(fileCard, "Ukuran File",
                String.format(Locale.US, "%.2f MB", item.sizeBytes / (1024f * 1024f)), true);
        addInfoKeyValueRow(fileCard, "Format",
                item.mimeType != null ? item.mimeType.toUpperCase(Locale.US) : (item.isVideo ? "VIDEO/MP4" : "IMAGE/JPEG"), true);
        addInfoKeyValueRow(fileCard, "Folder", "DCIM/CineZoom", false);

        TextView doneBtn = new TextView(this);
        doneBtn.setText("Selesai");
        doneBtn.setTextColor(0xFFFFD60A);
        doneBtn.setTextSize(14f);
        doneBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        doneBtn.setGravity(Gravity.CENTER);
        doneBtn.setPadding(0, dp(12), 0, dp(12));
        doneBtn.setBackground(LiquidGlassDrawable.pill(d, false, true, glassTint));
        doneBtn.setOnClickListener(v -> dismissGlassModal());
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(14);
        sheet.addView(doneBtn, dLp);

        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        sLp.leftMargin = dp(12);
        sLp.rightMargin = dp(12);
        // Sit cleanly ABOVE Android system navigation bar!
        sLp.bottomMargin = sysBottomInset + dp(16);
        backdrop.addView(sheet, sLp);

        presentGlassModal(backdrop, sheet);

        new Thread(() -> {
            MediaDetailSpec spec = extractMediaDetailSpec(item);
            runOnUiThread(() -> {
                if (activeGlassModal != backdrop) return;
                if (spec.cameraTitle != null) tvCamHeader.setText(spec.cameraTitle);
                if (spec.resolutionStr != null) resVal.setText(spec.resolutionStr);
                for (int i = 0; i < 4; i++) {
                    if (spec.chipLabels[i] != null) lblViews[i].setText(spec.chipLabels[i]);
                    valViews[i].setText(spec.chipValues[i] != null ? spec.chipValues[i] : "—");
                }
            });
        }).start();
    }

    private TextView addInfoKeyValueRow(LinearLayout parent, String key, String value, boolean addDivider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));

        TextView kTv = new TextView(this);
        kTv.setText(key);
        kTv.setTextColor(0xAAFFFFFF);
        kTv.setTextSize(12.5f);
        row.addView(kTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView vTv = new TextView(this);
        vTv.setText(value);
        vTv.setTextColor(Color.WHITE);
        vTv.setTextSize(12.5f);
        vTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        vTv.setGravity(Gravity.END);
        row.addView(vTv);

        parent.addView(row);
        if (addDivider) {
            View div = new View(this);
            div.setBackgroundColor(0x1EFFFFFF);
            parent.addView(div, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        }
        return vTv;
    }

    private MediaDetailSpec extractMediaDetailSpec(MediaItem item) {
        MediaDetailSpec spec = new MediaDetailSpec();
        int w = item.width;
        int h = item.height;

        if (item.isVideo) {
            spec.cameraTitle = "CineZoom Video · MP4";
            spec.chipLabels = new String[]{"KUALITAS", "FPS", "DURASI", "BITRATE"};
            spec.chipValues = new String[]{"—", "—", formatDurationClock(item.durationMs), "—"};

            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(this, item.uri);
                String vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                String bitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
                String frames = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
                if (vw != null && vh != null) {
                    w = Integer.parseInt(vw);
                    h = Integer.parseInt(vh);
                }
                int maxSide = Math.max(w, h);
                int minSide = Math.min(w, h);
                spec.chipValues[0] = (maxSide >= 3800) ? "4K UHD" : (minSide >= 1000 ? "1080p" : (minSide + "p"));
                if (dur != null) {
                    long ms = Long.parseLong(dur);
                    spec.chipValues[2] = formatDurationClock(ms);
                    if (frames != null && ms > 0) {
                        float fps = (Long.parseLong(frames) * 1000f) / ms;
                        spec.chipValues[1] = String.format(Locale.US, "%.0f fps", fps);
                    }
                }
                if (bitrate != null) {
                    spec.chipValues[3] = String.format(Locale.US, "%.1f Mb/s", Long.parseLong(bitrate) / 1_000_000f);
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    mmr.release();
                } catch (Exception ignored) {
                }
            }
        } else {
            boolean isLivePhoto = (currentLiveMp4File != null)
                    || (item.displayName != null && item.displayName.startsWith("MVIMG_"));
            spec.cameraTitle = isLivePhoto
                    ? "◉ LIVE PHOTO · " + DeviceName.marketing()
                    : DeviceName.marketing();
            spec.chipLabels = new String[]{"ISO", "SHUTTER", "APERTURE", "FOCAL"};
            spec.chipValues = new String[]{"Auto", "Auto", "f/1.8", "26 mm"};

            try (InputStream is = getContentResolver().openInputStream(item.uri)) {
                if (is != null) {
                    ExifInterface exif = new ExifInterface(is);
                    String model = exif.getAttribute(ExifInterface.TAG_MODEL);
                    if (model != null && !model.trim().isEmpty()) {
                        spec.cameraTitle = (isLivePhoto ? "◉ LIVE PHOTO · " : "") + model.trim() + " · Ginkgo Optics";
                    }
                    String iso = exif.getAttribute("PhotographicSensitivity");
                    if (iso == null) iso = exif.getAttribute("ISOSpeedRatings");
                    String exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
                    String focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH);
                    String fnum = exif.getAttribute(ExifInterface.TAG_F_NUMBER);
                    String ew = exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH);
                    String eh = exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH);
                    if ((w <= 0 || h <= 0) && ew != null && eh != null) {
                        w = Integer.parseInt(ew);
                        h = Integer.parseInt(eh);
                    }
                    if (iso != null) spec.chipValues[0] = "ISO " + iso;
                    if (exp != null) spec.chipValues[1] = formatExifShutter(exp);
                    if (fnum != null) spec.chipValues[2] = "f/" + fnum;
                    if (focal != null) spec.chipValues[3] = formatExifFocal(focal);
                }
            } catch (Exception ignored) {
            }
        }

        if (w > 0 && h > 0) {
            float mp = (w * h) / 1_000_000f;
            spec.resolutionStr = item.isVideo
                    ? (w + " × " + h + " px")
                    : String.format(Locale.US, "%d × %d (%.1f MP)", w, h, mp);
        }
        return spec;
    }

    private static String formatExifShutter(String raw) {
        try {
            double s = Double.parseDouble(raw);
            if (s > 0 && s < 0.95) {
                return "1/" + Math.max(1, Math.round(1.0 / s)) + "s";
            }
            return String.format(Locale.US, "%.1fs", s);
        } catch (Exception e) {
            return raw + "s";
        }
    }

    private static String formatExifFocal(String raw) {
        try {
            if (raw.contains("/")) {
                String[] p = raw.split("/");
                double val = Double.parseDouble(p[0]) / Math.max(1.0, Double.parseDouble(p[1]));
                return String.format(Locale.US, "%.1f mm", val);
            }
            return String.format(Locale.US, "%.1f mm", Double.parseDouble(raw));
        } catch (Exception e) {
            return raw + " mm";
        }
    }

    // ==================== iOS 27 Liquid Glass Delete Confirmation Sheet ====================

    private void confirmDeleteCurrentGlass() {
        if (allItems.isEmpty()) return;
        List<MediaItem> single = new ArrayList<>();
        single.add(allItems.get(currentIndex));
        showDeleteGlassSheet(single);
    }

    private void confirmDeleteSelectedGlass() {
        if (selectedIds.isEmpty()) return;
        List<MediaItem> targets = new ArrayList<>();
        for (MediaItem m : allItems) {
            if (selectedIds.contains(m.id)) targets.add(m);
        }
        if (!targets.isEmpty()) {
            showDeleteGlassSheet(targets);
        }
    }

    private void showDeleteGlassSheet(final List<MediaItem> targets) {
        if (targets == null || targets.isEmpty()) return;
        dismissGlassModalImmediate();

        final float d = getResources().getDisplayMetrics().density;
        final boolean isSingle = targets.size() == 1;
        final MediaItem first = targets.get(0);

        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(0x98000000);
        backdrop.setOnClickListener(v -> dismissGlassModal());

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setClickable(true);

        // Block 1: Liquid Glass Confirmation + Red Destructive Action Card
        LinearLayout actionCard = new LinearLayout(this);
        actionCard.setOrientation(LinearLayout.VERTICAL);
        actionCard.setBackground(LiquidGlassDrawable.card(d, 24f, Math.max(0.62f, glassTint)));
        actionCard.setElevation(dp(14));

        LinearLayout topInfo = new LinearLayout(this);
        topInfo.setOrientation(LinearLayout.HORIZONTAL);
        topInfo.setGravity(Gravity.CENTER_VERTICAL);
        topInfo.setPadding(dp(16), dp(14), dp(16), dp(14));

        ImageView miniThumb = new ImageView(this);
        miniThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable tbBg = new GradientDrawable();
        tbBg.setColor(0xFF1A1A22);
        tbBg.setCornerRadius(dp(10));
        miniThumb.setBackground(tbBg);
        miniThumb.setClipToOutline(true);
        Bitmap cached = thumbCache.get(first.id);
        if (cached != null) {
            miniThumb.setImageBitmap(cached);
        } else {
            loadThumbnailInto(first, miniThumb);
        }
        topInfo.addView(miniThumb, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = dp(12);

        TextView tvAsk = new TextView(this);
        if (isSingle) {
            tvAsk.setText(first.isVideo ? "Hapus video ini dari perangkat?" : "Hapus foto ini dari perangkat?");
        } else {
            tvAsk.setText("Hapus " + targets.size() + " media terpilih?");
        }
        tvAsk.setTextColor(Color.WHITE);
        tvAsk.setTextSize(14f);
        tvAsk.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        textCol.addView(tvAsk);

        TextView tvSub = new TextView(this);
        if (isSingle) {
            tvSub.setText(first.displayName + " · " + String.format(Locale.US, "%.2f MB", first.sizeBytes / (1024f * 1024f)));
        } else {
            long totalBytes = 0L;
            for (MediaItem m : targets) totalBytes += m.sizeBytes;
            tvSub.setText(String.format(Locale.US, "Total %.2f MB · Tindakan tidak dapat dibatalkan", totalBytes / (1024f * 1024f)));
        }
        tvSub.setTextColor(0xA6FFFFFF);
        tvSub.setTextSize(11.5f);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        textCol.addView(tvSub, subLp);

        topInfo.addView(textCol, tcLp);
        actionCard.addView(topInfo);

        View divider = new View(this);
        divider.setBackgroundColor(0x28FFFFFF);
        actionCard.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        TextView deleteActionBtn = new TextView(this);
        if (isSingle) {
            deleteActionBtn.setText(first.isVideo ? "Hapus Video" : "Hapus Foto");
        } else {
            deleteActionBtn.setText("Hapus " + targets.size() + " Item");
        }
        deleteActionBtn.setTextColor(0xFFFF453A);
        deleteActionBtn.setTextSize(16f);
        deleteActionBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        deleteActionBtn.setGravity(Gravity.CENTER);
        deleteActionBtn.setPadding(0, dp(15), 0, dp(15));
        deleteActionBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            dismissGlassModal();
            executeDeleteTargets(targets);
        });
        actionCard.addView(deleteActionBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        container.addView(actionCard, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Block 2: Detached Floating Liquid Glass "Batal" Pill
        TextView cancelBtn = new TextView(this);
        cancelBtn.setText("Batal");
        cancelBtn.setTextColor(Color.WHITE);
        cancelBtn.setTextSize(16f);
        cancelBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setPadding(0, dp(15), 0, dp(15));
        cancelBtn.setBackground(LiquidGlassDrawable.card(d, 22f, Math.max(0.65f, glassTint)));
        cancelBtn.setElevation(dp(14));
        cancelBtn.setOnClickListener(v -> dismissGlassModal());
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = dp(10);
        container.addView(cancelBtn, cbLp);

        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cLp.leftMargin = dp(12);
        cLp.rightMargin = dp(12);
        // Sit cleanly ABOVE Android system navigation bar!
        cLp.bottomMargin = sysBottomInset + dp(16);
        backdrop.addView(container, cLp);

        presentGlassModal(backdrop, container);
    }

    private void executeDeleteTargets(List<MediaItem> targets) {
        List<Uri> needsSystemConsent = new ArrayList<>();
        int deletedCount = 0;
        for (MediaItem m : targets) {
            try {
                int del = getContentResolver().delete(m.uri, null, null);
                if (del > 0) deletedCount++;
            } catch (SecurityException se) {
                needsSystemConsent.add(m.uri);
            } catch (Exception e) {
                Toast.makeText(this, "Gagal hapus: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }

        if (!needsSystemConsent.isEmpty() && Build.VERSION.SDK_INT >= 30) {
            try {
                PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), needsSystemConsent);
                startIntentSenderForResult(pi.getIntentSender(), REQ_MEDIA_DELETE, null, 0, 0, 0);
                return;
            } catch (Exception e) {
                Toast.makeText(this, "Izin hapus ditolak: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }

        if (deletedCount > 0) {
            Toast.makeText(this, deletedCount == 1 ? "Terhapus" : (deletedCount + " media terhapus"), Toast.LENGTH_SHORT).show();
            exitSelectionMode();
            loadMediaList();
        }
    }

    /** Hides underlying bottom toolbars cleanly while Info or Delete modal is open -> ZERO visual overlap! */
    private void setUnderlyingBarsVisibleForModal(boolean visible) {
        int vis = visible ? View.VISIBLE : View.INVISIBLE;
        if (!gridOpen) {
            if (viewerBottomDeck != null && (!visible || (chromeVisible && !allItems.isEmpty()))) {
                viewerBottomDeck.setVisibility(vis);
            }
            if (livePhotoBadge != null && currentLiveMp4File != null && (!visible || chromeVisible)) {
                livePhotoBadge.setVisibility(vis);
            }
        } else {
            if (selectionMode) {
                if (gridSelectActionPill != null) gridSelectActionPill.setVisibility(vis);
            } else {
                if (gridFilterPill != null) gridFilterPill.setVisibility(vis);
            }
        }
    }

    private void presentGlassModal(FrameLayout backdrop, View sheet) {
        activeGlassModal = backdrop;
        setUnderlyingBarsVisibleForModal(false);
        rootLayout.addView(backdrop, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        backdrop.setAlpha(0f);
        sheet.setTranslationY(dp(64));
        backdrop.animate().alpha(1f).setDuration(200).start();
        sheet.animate()
                .translationY(0f)
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator(2.2f))
                .start();
    }

    private void dismissGlassModal() {
        final FrameLayout modal = activeGlassModal;
        if (modal == null) return;
        activeGlassModal = null;
        setUnderlyingBarsVisibleForModal(true);
        modal.animate()
                .alpha(0f)
                .setDuration(170)
                .withEndAction(() -> rootLayout.removeView(modal))
                .start();
    }

    private void dismissGlassModalImmediate() {
        if (activeGlassModal != null) {
            rootLayout.removeView(activeGlassModal);
            activeGlassModal = null;
            setUnderlyingBarsVisibleForModal(true);
        }
    }

    // ==================== Sharing ====================

    private void shareCurrent() {
        if (allItems.isEmpty()) return;
        MediaItem item = allItems.get(currentIndex);
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType(item.mimeType != null ? item.mimeType : (item.isVideo ? "video/mp4" : "image/*"));
        intent.putExtra(Intent.EXTRA_STREAM, item.uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "Bagikan " + item.displayName));
    }

    private void shareSelectedBatch() {
        if (selectedIds.isEmpty()) return;
        ArrayList<Uri> uris = new ArrayList<>();
        for (MediaItem m : allItems) {
            if (selectedIds.contains(m.id)) uris.add(m.uri);
        }
        if (uris.isEmpty()) return;
        Intent intent;
        if (uris.size() == 1) {
            intent = new Intent(Intent.ACTION_SEND);
            intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "Bagikan " + uris.size() + " media"));
    }

    // ==================== iPhone Photos 3-Column Grid Adapter ====================

    private void loadThumbnailInto(final MediaItem item, final ImageView target) {
        final long id = item.id;
        target.setTag(id);
        Bitmap cached = thumbCache.get(id);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);
        thumbExecutor.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = getContentResolver().loadThumbnail(item.uri, new Size(320, 320), null);
            } catch (Exception ignored) {
            }
            if (bmp != null) {
                thumbCache.put(id, bmp);
            }
            final Bitmap finalBmp = bmp;
            runOnUiThread(() -> {
                Object tag = target.getTag();
                if (tag instanceof Long && ((Long) tag) == id && finalBmp != null) {
                    target.setImageBitmap(finalBmp);
                }
            });
        });
    }

    private class GalleryGridAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return filteredItems.size();
        }

        @Override
        public MediaItem getItem(int position) {
            return filteredItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return filteredItems.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            SquareCell cell;
            if (convertView instanceof SquareCell) {
                cell = (SquareCell) convertView;
            } else {
                cell = new SquareCell();
            }
            MediaItem item = filteredItems.get(position);
            boolean isCurrent = !allItems.isEmpty() && currentIndex < allItems.size()
                    && allItems.get(currentIndex).id == item.id;
            boolean isSel = selectionMode && selectedIds.contains(item.id);
            cell.bind(item, isCurrent, selectionMode, isSel);
            return cell;
        }
    }

    private class SquareCell extends FrameLayout {
        private final ImageView thumb;
        private final View bottomScrim;
        private final TextView durText;
        private final TextView liveGridBadge;
        private final View activeRing;
        private final TextView checkBadge;

        SquareCell() {
            super(GalleryActivity.this);
            setBackgroundColor(0xFF141418);

            thumb = new ImageView(GalleryActivity.this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(thumb, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            bottomScrim = new View(GalleryActivity.this);
            bottomScrim.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{0x99000000, 0x00000000}));
            addView(bottomScrim, new LayoutParams(LayoutParams.MATCH_PARENT, dp(34), Gravity.BOTTOM));

            durText = new TextView(GalleryActivity.this);
            durText.setTextColor(Color.WHITE);
            durText.setTextSize(10.5f);
            durText.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            durText.setShadowLayer(dp(3), 0f, dp(1), 0xCC000000);
            LayoutParams dLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
            dLp.rightMargin = dp(6);
            dLp.bottomMargin = dp(4);
            addView(durText, dLp);

            liveGridBadge = new TextView(GalleryActivity.this);
            liveGridBadge.setText("◉ LIVE");
            liveGridBadge.setTextColor(Color.WHITE);
            liveGridBadge.setTextSize(8.5f);
            liveGridBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            liveGridBadge.setPadding(dp(5), dp(2), dp(5), dp(2));
            GradientDrawable lgBg = new GradientDrawable();
            lgBg.setColor(0x78000000);
            lgBg.setCornerRadius(dp(8));
            liveGridBadge.setBackground(lgBg);
            liveGridBadge.setVisibility(GONE);
            LayoutParams lLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            lLp.leftMargin = dp(5);
            lLp.topMargin = dp(5);
            addView(liveGridBadge, lLp);

            activeRing = new View(GalleryActivity.this);
            GradientDrawable ring = new GradientDrawable();
            ring.setColor(Color.TRANSPARENT);
            ring.setStroke(dp(2), 0xFFFFD60A);
            activeRing.setBackground(ring);
            activeRing.setVisibility(GONE);
            addView(activeRing, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            checkBadge = new TextView(GalleryActivity.this);
            checkBadge.setTextSize(11f);
            checkBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            checkBadge.setGravity(Gravity.CENTER);
            LayoutParams cLp = new LayoutParams(dp(22), dp(22), Gravity.BOTTOM | Gravity.END);
            cLp.rightMargin = dp(6);
            cLp.bottomMargin = dp(6);
            addView(checkBadge, cLp);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec);
        }

        void bind(MediaItem item, boolean isCurrent, boolean inSelectMode, boolean isSelected) {
            loadThumbnailInto(item, thumb);

            if (item.isVideo && !inSelectMode) {
                bottomScrim.setVisibility(VISIBLE);
                durText.setVisibility(VISIBLE);
                durText.setText(formatDurationClock(item.durationMs));
            } else {
                bottomScrim.setVisibility(GONE);
                durText.setVisibility(GONE);
            }

            boolean isLive = !item.isVideo && item.displayName != null && item.displayName.startsWith("MVIMG_");
            liveGridBadge.setVisibility((isLive && !inSelectMode) ? VISIBLE : GONE);

            activeRing.setVisibility((isCurrent && !inSelectMode) ? VISIBLE : GONE);

            if (inSelectMode) {
                checkBadge.setVisibility(VISIBLE);
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                if (isSelected) {
                    bg.setColor(0xFFFFD60A);
                    bg.setStroke(dp(1.5f), Color.WHITE);
                    checkBadge.setText("✓");
                    checkBadge.setTextColor(Color.BLACK);
                    thumb.setAlpha(0.75f);
                } else {
                    bg.setColor(0x55000000);
                    bg.setStroke(dp(1.5f), 0xCCFFFFFF);
                    checkBadge.setText("");
                    thumb.setAlpha(1.0f);
                }
                checkBadge.setBackground(bg);
            } else {
                checkBadge.setVisibility(GONE);
                thumb.setAlpha(1.0f);
            }
        }
    }

    // ==================== Helpers ====================

    private static String formatDurationClock(long durationMs) {
        long totalSec = Math.max(0L, Math.round(durationMs / 1000.0));
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return String.format(Locale.US, "%d:%02d", min, sec);
    }

    private ImageView makeCircleIconBtn(int resId, float density) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(resId);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(dp(9), dp(9), dp(9), dp(9));
        iv.setBackground(LiquidGlassDrawable.pill(density, false, false, glassTint));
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

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
