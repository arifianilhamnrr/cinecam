package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import id.ginkgo.cinezoom.media.watermark.GinkgoEmblem;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.VideoStamp;
import id.ginkgo.cinezoom.model.WatermarkStyle;

/**
 * Authentic iOS 27 Liquid Glass Settings Overlay Sheet:
 * - Pure live OpenGL ES Liquid Glass refraction behind sheetCard (zero opaque scrim blocking GL glass!).
 * - Clean safe-area framing with zero camera UI bleed-through.
 * - Includes: Liquid Glass Transparency Slider, Photo Timer (OFF/3s/5s/10s), Photo Aspect Ratio (4:3/16:9/1:1),
 *   Volume Button Shutter, Video & Lens, Composition & Focus, Ginkgo Watermark, and Hardware Info.
 */
public class SettingsGlassSheet extends FrameLayout {

    public interface Callbacks {
        void onLiquidGlassTintChanged(float tintLevel);
        void onTimerChanged(int seconds);
        void onAspectRatioChanged(int aspect);
        void onGridToggled(boolean enabled);
        void onLevelerToggled(boolean enabled);
        void onWatermarkToggled(boolean enabled);
        void onMirrorFrontToggled(boolean enabled);
        void onDualLensToggled(boolean enabled);
        void onDualCamToggled(boolean enabled);
        void onDualCamLayoutChanged(int layout);
        void onHdrBalanceToggled(boolean enabled);
        void onRawPhotoToggled(boolean enabled);
        void onHighRes48Toggled(boolean enabled);
        void onCrashLogRequested();
        void onCameraReportRequested();
        void onCheckUpdateRequested();
        void onDismissed();
    }

    private final AppSettings settings;
    private final Callbacks callbacks;
    private final LinearLayout sheetCard;
    private final List<LinearLayout> groupCards = new ArrayList<>();
    private final TextView glassModeLabel;
    private final TextView[] timerBtns = new TextView[4];
    private final TextView[] aspectBtns = new TextView[3];
    private final TextView[] dualCamLayoutBtns = new TextView[2];
    private final TextView[] stampBtns = new TextView[VideoStamp.values().length];
    private final TextView[] styleBtns = new TextView[WatermarkStyle.values().length];
    private TextView crashBtn;
    private FrameLayout updateBtnContainer;
    private View updateProgressFill;
    private TextView updateBtn;
    private TextView updateHintText;
    private int updateProgressPct = -1;

