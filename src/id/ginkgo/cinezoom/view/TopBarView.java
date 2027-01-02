package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

import id.ginkgo.cinezoom.R;
import id.ginkgo.cinezoom.model.AppSettings;

/** Format pill, recording timer, the round top buttons, status badges and the aperture drawer. */
public final class TopBarView extends LinearLayout {
    private final ScreenActions actions;
    private final AppSettings settings;
    TextView formatPill, btnDualLayout, badgeDualRecLayout, btnLut, aperturePillText, apertureDrawerLabel;
    TextView rackFocusBadge, bokehHintBadge, badgeRecTimer, badgeAeAfLock, badgeLiveCapturing;
    /** Progress of the finishing pass, styled like the subject hint. */
    TextView progressBadge;
    /** Which of the two shots comes next; tapping starts over. */
    TextView doubleBadge;
    LinearLayout topRightRow, aperturePill, apertureDrawer;
    QuickSettingsPopover quickPopover;
    ImageView btnLivePhoto, btnFlash, btnSettings;
    private SeekBar apertureSeekBar;

    public TopBarView(Context context, AppSettings settings, ScreenActions actions) {
        super(context);
        this.settings = settings;
        this.actions = actions;
        setOrientation(LinearLayout.VERTICAL);
        setPadding(Ui.dp(context, 16), Ui.dp(context, 34), Ui.dp(context, 16), Ui.dp(context, 6));

        FrameLayout topBar = new FrameLayout(context);
        topBar.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 40)));

        // Top-Left: Sleek Liquid Glass Format Pill ("4K · 30" / "12MP · 4:3" / "SLO-MO · 2x")
        formatPill = new TextView(context);
        formatPill.setText("1080p · 30");
        formatPill.setTextColor(Color.WHITE);
        formatPill.setTextSize(12.5f);
        formatPill.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        formatPill.setGravity(Gravity.CENTER);
        formatPill.setPadding(Ui.dp(context, 14), Ui.dp(context, 8), Ui.dp(context, 14), Ui.dp(context, 8));
        formatPill.setBackgroundColor(Color.TRANSPARENT);
        topBar.addView(formatPill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 36), Gravity.START | Gravity.CENTER_VERTICAL));

        // Top-Left (Recording in Dual Cam only): Live Bubble <-> Split toggle pill replacing hidden formatPill
        badgeDualRecLayout = new TextView(context);
        badgeDualRecLayout.setText("PiP");
        badgeDualRecLayout.setTextColor(0xFFFFD60A);
        badgeDualRecLayout.setTextSize(11.5f);
        badgeDualRecLayout.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeDualRecLayout.setGravity(Gravity.CENTER);
        badgeDualRecLayout.setSingleLine(true);
        badgeDualRecLayout.setMinWidth(Ui.dp(context, 52));
        badgeDualRecLayout.setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0);
        badgeDualRecLayout.setBackgroundColor(Color.TRANSPARENT);
        badgeDualRecLayout.setVisibility(View.GONE);
        badgeDualRecLayout.setOnClickListener(v -> tick(v, actions::onDualCamLayoutToggle));
        topBar.addView(badgeDualRecLayout, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 34), Gravity.START | Gravity.CENTER_VERTICAL));

        // Top-Center: Dedicated REC / SLO-MO / LAPSE timer pill (flanking pills hide while recording -> zero overlap!)
        badgeRecTimer = new TextView(context);
        badgeRecTimer.setText("REC  00:00");
        badgeRecTimer.setTextColor(Color.WHITE);
        badgeRecTimer.setTextSize(12.5f);
        badgeRecTimer.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeRecTimer.setPadding(Ui.dp(context, 16), Ui.dp(context, 6), Ui.dp(context, 16), Ui.dp(context, 6));
        badgeRecTimer.setGravity(Gravity.CENTER);
        GradientDrawable recBg = new GradientDrawable();
        recBg.setColor(0xEBFF3B30);
        recBg.setCornerRadius(Ui.dp(context, 18));
        badgeRecTimer.setBackground(recBg);
        badgeRecTimer.setVisibility(View.GONE);
        topBar.addView(badgeRecTimer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 34), Gravity.CENTER));

        // Top-Right: Individual Uniform Circular Liquid Glass Icon Buttons (matching iOS 27 mockup!)
        topRightRow = new LinearLayout(context);
        topRightRow.setOrientation(LinearLayout.HORIZONTAL);
        topRightRow.setGravity(Gravity.CENTER_VERTICAL);

        // Aperture Pill (only visible in CINEMATIC / PORTRAIT modes)
        aperturePill = new LinearLayout(context);
        aperturePill.setOrientation(LinearLayout.HORIZONTAL);
        aperturePill.setGravity(Gravity.CENTER);
        aperturePill.setPadding(Ui.dp(context, 9), Ui.dp(context, 0), Ui.dp(context, 9), Ui.dp(context, 0));
        aperturePill.setBackgroundColor(Color.TRANSPARENT);
        ImageView apIcon = new ImageView(context);
        apIcon.setImageResource(R.drawable.ic_aperture);
        aperturePill.addView(apIcon, new LinearLayout.LayoutParams(Ui.dp(context, 15), Ui.dp(context, 15)));
        aperturePillText = new TextView(context);
        aperturePillText.setText(String.format(Locale.US, " f/%.1f", settings.getCinematicFStop()));
        aperturePillText.setTextColor(0xFFFFD60A);
        aperturePillText.setTextSize(11.5f);
        aperturePillText.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        aperturePill.addView(aperturePillText);
        aperturePill.setVisibility(View.GONE);
        aperturePill.setOnClickListener(v -> tick(v, actions::onApertureToggle));
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 36));
        apLp.rightMargin = Ui.dp(context, 6);
        topRightRow.addView(aperturePill, apLp);

        // Dual Cam Layout Quick Pill (visible ONLY when Dual Cam Video is enabled: toggles Bubble PiP <-> 50/50 Split)
        btnDualLayout = new TextView(context);
        btnDualLayout.setText("PiP");
        btnDualLayout.setTextColor(0xFFFFD60A);
        btnDualLayout.setTextSize(11f);
        btnDualLayout.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        btnDualLayout.setGravity(Gravity.CENTER);
        btnDualLayout.setSingleLine(true);
        btnDualLayout.setMinWidth(Ui.dp(context, 46));
        btnDualLayout.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        btnDualLayout.setBackgroundColor(Color.TRANSPARENT);
        btnDualLayout.setVisibility(View.GONE);
        btnDualLayout.setOnClickListener(v -> tick(v, actions::onDualCamLayoutToggle));
        LinearLayout.LayoutParams dualLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 36));
        dualLp.rightMargin = Ui.dp(context, 6);
        topRightRow.addView(btnDualLayout, dualLp);

        // 3D Cinema LUT Studio Pill Button (36dp height, shows "LUT" or "LUT+" when stacked)
        btnLut = new TextView(context);
        btnLut.setText("LUT");
        btnLut.setTextColor(Color.WHITE);
        btnLut.setTextSize(11f);
        btnLut.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        btnLut.setGravity(Gravity.CENTER);
        btnLut.setSingleLine(true);
        btnLut.setMinWidth(Ui.dp(context, 42));
        btnLut.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        btnLut.setBackgroundColor(Color.TRANSPARENT);
        btnLut.setOnClickListener(v -> tick(v, actions::onLutToggle));
        LinearLayout.LayoutParams lutBtnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(context, 36));
        lutBtnLp.rightMargin = Ui.dp(context, 6);
        topRightRow.addView(btnLut, lutBtnLp);

        // Circular Flash Button (36dp x 36dp)
        btnFlash = new ImageView(context);
        btnFlash.setImageResource(R.drawable.ic_flash_off);
        btnFlash.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnFlash.setPadding(Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8));
        btnFlash.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(Ui.dp(context, 36), Ui.dp(context, 36));
        flLp.rightMargin = Ui.dp(context, 6);
        topRightRow.addView(btnFlash, flLp);

        // Circular Live Photo Toggle Button (36dp x 36dp, placed right between Flash & Settings in Photo modes!)
        btnLivePhoto = new ImageView(context);
        btnLivePhoto.setImageResource(settings.isLivePhotoEnabled()
                ? R.drawable.ic_live_photo_on : R.drawable.ic_live_photo_off);
        btnLivePhoto.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnLivePhoto.setPadding(Ui.dp(context, 7), Ui.dp(context, 7), Ui.dp(context, 7), Ui.dp(context, 7));
        btnLivePhoto.setBackgroundColor(Color.TRANSPARENT);
        btnLivePhoto.setVisibility(View.GONE);
        btnLivePhoto.setOnClickListener(v -> tick(v, actions::onLivePhotoToggle));
        LinearLayout.LayoutParams lpLive = new LinearLayout.LayoutParams(Ui.dp(context, 36), Ui.dp(context, 36));
        lpLive.rightMargin = Ui.dp(context, 6);
        topRightRow.addView(btnLivePhoto, lpLive);

        // Circular Settings Button (36dp x 36dp, gear icon)
        btnSettings = new ImageView(context);
        btnSettings.setImageResource(R.drawable.ic_settings);
        btnSettings.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnSettings.setPadding(Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8));
        btnSettings.setBackgroundColor(Color.TRANSPARENT);
        topRightRow.addView(btnSettings, new LinearLayout.LayoutParams(Ui.dp(context, 36), Ui.dp(context, 36)));

        topBar.addView(topRightRow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL));

        addView(topBar);

        // Clean centered sub-status row below topBar (LIVE Capturing, AE/AF Lock, Rack Focus, or Bokeh Subject Hint)
        LinearLayout subStatusRow = new LinearLayout(context);
        subStatusRow.setOrientation(LinearLayout.HORIZONTAL);
        subStatusRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(context, 6);
        subStatusRow.setLayoutParams(subLp);

        // iPhone-style Golden "LIVE" pill during ~1.1s post-shutter Motion Photo capture tail
        badgeLiveCapturing = new TextView(context);
        badgeLiveCapturing.setText("◉ LIVE");
        badgeLiveCapturing.setTextColor(Color.BLACK);
        badgeLiveCapturing.setTextSize(10.5f);
        badgeLiveCapturing.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeLiveCapturing.setPadding(Ui.dp(context, 11), Ui.dp(context, 4), Ui.dp(context, 11), Ui.dp(context, 4));
        GradientDrawable livePillBg = new GradientDrawable();
        livePillBg.setColor(0xF5FFD60A);
        livePillBg.setCornerRadius(Ui.dp(context, 14));
        badgeLiveCapturing.setBackground(livePillBg);
        badgeLiveCapturing.setVisibility(View.GONE);
        LinearLayout.LayoutParams liveCapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        liveCapLp.rightMargin = Ui.dp(context, 6);
        subStatusRow.addView(badgeLiveCapturing, liveCapLp);

        badgeAeAfLock = new TextView(context);
        badgeAeAfLock.setText("AE/AF LOCK");
        badgeAeAfLock.setTextColor(Color.BLACK);
        badgeAeAfLock.setTextSize(10.5f);
        badgeAeAfLock.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badgeAeAfLock.setPadding(Ui.dp(context, 10), Ui.dp(context, 4), Ui.dp(context, 10), Ui.dp(context, 4));
        GradientDrawable lockBg = new GradientDrawable();
        lockBg.setColor(0xF2FFD60A);
        lockBg.setCornerRadius(Ui.dp(context, 14));
        badgeAeAfLock.setBackground(lockBg);
        badgeAeAfLock.setVisibility(View.GONE);
        badgeAeAfLock.setOnClickListener(v -> actions.onUnlockAeAf());
        LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lockLp.rightMargin = Ui.dp(context, 6);
        subStatusRow.addView(badgeAeAfLock, lockLp);

        rackFocusBadge = new TextView(context);
        rackFocusBadge.setText("RACK · Tap Auto");
        rackFocusBadge.setTextColor(Color.BLACK);
        rackFocusBadge.setTextSize(10.5f);
        rackFocusBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        rackFocusBadge.setPadding(Ui.dp(context, 10), Ui.dp(context, 4), Ui.dp(context, 10), Ui.dp(context, 4));
        GradientDrawable rfBg = new GradientDrawable();
        rfBg.setColor(0xEEFFD60A);
        rfBg.setCornerRadius(Ui.dp(context, 14));
        rackFocusBadge.setBackground(rfBg);
        rackFocusBadge.setVisibility(View.GONE);
        rackFocusBadge.setOnClickListener(v -> actions.onReleaseTapFocus());
        subStatusRow.addView(rackFocusBadge);

        bokehHintBadge = new TextView(context);
        bokehHintBadge.setText("Arahkan ke wajah atau tap subjek");
        bokehHintBadge.setTextColor(0xE6FFFFFF);
        bokehHintBadge.setTextSize(10.5f);
        bokehHintBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        bokehHintBadge.setPadding(Ui.dp(context, 12), Ui.dp(context, 5), Ui.dp(context, 12), Ui.dp(context, 5));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x7814141A);
        hintBg.setCornerRadius(Ui.dp(context, 14));
        bokehHintBadge.setBackground(hintBg);
        bokehHintBadge.setVisibility(View.GONE);
        subStatusRow.addView(bokehHintBadge);

        doubleBadge = new TextView(context);
        doubleBadge.setTextSize(10.5f);
        doubleBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        doubleBadge.setPadding(Ui.dp(context, 12), Ui.dp(context, 5), Ui.dp(context, 12), Ui.dp(context, 5));
        doubleBadge.setVisibility(View.GONE);
        doubleBadge.setOnClickListener(v -> actions.onDoubleExposureReset());
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dbLp.rightMargin = Ui.dp(context, 6);
        subStatusRow.addView(doubleBadge, dbLp);

        progressBadge = new TextView(context);
        progressBadge.setTextColor(0xFFFFD60A);
        progressBadge.setTextSize(10.5f);
        progressBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        progressBadge.setPadding(Ui.dp(context, 12), Ui.dp(context, 5), Ui.dp(context, 12), Ui.dp(context, 5));
        GradientDrawable progressBg = new GradientDrawable();
        progressBg.setColor(0x9014141A);
        progressBg.setCornerRadius(Ui.dp(context, 14));
        progressBadge.setBackground(progressBg);
        progressBadge.setVisibility(View.GONE);
        subStatusRow.addView(progressBadge);

        addView(subStatusRow);

        // Collapsible Liquid Glass f-Stop Aperture Slider (when tapping top f/2.0 pill)
        apertureDrawer = new LinearLayout(context);
        apertureDrawer.setOrientation(LinearLayout.HORIZONTAL);
        apertureDrawer.setGravity(Gravity.CENTER_VERTICAL);
        apertureDrawer.setPadding(Ui.dp(context, 14), Ui.dp(context, 8), Ui.dp(context, 14), Ui.dp(context, 8));
        apertureDrawer.setBackgroundColor(Color.TRANSPARENT);

        TextView depthTitle = new TextView(context);
        depthTitle.setText("DEPTH");
        depthTitle.setTextColor(0xAAFFFFFF);
        depthTitle.setTextSize(10.5f);
        depthTitle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        apertureDrawer.addView(depthTitle);

        apertureSeekBar = new SeekBar(context);
        apertureSeekBar.setMax(33); // f/1.4 .. f/8.0
        int initProg = Math.round((settings.getCinematicFStop() - 1.4f) / 0.2f);
        apertureSeekBar.setProgress(Math.max(0, Math.min(33, initProg)));
        apertureSeekBar.setProgressTintList(ColorStateList.valueOf(0xFFFFD60A));
        apertureSeekBar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams asbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        asbLp.leftMargin = Ui.dp(context, 8);
        asbLp.rightMargin = Ui.dp(context, 8);
        apertureSeekBar.setLayoutParams(asbLp);
        apertureSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                float fStop = 1.4f + progress * 0.2f;
                showFStop(fStop);
                actions.onApertureChanged(fStop);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        apertureDrawer.addView(apertureSeekBar);

        apertureDrawerLabel = new TextView(context);
        apertureDrawerLabel.setText(String.format(Locale.US, "f/%.1f", settings.getCinematicFStop()));
        apertureDrawerLabel.setTextColor(0xFFFFD60A);
        apertureDrawerLabel.setTextSize(12.5f);
        apertureDrawerLabel.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        apertureDrawer.addView(apertureDrawerLabel);

        apertureDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        adLp.topMargin = Ui.dp(context, 10);
        addView(apertureDrawer, adLp);

        // Floating Liquid Glass Quick Format Popover (toggled by tapping top-left format pill in Video/Cinematic)
        quickPopover = new QuickSettingsPopover(context, actions);
        quickPopover.setVisibility(View.GONE);
        LinearLayout.LayoutParams popLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        popLp.topMargin = Ui.dp(context, 10);
        addView(quickPopover, popLp);

        formatPill.setOnClickListener(v -> tick(v, actions::onFormatPill));
        btnFlash.setOnClickListener(v -> tick(v, actions::onFlashCycle));
        btnSettings.setOnClickListener(v -> tick(v, actions::onSettings));
    }

    private static void tick(View v, Runnable action) {
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        action.run();
    }

    private void showFStop(float fStop) {
        String text = String.format(Locale.US, "f/%.1f", fStop);
        aperturePillText.setText(" " + text);
        apertureDrawerLabel.setText(text);
    }

    /** Reflects an aperture chosen somewhere else (the ruler in the controls popover). */
    public void setFStop(float fStop) {
        showFStop(fStop);
        apertureSeekBar.setProgress(Math.max(0, Math.min(33, Math.round((fStop - 1.4f) / 0.2f))));
    }
}
