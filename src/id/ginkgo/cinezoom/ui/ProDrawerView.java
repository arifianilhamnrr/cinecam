package id.ginkgo.cinezoom.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

import id.ginkgo.cinezoom.model.CameraProfile;

/**
 * Collapsible Semi-Pro Manual Control Drawer:
 * ISO | Shutter Speed | White Balance (Kelvin) | Manual Focus (with Focus Peaking trigger).
 */
public class ProDrawerView extends LinearLayout {

    public interface Listener {
        void onIsoChanged(Integer iso);           // null = AUTO
        void onShutterChanged(Long shutterNs);    // null = AUTO
        void onWbKelvinChanged(Integer kelvin);   // null = AUTO
        void onFocusChanged(Float diopters, boolean adjustingNow); // null = AUTO
    }

    private static final int TAB_ISO = 0;
    private static final int TAB_SHUTTER = 1;
    private static final int TAB_WB = 2;
    private static final int TAB_FOCUS = 3;

    private static final int[] ISO_STEPS = {100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200};
    private static final int[] SHUTTER_DENOMS = {4000, 2000, 1000, 500, 250, 125, 100, 60, 50, 48, 30, 24, 15, 8, 4, 2};

    private final Listener listener;
    private final TextView[] tabViews = new TextView[4];
    private final TextView autoBtn;
    private final SeekBar seekBar;
    private final TextView liveHint;

    private int selectedTab = TAB_ISO;
    private Integer curIso = null;
    private Long curShutterNs = null;
    private Integer curWb = null;
    private Float curFocus = null;

    private int minIso = 100;
    private int maxIso = 3200;
    private float maxFocusDiopters = 10.0f;
    private boolean updatingSeek = false;

    public ProDrawerView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(VERTICAL);
        int pad = dp(10);
        setPadding(pad, dp(8), pad, dp(10));
        setBackgroundColor(Color.TRANSPARENT);

        // Top row: tabs + AUTO reset
        LinearLayout tabRow = new LinearLayout(context);
        tabRow.setOrientation(HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);

