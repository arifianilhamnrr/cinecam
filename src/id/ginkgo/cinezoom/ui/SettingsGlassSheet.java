package id.ginkgo.cinezoom.ui;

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

import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Authentic iOS 27 Liquid Glass Settings Overlay Sheet:
 * - Floats directly over the live camera SurfaceView so GlVideoEngine renders real-time
 *   refractive, frosted, tilt-specular Liquid Glass behind the panel!
 * - Includes the signature iOS 27 Liquid Glass Transparency Slider (Ultraclear <-> Tinted)
 * - Grouped translucent glass cards, live Ginkgo Optics emblem badge, and custom crash log viewer.
 */
public class SettingsGlassSheet extends FrameLayout {

    public interface Callbacks {
        void onLiquidGlassTintChanged(float tintLevel);
        void onGridToggled(boolean enabled);
        void onLevelerToggled(boolean enabled);
        void onWatermarkToggled(boolean enabled);
        void onRawPhotoToggled(boolean enabled);
        void onHighRes48Toggled(boolean enabled);
        void onCrashLogRequested();
        void onDismissed();
    }

    private final AppSettings settings;
    private final Callbacks callbacks;
    private final LinearLayout sheetCard;
    private final List<LinearLayout> groupCards = new ArrayList<>();
    private final TextView glassModeLabel;
    private final LinearLayout contentStack;
    private TextView crashBtn;

