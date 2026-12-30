package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

import id.ginkgo.cinezoom.model.CameraProfile;

/**
 * Collapsible Professional Manual Control Drawer:
 * ISO | Shutter Speed | White Balance (Kelvin) | Manual Focus (with Focus Peaking trigger)
 * powered by a Cinema-Grade Tick-Grid Ruler Dial (ProRulerSliderView).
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
    private static final int[] WB_KELVINS = {
            2400, 2600, 2800, 3000, 3200, 3400, 3600, 3800, 4000, 4200, 4400, 4600, 4800,
            5000, 5200, 5400, 5600, 5800, 6000, 6200, 6400, 6600, 6800, 7000, 7200, 7600
    };
    private static final int FOCUS_STEPS = 25; // 0 = infinity .. 24 = closest macro

    private final Listener listener;
    private final TextView[] tabViews = new TextView[4];
    private final TextView autoBtn;
    private final ProRulerSliderView rulerSlider;
    private final TextView liveHint;

    private int selectedTab = TAB_ISO;
    private Integer curIso = null;
    private Long curShutterNs = null;
    private Integer curWb = null;
    private Float curFocus = null;

    private int minIso = 100;
    private int maxIso = 3200;
    private float maxFocusDiopters = 10.0f;

    public ProDrawerView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(VERTICAL);
        int pad = dp(10);
        setPadding(pad, dp(8), pad, dp(8));
        setBackgroundColor(Color.TRANSPARENT);

        // Top row: 4 Pro tabs + AUTO reset — ALL 5 buttons identical uniform size (42dp height, equal width)
        LinearLayout tabRow = new LinearLayout(context);
        tabRow.setOrientation(HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);

        int btnH = dp(42);
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView tv = new TextView(context);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(10.5f);
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            tv.setPadding(dp(4), dp(4), dp(4), dp(4));
            LayoutParams lp = new LayoutParams(0, btnH, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> selectTab(idx));
            tabViews[i] = tv;
            tabRow.addView(tv);
        }

        autoBtn = new TextView(context);
        autoBtn.setText("RESET\nAUTO");
        autoBtn.setTextSize(10.5f);
        autoBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        autoBtn.setTextColor(0xFFFFD60A);
        autoBtn.setGravity(Gravity.CENTER);
        autoBtn.setPadding(dp(4), dp(4), dp(4), dp(4));
        autoBtn.setBackground(LiquidGlassDrawable.pill(getResources().getDisplayMetrics().density, false, true));
        autoBtn.setOnClickListener(v -> setCurrentTabAuto());
        LayoutParams autoLp = new LayoutParams(0, btnH, 1f);
        autoLp.setMargins(dp(2), 0, dp(2), 0);
        tabRow.addView(autoBtn, autoLp);

        addView(tabRow);

        // Live active readout header centered above the tick-grid ruler
        liveHint = new TextView(context);
        liveHint.setTextColor(0xFFFFD60A);
        liveHint.setTextSize(12f);
        liveHint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        liveHint.setGravity(Gravity.CENTER);
        LayoutParams lhLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lhLp.topMargin = dp(6);
        addView(liveHint, lhLp);

        // Professional Camera Tick-Grid Ruler Dial (replaces plain SeekBar!)
        rulerSlider = new ProRulerSliderView(context);
        rulerSlider.setListener(new ProRulerSliderView.Listener() {
            @Override
            public void onValueChanged(int index, boolean fromUser) {
                if (!fromUser) return;
                applyProgressForTab(index, true);
            }

            @Override
            public void onInteractionChanged(boolean dragging) {
                if (selectedTab == TAB_FOCUS && listener != null) {
                    if (dragging) {
                        applyProgressForTab(rulerSlider.getSelectedIndex(), true);
                    } else {
                        listener.onFocusChanged(curFocus, false);
                    }
                }
            }
        });
        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(2);
        addView(rulerSlider, rLp);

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

    private void applyProgressForTab(int index, boolean adjusting) {
        switch (selectedTab) {
            case TAB_ISO: {
                int idx = Math.max(0, Math.min(ISO_STEPS.length - 1, index));
                int val = Math.max(minIso, Math.min(maxIso, ISO_STEPS[idx]));
                curIso = val;
                if (listener != null) listener.onIsoChanged(val);
                break;
            }
            case TAB_SHUTTER: {
                int idx = Math.max(0, Math.min(SHUTTER_DENOMS.length - 1, index));
                long ns = 1_000_000_000L / SHUTTER_DENOMS[idx];
                curShutterNs = ns;
                if (listener != null) listener.onShutterChanged(ns);
                break;
            }
            case TAB_WB: {
                int idx = Math.max(0, Math.min(WB_KELVINS.length - 1, index));
                int kelvin = WB_KELVINS[idx];
                curWb = kelvin;
                if (listener != null) listener.onWbKelvinChanged(kelvin);
                break;
            }
            case TAB_FOCUS: {
                int idx = Math.max(0, Math.min(FOCUS_STEPS - 1, index));
                float d = (idx / (float) (FOCUS_STEPS - 1)) * maxFocusDiopters;
                curFocus = d;
                if (listener != null) listener.onFocusChanged(d, adjusting);
                break;
            }
        }
        refreshLabelsOnly();
    }

    private void refreshUi() {
        switch (selectedTab) {
            case TAB_ISO: {
                String[] lbls = new String[ISO_STEPS.length];
                for (int i = 0; i < ISO_STEPS.length; i++) lbls[i] = String.valueOf(ISO_STEPS[i]);
                rulerSlider.configure(lbls, 2, 3, curIso != null ? closestIsoIdx(curIso) : 3);
                break;
            }
            case TAB_SHUTTER: {
                String[] lbls = new String[SHUTTER_DENOMS.length];
                for (int i = 0; i < SHUTTER_DENOMS.length; i++) lbls[i] = "1/" + SHUTTER_DENOMS[i];
                rulerSlider.configure(lbls, 2, 3, curShutterNs != null ? closestShutterIdx(curShutterNs) : 7);
                break;
            }
            case TAB_WB: {
                String[] lbls = new String[WB_KELVINS.length];
                for (int i = 0; i < WB_KELVINS.length; i++) lbls[i] = WB_KELVINS[i] + "K";
                rulerSlider.configure(lbls, 3, 2, curWb != null ? closestWbIdx(curWb) : 14);
                break;
            }
            case TAB_FOCUS: {
                String[] lbls = new String[FOCUS_STEPS];
                for (int i = 0; i < FOCUS_STEPS; i++) {
                    float d = (i / (float) (FOCUS_STEPS - 1)) * maxFocusDiopters;
                    lbls[i] = formatFocus(d);
                }
                int init = curFocus != null ? Math.round((curFocus / Math.max(0.1f, maxFocusDiopters)) * (FOCUS_STEPS - 1)) : 0;
                rulerSlider.configure(lbls, 4, 2, init);
                break;
            }
        }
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
                liveHint.setText(curIso == null ? "ISO · AUTO" : "ISO " + curIso);
                break;
            case TAB_SHUTTER:
                liveHint.setText(curShutterNs == null ? "SHUTTER · AUTO" : "SHUTTER  " + formatShutter(curShutterNs));
                break;
            case TAB_WB:
                liveHint.setText(curWb == null ? "WB · AUTO" : "WB  " + curWb + "K");
                break;
            case TAB_FOCUS:
                liveHint.setText(curFocus == null ? "FOCUS · AUTO" : "FOCUS  " + formatFocus(curFocus));
                break;
        }
    }

    private static int closestWbIdx(int kelvin) {
        int best = 0;
        int diff = Integer.MAX_VALUE;
        for (int i = 0; i < WB_KELVINS.length; i++) {
            int d = Math.abs(WB_KELVINS[i] - kelvin);
            if (d < diff) {
                diff = d;
                best = i;
            }
        }
        return best;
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