        String[] names = {"ISO", "S", "WB", "MF"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView tv = new TextView(context);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(11f);
            tv.setPadding(dp(4), dp(5), dp(4), dp(5));
            LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> selectTab(idx));
            tabViews[i] = tv;
            tabRow.addView(tv);
        }

        autoBtn = new TextView(context);
        autoBtn.setText("AUTO");
        autoBtn.setTextSize(10.5f);
        autoBtn.setTextColor(0xFFFFD60A);
        autoBtn.setGravity(Gravity.CENTER);
        autoBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        autoBtn.setBackground(LiquidGlassDrawable.pill(getResources().getDisplayMetrics().density, false, true));
        autoBtn.setOnClickListener(v -> setCurrentTabAuto());
        tabRow.addView(autoBtn);

        addView(tabRow);

        // Bottom row: SeekBar + value hint
        LinearLayout sliderRow = new LinearLayout(context);
        sliderRow.setOrientation(HORIZONTAL);
        sliderRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams sLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(4);
        sliderRow.setLayoutParams(sLp);

        seekBar = new SeekBar(context);
        LayoutParams sbLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        seekBar.setLayoutParams(sbLp);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser || updatingSeek) return;
                applyProgressForTab(progress, true);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                if (selectedTab == TAB_FOCUS && listener != null) {
                    applyProgressForTab(sb.getProgress(), true);
                }
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                if (selectedTab == TAB_FOCUS && listener != null) {
                    listener.onFocusChanged(curFocus, false);
                }
            }
        });
        sliderRow.addView(seekBar);

        liveHint = new TextView(context);
        liveHint.setTextColor(0xFFFFCC00);
        liveHint.setTextSize(11.5f);
        liveHint.setMinWidth(dp(58));
        liveHint.setGravity(Gravity.END);
        sliderRow.addView(liveHint);

        addView(sliderRow);

        refreshUi();
    }

    public void configureFromProfile(CameraProfile profile) {
        if (profile == null) return;
        minIso = profile.isoRange.getLower();
        maxIso = profile.isoRange.getUpper();
        maxFocusDiopters = profile.minFocusDistance > 0.1f ? profile.minFocusDistance : 10.0f;
        refreshUi();
    }

    public void resetAllToAuto() {
        curIso = null;
        curShutterNs = null;
        curWb = null;
        curFocus = null;
        refreshUi();
    }

    private void selectTab(int idx) {
        selectedTab = idx;
        refreshUi();
    }

    private void setCurrentTabAuto() {
        switch (selectedTab) {
            case TAB_ISO:
                curIso = null;
                if (listener != null) listener.onIsoChanged(null);
                break;
            case TAB_SHUTTER:
                curShutterNs = null;
                if (listener != null) listener.onShutterChanged(null);
                break;
            case TAB_WB:
                curWb = null;
                if (listener != null) listener.onWbKelvinChanged(null);
                break;
            case TAB_FOCUS:
                curFocus = null;
                if (listener != null) listener.onFocusChanged(null, false);
                break;
        }
        refreshUi();
    }

    private void applyProgressForTab(int progress, boolean adjusting) {
        switch (selectedTab) {
            case TAB_ISO: {
                int idx = Math.max(0, Math.min(ISO_STEPS.length - 1, progress));
                int val = Math.max(minIso, Math.min(maxIso, ISO_STEPS[idx]));
                curIso = val;
                if (listener != null) listener.onIsoChanged(val);
                break;
            }
            case TAB_SHUTTER: {
                int idx = Math.max(0, Math.min(SHUTTER_DENOMS.length - 1, progress));
                long ns = 1_000_000_000L / SHUTTER_DENOMS[idx];
                curShutterNs = ns;
                if (listener != null) listener.onShutterChanged(ns);
                break;
            }
            case TAB_WB: {
                int kelvin = 2400 + progress * 100; // 2400K .. 7600K
                curWb = kelvin;
                if (listener != null) listener.onWbKelvinChanged(kelvin);
                break;
            }
            case TAB_FOCUS: {
                // 0 = infinity (0.0 diopters), 100 = closest macro (maxFocusDiopters)
                float d = (progress / 100f) * maxFocusDiopters;
                curFocus = d;
                if (listener != null) listener.onFocusChanged(d, adjusting);
                break;
            }
        }
        refreshLabelsOnly();
    }

    private void refreshUi() {
        updatingSeek = true;
        switch (selectedTab) {
            case TAB_ISO:
                seekBar.setMax(ISO_STEPS.length - 1);
                seekBar.setProgress(curIso != null ? closestIsoIdx(curIso) : 3);
                break;
            case TAB_SHUTTER:
                seekBar.setMax(SHUTTER_DENOMS.length - 1);
                seekBar.setProgress(curShutterNs != null ? closestShutterIdx(curShutterNs) : 7); // 1/60s default
                break;
            case TAB_WB:
                seekBar.setMax(52); // 2400..7600K step 100K
                seekBar.setProgress(curWb != null ? Math.max(0, Math.min(52, (curWb - 2400) / 100)) : 28);
                break;
            case TAB_FOCUS:
                seekBar.setMax(100);
                seekBar.setProgress(curFocus != null ? Math.round((curFocus / Math.max(0.1f, maxFocusDiopters)) * 100f) : 0);
                break;
        }
        updatingSeek = false;
        refreshLabelsOnly();
    }

    private void refreshLabelsOnly() {
        String[] labels = {
                "ISO\n" + (curIso == null ? "AUTO" : curIso),
                "S\n" + (curShutterNs == null ? "AUTO" : formatShutter(curShutterNs)),
                "WB\n" + (curWb == null ? "AUTO" : (curWb + "K")),
                "MF\n" + (curFocus == null ? "AUTO" : formatFocus(curFocus))
        };

        for (int i = 0; i < 4; i++) {
            tabViews[i].setText(labels[i]);
            boolean active = (i == selectedTab);
            tabViews[i].setTextColor(active ? 0xFFFFD60A : 0xE6FFFFFF);
            tabViews[i].setBackground(LiquidGlassDrawable.pill(
                    getResources().getDisplayMetrics().density, active, false));
        }

        switch (selectedTab) {
            case TAB_ISO:
                liveHint.setText(curIso == null ? "AUTO" : "ISO " + curIso);
                break;
            case TAB_SHUTTER:
                liveHint.setText(curShutterNs == null ? "AUTO" : formatShutter(curShutterNs));
                break;
            case TAB_WB:
                liveHint.setText(curWb == null ? "AUTO" : curWb + "K");
                break;
            case TAB_FOCUS:
                liveHint.setText(curFocus == null ? "AUTO" : formatFocus(curFocus));
                break;
        }
    }

    private static int closestIsoIdx(int iso) {
        int best = 0;
        int diff = Integer.MAX_VALUE;
        for (int i = 0; i < ISO_STEPS.length; i++) {
            int d = Math.abs(ISO_STEPS[i] - iso);
            if (d < diff) {
                diff = d;
                best = i;
            }
        }
        return best;
    }

    private static int closestShutterIdx(long ns) {
        int denom = (int) Math.max(1, Math.round(1_000_000_000.0 / Math.max(1L, ns)));
        int best = 0;
        int diff = Integer.MAX_VALUE;
        for (int i = 0; i < SHUTTER_DENOMS.length; i++) {
            int d = Math.abs(SHUTTER_DENOMS[i] - denom);
            if (d < diff) {
                diff = d;
                best = i;
            }
        }
        return best;
    }

    private static String formatShutter(long ns) {
        int denom = (int) Math.max(1, Math.round(1_000_000_000.0 / Math.max(1L, ns)));
        return "1/" + denom + "s";
    }

    private static String formatFocus(float diopters) {
        if (diopters < 0.08f) return "∞";
        float meters = 1.0f / diopters;
        if (meters >= 1.0f) return String.format(Locale.US, "%.1fm", meters);
        return Math.round(meters * 100f) + "cm";
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