    public SettingsGlassSheet(Context context, AppSettings settings, String versionName,
                              String lensSummary, boolean supports48Mp, boolean hasCrashLog,
                              Callbacks callbacks) {
        super(context);
        this.settings = settings;
        this.callbacks = callbacks;
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();

        // Subtle dark scrim behind floating glass sheet; tap outside to close
        setBackgroundColor(0x66000000);
        setClickable(true);
        setOnClickListener(v -> dismiss());

        // Main floating iOS 27 Liquid Glass card (transparent fill — GL shader draws real glass behind!)
        sheetCard = new LinearLayout(context);
        sheetCard.setOrientation(LinearLayout.VERTICAL);
        sheetCard.setPadding(dp(16), dp(10), dp(16), dp(16));
        sheetCard.setBackground(LiquidGlassDrawable.card(d, 28f, tint * 0.45f));
        sheetCard.setClickable(true); // prevent clicks inside card from dismissing

        // 1. iOS Top Grabber Pill
        View grabber = new View(context);
        GradientDrawable grabBg = new GradientDrawable();
        grabBg.setColor(0x55FFFFFF);
        grabBg.setCornerRadius(dp(3));
        grabber.setBackground(grabBg);
        LinearLayout.LayoutParams grabLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        grabLp.gravity = Gravity.CENTER_HORIZONTAL;
        grabLp.bottomMargin = dp(10);
        sheetCard.addView(grabber, grabLp);

        // 2. Header Row: Ginkgo Optics Logo + Title + Version + Circular Glass Done Button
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
                PhotoPostProcessor.drawGinkgoOpticsLogo(canvas, getWidth() * 0.5f, getHeight() * 0.5f, r);
            }
        };
        LinearLayout.LayoutParams embLp = new LinearLayout.LayoutParams(dp(34), dp(34));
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
        subTv.setTextColor(0xB3FFFFFF);
        subTv.setTextSize(11.5f);
        titleCol.addView(subTv);
        header.addView(titleCol);

        TextView closeBtn = new TextView(context);
        closeBtn.setText("Selesai");
        closeBtn.setTextColor(0xFFFFD60A);
        closeBtn.setTextSize(12.5f);
        closeBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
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
        contentStack = new LinearLayout(context);
        contentStack.setOrientation(LinearLayout.VERTICAL);

        // --- Group A: iOS 27 Liquid Glass Appearance (Transparency Slider) ---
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
        TextView leftEnd = new TextView(context);
        leftEnd.setText("Ultraclear");
        leftEnd.setTextColor(0x99FFFFFF);
        leftEnd.setTextSize(10.5f);
        leftEnd.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView midEnd = new TextView(context);
        midEnd.setText("Default");
        midEnd.setTextColor(0x99FFFFFF);
        midEnd.setTextSize(10.5f);
        midEnd.setGravity(Gravity.CENTER);
        midEnd.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView rightEnd = new TextView(context);
        rightEnd.setText("Tinted");
        rightEnd.setTextColor(0x99FFFFFF);
        rightEnd.setTextSize(10.5f);
        rightEnd.setGravity(Gravity.END);
        rightEnd.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        endsRow.addView(leftEnd);
        endsRow.addView(midEnd);
        endsRow.addView(rightEnd);
        glassGroup.addView(endsRow);
        contentStack.addView(glassGroup);

        // --- Group B: Video & Lens Pipeline ---
        addSectionTitle(contentStack, "VIDEO & LENSA");
        LinearLayout vidGroup = createGroupCard(d, tint);
        addSwitchRow(vidGroup, "Auto-Switch 0.6x ↔ 1x saat rekam",
                "Transisi halus antar lensa dalam 1 file MP4 (OFF = kunci 1 lensa)",
                settings.isAutoSwitchLensWhileRecording(),
                checked -> settings.setAutoSwitchLensWhileRecording(checked), true);
        addSwitchRow(vidGroup, "Codec Video HEVC (H.265)",
                "File lebih hemat ruang (OFF = H.264 paling kompatibel)",
                settings.getVideoCodec() == AppSettings.CODEC_HEVC,
                checked -> settings.setVideoCodec(checked ? AppSettings.CODEC_HEVC : AppSettings.CODEC_H264), false);
        contentStack.addView(vidGroup);

        // --- Group C: Composition & Focus ---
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

        // --- Group D: Photo & Ginkgo Watermark ---
        addSectionTitle(contentStack, "FOTO & WATERMARK GINKGO");
        LinearLayout photoGroup = createGroupCard(d, tint);
        addSwitchRow(photoGroup, "Watermark Frame Ginkgo Optics",
                "Bingkai putih klasik + emblem daun Ginkgo + metadata EXIF",
                settings.isLeicaWatermarkEnabled(),
                checked -> {
                    settings.setLeicaWatermarkEnabled(checked);
                    if (callbacks != null) callbacks.onWatermarkToggled(checked);
                }, true);
        addSwitchRow(photoGroup, "Simpan RAW DNG",
                "Simpan file .dng mentah bersamaan dengan JPEG",
                settings.isRawPhotoEnabled(),
                checked -> {
                    settings.setRawPhotoEnabled(checked);
                    if (callbacks != null) callbacks.onRawPhotoToggled(checked);
                }, supports48Mp);
        if (supports48Mp) {
            addSwitchRow(photoGroup, "Foto Resolusi Tinggi 48MP",
                    "Gunakan resolusi sensor maksimal yang dibuka HAL",
                    settings.isHighRes48MpEnabled(),
                    checked -> {
                        settings.setHighRes48MpEnabled(checked);
                        if (callbacks != null) callbacks.onHighRes48Toggled(checked);
                    }, false);
        }
        contentStack.addView(photoGroup);

        // --- Group E: Hardware Telemetry & Diagnostics ---
        addSectionTitle(contentStack, "PERANGKAT & DIAGNOSTIK");
        LinearLayout infoGroup = createGroupCard(d, tint);
        TextView hwInfo = new TextView(context);
        hwInfo.setText(lensSummary != null && !lensSummary.isEmpty()
                ? lensSummary
                : "Redmi Note 8 (ginkgo) · Camera2 + OpenGL ES 2.0");
        hwInfo.setTextColor(0xCCFFFFFF);
        hwInfo.setTextSize(11.5f);
        hwInfo.setLineSpacing(dp(3), 1f);
        infoGroup.addView(hwInfo);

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

        int maxSheetH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.78f);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, maxSheetH, Gravity.BOTTOM);
        cardLp.setMargins(dp(12), dp(36), dp(12), dp(18));
        addView(sheetCard, cardLp);
    }

    public View getGlassCardView() {
        return sheetCard;
    }

    public void showAnimated() {
        setVisibility(View.VISIBLE);
        setAlpha(0f);
        sheetCard.setTranslationY(dp(42));
        animate().alpha(1f).setDuration(200).start();
        sheetCard.animate().translationY(0f).setDuration(240).start();
    }

    public void dismiss() {
        if (getVisibility() != View.VISIBLE) return;
        animate().alpha(0f).setDuration(160).withEndAction(() -> {
            setVisibility(View.GONE);
            if (callbacks != null) callbacks.onDismissed();
        }).start();
        sheetCard.animate().translationY(dp(36)).setDuration(160).start();
    }

    private void refreshCardTint(float tint) {
        float d = getResources().getDisplayMetrics().density;
        sheetCard.setBackground(LiquidGlassDrawable.card(d, 28f, tint * 0.45f));
        for (LinearLayout card : groupCards) {
            card.setBackground(LiquidGlassDrawable.sheetGroup(d, 18f, tint));
        }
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

    private void addSwitchRow(LinearLayout parent, String title, String subtitle,
                              boolean initial, Consumer<Boolean> onToggle, boolean addDivider) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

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

        if (addDivider) {
            View div = new View(getContext());
            div.setBackgroundColor(0x22FFFFFF);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f)));
            dLp.topMargin = dp(4);
            dLp.bottomMargin = dp(4);
            parent.addView(div, dLp);
        }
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