    public SettingsGlassSheet(Context context, AppSettings settings, String versionName,
                              String lensSummary, int highResMegapixels, boolean hasCrashLog,
                              boolean dualCamSupported, Callbacks callbacks) {
        super(context);
        this.settings = settings;
        this.callbacks = callbacks;
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();

        // Keep root transparent so GL Liquid Glass behind sheetCard stays crystal-clear & refractive!
        setBackgroundColor(Color.TRANSPARENT);
        setClickable(true);
        setOnClickListener(v -> dismiss());

        // Main floating iOS 27 Liquid Glass sheet — GL shader renders the real optical glass behind this rect!
        sheetCard = new LinearLayout(context);
        sheetCard.setOrientation(LinearLayout.VERTICAL);
        sheetCard.setPadding(dp(16), dp(10), dp(16), dp(14));
        sheetCard.setBackgroundColor(Color.TRANSPARENT);
        sheetCard.setClickable(true);

        // 1. iOS Top Grabber Pill
        View grabber = new View(context);
        GradientDrawable grabBg = new GradientDrawable();
        grabBg.setColor(0x5AFFFFFF);
        grabBg.setCornerRadius(dp(3));
        grabber.setBackground(grabBg);
        LinearLayout.LayoutParams grabLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        grabLp.gravity = Gravity.CENTER_HORIZONTAL;
        grabLp.bottomMargin = dp(10);
        sheetCard.addView(grabber, grabLp);

        // 2. Header Row: Ginkgo Optics Logo + Title + Version + Liquid Glass Done Button
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hdrLp.bottomMargin = dp(12);
        header.setLayoutParams(hdrLp);

        View ginkgoEmblem = new View(context) {
            @Override
            protected void onDraw(Canvas canvas) {
                float r = Math.min(getWidth(), getHeight()) * 0.46f;
                GinkgoEmblem.draw(canvas, getWidth() * 0.5f, getHeight() * 0.5f, r);
            }
        };
        LinearLayout.LayoutParams embLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        embLp.rightMargin = dp(10);
        header.addView(ginkgoEmblem, embLp);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleTv = new TextView(context);
        titleTv.setText("Pengaturan");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(18f);
        titleTv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titleCol.addView(titleTv);

        TextView subTv = new TextView(context);
        subTv.setText("CineZoom v" + versionName + "  ·  Ginkgo Optics");
        subTv.setTextColor(0xB8FFFFFF);
        subTv.setTextSize(11.5f);
        titleCol.addView(subTv);
        header.addView(titleCol);

        TextView closeBtn = new TextView(context);
        closeBtn.setText("Selesai");
        closeBtn.setTextColor(0xFFFFD60A);
        closeBtn.setTextSize(12.5f);
        closeBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        closeBtn.setBackground(LiquidGlassDrawable.pill(d, false, true));
        closeBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            dismiss();
        });
        header.addView(closeBtn);
        sheetCard.addView(header);

        // 3. Scrollable Grouped iOS 27 Glass Cards
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout contentStack = new LinearLayout(context);
        contentStack.setOrientation(LinearLayout.VERTICAL);
        contentStack.setPadding(0, 0, 0, dp(8));

        // --- Group A: iOS 27 Liquid Glass Appearance ---
        addSectionTitle(contentStack, "TAMPILAN LIQUID GLASS (iOS 27)");
        LinearLayout glassGroup = createGroupCard(d, tint);
        LinearLayout sliderHeader = new LinearLayout(context);
        sliderHeader.setOrientation(LinearLayout.HORIZONTAL);
        sliderHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView sliderTitle = new TextView(context);
        sliderTitle.setText("Transparansi Liquid Glass");
        sliderTitle.setTextColor(Color.WHITE);
        sliderTitle.setTextSize(13.5f);
        sliderTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        sliderTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        glassModeLabel = new TextView(context);
        glassModeLabel.setText(formatGlassLabel(tint));
        glassModeLabel.setTextColor(0xFFFFD60A);
        glassModeLabel.setTextSize(11.5f);
        glassModeLabel.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        sliderHeader.addView(sliderTitle);
        sliderHeader.addView(glassModeLabel);
        glassGroup.addView(sliderHeader);

        SeekBar glassSlider = new SeekBar(context);
        glassSlider.setMax(100);
        glassSlider.setProgress(Math.round(tint * 100f));
        glassSlider.setProgressTintList(ColorStateList.valueOf(0xFFFFD60A));
        glassSlider.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams gsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gsLp.topMargin = dp(6);
        glassSlider.setLayoutParams(gsLp);
        glassSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float lvl = progress / 100f;
                settings.setLiquidGlassTint(lvl);
                glassModeLabel.setText(formatGlassLabel(lvl));
                refreshCardTint(lvl);
                if (callbacks != null) callbacks.onLiquidGlassTintChanged(lvl);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        glassGroup.addView(glassSlider);

        LinearLayout endsRow = new LinearLayout(context);
        endsRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] endLabels = {"Ultraclear", "Default", "Tinted"};
        int[] endGravs = {Gravity.START, Gravity.CENTER, Gravity.END};
        for (int i = 0; i < 3; i++) {
            TextView tv = new TextView(context);
            tv.setText(endLabels[i]);
            tv.setTextColor(0x99FFFFFF);
            tv.setTextSize(10.5f);
            tv.setGravity(endGravs[i]);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            endsRow.addView(tv);
        }
        glassGroup.addView(endsRow);
        contentStack.addView(glassGroup);

        // --- Group B: Pengambilan Gambar (Timer, Rasio Aspek, Volume Shutter) ---
        addSectionTitle(contentStack, "PENGAMBILAN GAMBAR");
        LinearLayout capGroup = createGroupCard(d, tint);

        // Timer segmented selector
        addInlineLabel(capGroup, "Timer Foto");
        LinearLayout timerRow = new LinearLayout(context);
        timerRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] timerVals = {0, 3, 5, 10};
        String[] timerNames = {"OFF", "3s", "5s", "10s"};
        for (int i = 0; i < 4; i++) {
            final int sec = timerVals[i];
            TextView b = makeUniformSegBtn(timerNames[i]);
            b.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setPhotoTimerSeconds(sec);
                updateTimerHighlights();
                if (callbacks != null) callbacks.onTimerChanged(sec);
            });
            timerBtns[i] = b;
            timerRow.addView(b);
        }
        capGroup.addView(timerRow);
        addDivider(capGroup);

        // Photo Aspect Ratio segmented selector
        addInlineLabel(capGroup, "Rasio Aspek Foto");
        LinearLayout aspectRow = new LinearLayout(context);
        aspectRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] aspectVals = {AppSettings.ASPECT_4_3, AppSettings.ASPECT_16_9, AppSettings.ASPECT_1_1};
        String[] aspectNames = {"4:3", "16:9", "1:1"};
        for (int i = 0; i < 3; i++) {
            final int asp = aspectVals[i];
            TextView b = makeUniformSegBtn(aspectNames[i]);
            b.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setPhotoAspectRatio(asp);
                updateAspectHighlights();
                if (callbacks != null) callbacks.onAspectRatioChanged(asp);
            });
            aspectBtns[i] = b;
            aspectRow.addView(b);
        }
        capGroup.addView(aspectRow);
        addDivider(capGroup);

        addSwitchRow(capGroup, "Foto / Rekam dengan Tombol Volume",
                "Tekan Volume Atas atau Bawah sebagai tombol shutter",
                settings.isVolumeShutterEnabled(),
                checked -> settings.setVolumeShutterEnabled(checked), true);

        addSwitchRow(capGroup, "Mirror Foto Kamera Depan",
                "Hasil selfie dibalik seperti pratinjau (cermin)",
                settings.isMirrorFrontPhotoEnabled(),
                checked -> {
                    settings.setMirrorFrontPhotoEnabled(checked);
                    callbacks.onMirrorFrontToggled(checked);
                }, true);

        addSwitchRow(capGroup, "Detail+ (multi-frame)",
                "Gabungkan beberapa jepretan jadi satu foto: lebih detail, noise turun. Butuh beberapa detik",
                settings.isMultiFrameEnabled(),
                checked -> settings.setMultiFrameEnabled(checked), true);
        addSwitchRow(capGroup, "Scan QR & Barcode",
                "Di mode Photo, kode yang terlihat langsung dikenali. Diproses di HP, tanpa internet",
                settings.isCodeScanEnabled(),
                checked -> settings.setCodeScanEnabled(checked), true);
        addSwitchRow(capGroup, "Finishing AI (bokeh)",
                "Proses ulang foto Portrait & video Cinematic setelah diambil. Lebih rapi, butuh waktu",
                settings.isFinishingEnabled(),
                checked -> settings.setFinishingEnabled(checked), true);

        addSwitchRow(capGroup, "Ingat Mode Terakhir",
                "Buka aplikasi langsung di mode kamera sebelum ditutup",
                settings.isRememberLastModeEnabled(),
                checked -> settings.setRememberLastModeEnabled(checked), false);
        contentStack.addView(capGroup);

        // --- Group C: Video & Lens Pipeline ---
        addSectionTitle(contentStack, "VIDEO & LENSA");
        LinearLayout vidGroup = createGroupCard(d, tint);
        addSwitchRow(vidGroup, "Auto-Switch 0.6x ↔ 1x saat rekam",
                "Transisi halus antar lensa dalam 1 file MP4 (OFF = kunci 1 lensa)",
                settings.isAutoSwitchLensWhileRecording(),
                checked -> settings.setAutoSwitchLensWhileRecording(checked), true);
        addSwitchRow(vidGroup, "Dual-Lens Instan (0.6x ↔ 1x)",
                "Nyalakan Utama & Ultrawide bersamaan agar pindah lensa tanpa jeda (fallback otomatis jika ditolak HAL)",
                settings.isDualLensSmoothEnabled(),
                checked -> {
                    settings.setDualLensSmoothEnabled(checked);
                    if (callbacks != null) callbacks.onDualLensToggled(checked);
                }, true);
        addSwitchRow(vidGroup, "Switch Kamera Depan saat Rekam",
                "Tetap tampilkan tombol putar kamera di mode Video agar bisa pindah Depan ↔ Belakang dalam 1 MP4",
                settings.isFlipCameraWhileRecordingEnabled(),
                checked -> settings.setFlipCameraWhileRecordingEnabled(checked), true);
        if (dualCamSupported) {
            addSwitchRow(vidGroup, "Dual Cam Video (Depan + Belakang)",
                    "Rekam kamera belakang & depan bersamaan khusus di mode Video (1080p 24/30fps, lensa belakang tetap bisa zoom 0.6x–8x)",
                    settings.isDualCamEnabled(),
                    checked -> {
                        settings.setDualCamEnabled(checked);
                        if (callbacks != null) callbacks.onDualCamToggled(checked);
                    }, false);
            addInlineLabel(vidGroup, "Layout Dual Cam");
            LinearLayout dualLayoutRow = new LinearLayout(context);
            dualLayoutRow.setOrientation(LinearLayout.HORIZONTAL);
            int[] dualVals = {AppSettings.DUAL_CAM_PIP, AppSettings.DUAL_CAM_SPLIT};
            String[] dualNames = {"Bubble (PiP)", "Atas-Bawah"};
            for (int i = 0; i < 2; i++) {
                final int layout = dualVals[i];
                TextView b = makeUniformSegBtn(dualNames[i]);
                b.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    settings.setDualCamLayout(layout);
                    updateDualCamLayoutHighlights();
                    if (callbacks != null) callbacks.onDualCamLayoutChanged(layout);
                });
                dualCamLayoutBtns[i] = b;
                dualLayoutRow.addView(b);
            }
            vidGroup.addView(dualLayoutRow);
            addDivider(vidGroup);
        }
        addSwitchRow(vidGroup, "HDR & Penyeimbang Cahaya",
                "Lindungi area terang (jendela/langit) agar tidak putih jebol, angkat bayangan halus & samakan WB 0.6x ↔ 1x",
                settings.isHdrBalanceEnabled(),
                checked -> {
                    settings.setHdrBalanceEnabled(checked);
                    if (callbacks != null) callbacks.onHdrBalanceToggled(checked);
                }, true);
        addSwitchRow(vidGroup, "Codec Video HEVC (H.265)",
                "File lebih hemat ruang (OFF = H.264 paling kompatibel)",
                settings.getVideoCodec() == AppSettings.CODEC_HEVC,
                checked -> settings.setVideoCodec(checked ? AppSettings.CODEC_HEVC : AppSettings.CODEC_H264), false);
        contentStack.addView(vidGroup);

        // --- Group D: Composition & Focus ---
        addSectionTitle(contentStack, "KOMPOSISI & FOKUS");
        LinearLayout compGroup = createGroupCard(d, tint);
        addSwitchRow(compGroup, "Grid 3×3",
                "Garis komposisi Rule of Thirds di viewfinder",
                settings.isGridEnabled(),
                checked -> {
                    settings.setGridEnabled(checked);
                    if (callbacks != null) callbacks.onGridToggled(checked);
                }, true);
        addSwitchRow(compGroup, "Horizon Leveler (Waterpass)",
                "Indikator kemiringan horizontal di tengah layar",
                settings.isLevelerEnabled(),
                checked -> {
                    settings.setLevelerEnabled(checked);
                    if (callbacks != null) callbacks.onLevelerToggled(checked);
                }, true);
        addSwitchRow(compGroup, "Focus Peaking (PRO MF)",
                "Sorot hijau area tajam saat atur Manual Focus",
                settings.isFocusPeakingEnabled(),
                checked -> settings.setFocusPeakingEnabled(checked), false);
        contentStack.addView(compGroup);

        // --- Group E: Photo & Ginkgo Watermark ---
        addSectionTitle(contentStack, "FOTO & WATERMARK GINKGO");
        LinearLayout photoGroup = createGroupCard(d, tint);
        addSwitchRow(photoGroup, "Watermark Frame Ginkgo Optics",
                "Bingkai putih + logo daun Ginkgo + metadata EXIF",
                settings.isLeicaWatermarkEnabled(),
                checked -> {
                    settings.setLeicaWatermarkEnabled(checked);
                    if (callbacks != null) callbacks.onWatermarkToggled(checked);
                }, true);

        addInlineLabel(photoGroup, "Style Watermark");
        LinearLayout styleRow = new LinearLayout(context);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        for (WatermarkStyle style : WatermarkStyle.values()) {
            TextView b = makeUniformSegBtn(style.label());
            b.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setWatermarkStyle(style);
                updateStyleHighlights();
            });
            styleBtns[style.ordinal()] = b;
            styleRow.addView(b);
        }
        photoGroup.addView(styleRow);
        addDivider(photoGroup);

        addInlineLabel(photoGroup, "Watermark Video");
        LinearLayout stampRow = new LinearLayout(context);
        stampRow.setOrientation(LinearLayout.HORIZONTAL);
        for (VideoStamp stamp : VideoStamp.values()) {
            TextView b = makeUniformSegBtn(stamp.label());
            b.setOnClickListener(x -> {
                x.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                settings.setVideoStamp(stamp);
                updateStampHighlights();
            });
            stampBtns[stamp.ordinal()] = b;
            stampRow.addView(b);
        }
        photoGroup.addView(stampRow);
        addDivider(photoGroup);
        addSwitchRow(photoGroup, "Simpan RAW DNG",
                "Simpan file .dng mentah bersamaan dengan JPEG",
                settings.isRawPhotoEnabled(),
                checked -> {
                    settings.setRawPhotoEnabled(checked);
                    if (callbacks != null) callbacks.onRawPhotoToggled(checked);
                }, highResMegapixels > 0);
        if (highResMegapixels > 0) {
            addSwitchRow(photoGroup, "Foto Resolusi Tinggi " + highResMegapixels + "MP",
                    "Gunakan resolusi sensor maksimal yang dibuka HAL",
                    settings.isHighRes48MpEnabled(),
                    checked -> {
                        settings.setHighRes48MpEnabled(checked);
                        if (callbacks != null) callbacks.onHighRes48Toggled(checked);
                    }, false);
        }
        contentStack.addView(photoGroup);

        // --- Group F: Hardware Telemetry & Diagnostics ---
        addSectionTitle(contentStack, "PERANGKAT & DIAGNOSTIK");
        LinearLayout infoGroup = createGroupCard(d, tint);
        TextView hwInfo = new TextView(context);
        hwInfo.setText(lensSummary != null && !lensSummary.isEmpty()
                ? lensSummary
                : "Camera2 + OpenGL ES 2.0");
        hwInfo.setTextColor(0xCCFFFFFF);
        hwInfo.setTextSize(11.5f);
        hwInfo.setLineSpacing(dp(3), 1f);
        infoGroup.addView(hwInfo);

        TextView reportBtn = new TextView(context);
        reportBtn.setText("Cek Kamera HP Ini");
        reportBtn.setTextColor(0xFFFFD60A);
        reportBtn.setTextSize(12f);
        reportBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        reportBtn.setGravity(Gravity.CENTER);
        reportBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        reportBtn.setBackground(LiquidGlassDrawable.pill(d, false, false, tint));
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rbLp.topMargin = dp(10);
        reportBtn.setLayoutParams(rbLp);
        reportBtn.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onCameraReportRequested();
        });
        infoGroup.addView(reportBtn);

        updateBtnContainer = new FrameLayout(context);
        updateBtnContainer.setBackground(LiquidGlassDrawable.pill(d, false, false, tint));
        updateBtnContainer.setClipToOutline(true);
        LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ubLp.topMargin = dp(8);
        updateBtnContainer.setLayoutParams(ubLp);

        updateProgressFill = new View(context);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setColor(0x55FFD60A);
        fillBg.setCornerRadius(dp(20));
        updateProgressFill.setBackground(fillBg);
        updateProgressFill.setVisibility(View.GONE);
        updateBtnContainer.addView(updateProgressFill, new FrameLayout.LayoutParams(
                0, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START));

        updateBtn = new TextView(context);
        updateBtn.setText("Cek Update (GitHub)");
        updateBtn.setTextColor(Color.WHITE);
        updateBtn.setTextSize(12f);
        updateBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        updateBtn.setGravity(Gravity.CENTER);
        updateBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        updateBtnContainer.addView(updateBtn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        updateBtnContainer.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onCheckUpdateRequested();
        });
        updateBtnContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> applyUpdateProgressWidth());
        infoGroup.addView(updateBtnContainer);

        updateHintText = new TextView(context);
        updateHintText.setTextColor(0xAAFFFFFF);
        updateHintText.setTextSize(10.5f);
        updateHintText.setGravity(Gravity.CENTER);
        updateHintText.setVisibility(View.GONE);
        LinearLayout.LayoutParams uhLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uhLp.topMargin = dp(4);
        infoGroup.addView(updateHintText, uhLp);

        if (hasCrashLog) {
            crashBtn = new TextView(context);
            crashBtn.setText("Lihat Last Crash Log");
            crashBtn.setTextColor(0xFFFF6961);
            crashBtn.setTextSize(12f);
            crashBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            crashBtn.setGravity(Gravity.CENTER);
            crashBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
            crashBtn.setBackground(LiquidGlassDrawable.pill(d, false, false, tint));
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cbLp.topMargin = dp(10);
            crashBtn.setLayoutParams(cbLp);
            crashBtn.setOnClickListener(v -> {
                if (callbacks != null) callbacks.onCrashLogRequested();
            });
            infoGroup.addView(crashBtn);
        }
        contentStack.addView(infoGroup);

        scroll.addView(contentStack);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        sheetCard.addView(scroll, scLp);

        // Clean full-height framed glass card with balanced top & bottom safe margins
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        cardLp.setMargins(dp(14), dp(48), dp(14), dp(24));
        addView(sheetCard, cardLp);

        updateTimerHighlights();
        updateAspectHighlights();
        updateDualCamLayoutHighlights();
        updateStyleHighlights();
        updateStampHighlights();
    }

    public View getGlassCardView() {
        return sheetCard;
    }

    public void showAnimated(Runnable onFrameSync) {
        setVisibility(View.VISIBLE);
        setAlpha(0f);
        sheetCard.setTranslationY(dp(28));
        animate().alpha(1f).setDuration(190).start();
        sheetCard.animate()
                .translationY(0f)
                .setDuration(220)
                .setUpdateListener(a -> {
                    if (onFrameSync != null) onFrameSync.run();
                })
                .withEndAction(() -> {
                    if (onFrameSync != null) onFrameSync.run();
                })
                .start();
    }

    public void dismiss() {
        if (getVisibility() != View.VISIBLE) return;
        animate().alpha(0f).setDuration(150).withEndAction(() -> {
            setVisibility(View.GONE);
            if (callbacks != null) callbacks.onDismissed();
        }).start();
        sheetCard.animate().translationY(dp(24)).setDuration(150).start();
    }

    private void updateTimerHighlights() {
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();
        int cur = settings.getPhotoTimerSeconds();
        int[] vals = {0, 3, 5, 10};
        for (int i = 0; i < timerBtns.length; i++) {
            boolean active = (vals[i] == cur);
            timerBtns[i].setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
            timerBtns[i].setBackground(LiquidGlassDrawable.pill(d, active, active, tint));
        }
    }

    private void updateAspectHighlights() {
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();
        int cur = settings.getPhotoAspectRatio();
        int[] vals = {AppSettings.ASPECT_4_3, AppSettings.ASPECT_16_9, AppSettings.ASPECT_1_1};
        for (int i = 0; i < aspectBtns.length; i++) {
            boolean active = (vals[i] == cur);
            aspectBtns[i].setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
            aspectBtns[i].setBackground(LiquidGlassDrawable.pill(d, active, active, tint));
        }
    }

    private void updateDualCamLayoutHighlights() {
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();
        int cur = settings.getDualCamLayout();
        int[] vals = {AppSettings.DUAL_CAM_PIP, AppSettings.DUAL_CAM_SPLIT};
        for (int i = 0; i < dualCamLayoutBtns.length; i++) {
            if (dualCamLayoutBtns[i] == null) continue;
            boolean active = (vals[i] == cur);
            dualCamLayoutBtns[i].setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
            dualCamLayoutBtns[i].setBackground(LiquidGlassDrawable.pill(d, active, active, tint));
        }
    }

    private void updateStampHighlights() {
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();
        int cur = settings.getVideoStamp().ordinal();
        for (int i = 0; i < stampBtns.length; i++) {
            boolean active = (i == cur);
            stampBtns[i].setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
            stampBtns[i].setBackground(LiquidGlassDrawable.pill(d, active, active, tint));
        }
    }

    private void updateStyleHighlights() {
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();
        int cur = settings.getWatermarkStyle().ordinal();
        for (int i = 0; i < styleBtns.length; i++) {
            boolean active = (i == cur);
            styleBtns[i].setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
            styleBtns[i].setBackground(LiquidGlassDrawable.pill(d, active, active, tint));
        }
    }

    private TextView makeUniformSegBtn(String label) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        lp.setMargins(dp(3), dp(4), dp(3), dp(2));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void refreshCardTint(float tint) {
        float d = getResources().getDisplayMetrics().density;
        for (LinearLayout card : groupCards) {
            card.setBackground(LiquidGlassDrawable.sheetGroup(d, 18f, tint));
        }
        updateTimerHighlights();
        updateAspectHighlights();
        updateDualCamLayoutHighlights();
        updateStyleHighlights();
        updateStampHighlights();
    }

    private LinearLayout createGroupCard(float density, float tint) {
        LinearLayout group = new LinearLayout(getContext());
        group.setOrientation(LinearLayout.VERTICAL);
        group.setPadding(dp(14), dp(10), dp(14), dp(10));
        group.setBackground(LiquidGlassDrawable.sheetGroup(density, 18f, tint));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        group.setLayoutParams(lp);
        groupCards.add(group);
        return group;
    }

    private void addSectionTitle(LinearLayout parent, String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextColor(0x99FFFFFF);
        tv.setTextSize(10.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setLetterSpacing(0.08f);
        tv.setPadding(dp(8), dp(2), dp(8), dp(6));
        parent.addView(tv);
    }

    private void addInlineLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setPadding(dp(2), dp(2), dp(2), dp(4));
        parent.addView(tv);
    }

    private void addDivider(LinearLayout parent) {
        View div = new View(getContext());
        div.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f)));
        dLp.topMargin = dp(8);
        dLp.bottomMargin = dp(8);
        parent.addView(div, dLp);
    }

    private void addSwitchRow(LinearLayout parent, String title, String subtitle,
                              boolean initial, Consumer<Boolean> onToggle, boolean withDivider) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));

        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tLp.rightMargin = dp(10);
        texts.setLayoutParams(tLp);

        TextView t1 = new TextView(getContext());
        t1.setText(title);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(13.5f);
        t1.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        texts.addView(t1);

        TextView t2 = new TextView(getContext());
        t2.setText(subtitle);
        t2.setTextColor(0xA6FFFFFF);
        t2.setTextSize(11f);
        t2.setPadding(0, dp(2), 0, 0);
        texts.addView(t2);

        Switch sw = new Switch(getContext());
        sw.setChecked(initial);
        sw.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        sw.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0xFF34C759, 0x44FFFFFF}
        ));
        sw.setOnCheckedChangeListener((b, isChecked) -> {
            b.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            onToggle.accept(isChecked);
        });

        row.addView(texts);
        row.addView(sw);
        parent.addView(row);

        if (withDivider) {
            addDivider(parent);
        }
    }

    /** Updates the inline update button label, progress fill (0..100 or <0 hidden), and subtitle hint. */
    public void setUpdateState(String label, int textColor, int progressPercent, String hint, boolean clickable) {
        if (updateBtn == null || updateBtnContainer == null) return;
        updateBtn.setText(label != null ? label : "Cek Update (GitHub)");
        updateBtn.setTextColor(textColor);
        updateBtnContainer.setClickable(clickable);
        updateBtnContainer.setAlpha(clickable || progressPercent >= 0 ? 1.0f : 0.72f);
        updateProgressPct = progressPercent;
        applyUpdateProgressWidth();
        if (updateHintText != null) {
            if (hint != null && !hint.isEmpty()) {
                updateHintText.setText(hint);
                updateHintText.setVisibility(View.VISIBLE);
            } else {
                updateHintText.setVisibility(View.GONE);
            }
        }
    }

    private void applyUpdateProgressWidth() {
        if (updateProgressFill == null || updateBtnContainer == null) return;
        if (updateProgressPct < 0) {
            updateProgressFill.setVisibility(View.GONE);
            return;
        }
        int totalW = updateBtnContainer.getWidth();
        if (totalW <= 0) return;
        int clamped = Math.max(0, Math.min(100, updateProgressPct));
        int targetW = Math.round(totalW * (clamped / 100f));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) updateProgressFill.getLayoutParams();
        if (lp.width != targetW) {
            lp.width = targetW;
            updateProgressFill.setLayoutParams(lp);
        }
        updateProgressFill.setVisibility(clamped > 0 ? View.VISIBLE : View.GONE);
    }

    private static String formatGlassLabel(float level) {
        if (level < 0.25f) return "Ultraclear";
        if (level > 0.75f) return "Tinted";
        return "Default";
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
