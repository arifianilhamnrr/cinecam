package id.ginkgo.cinezoom.view;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import id.ginkgo.cinezoom.lut.LutManager;

/**
 * Floating iOS 27 Liquid Glass 3D Cinema LUT Studio Drawer:
 * - Dual LUT Stacking (LUT 1 + LUT 2) with independent 0%..100% intensity via ProRulerSliderView
 * - Built-in Cinema Presets + Unlimited user-imported .cube LUTs (+ IMPORT button)
 * - Long-press any imported .cube LUT chip to delete it
 */
public class LutDrawerView extends LinearLayout {

    public interface Listener {
        void onLutStackChanged(String lut1Id, int intensity1, String lut2Id, int intensity2);
        void onImportCubeRequested();
        void onDeleteCustomLutRequested(LutManager.LutEntry entry);
    }

    private static final int[] INTENSITY_STEPS = {
            0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50,
            55, 60, 65, 70, 75, 80, 85, 90, 95, 100
    };

    private final Listener listener;
    private final TextView slot1Btn;
    private final TextView plusBadge;
    private final TextView slot2Btn;
    private final TextView importBtn;
    private final HorizontalScrollView chipScroll;
    private final LinearLayout chipContainer;
    private final TextView stackSummaryText;
    private final TextView resetBtn;
    private final ProRulerSliderView intensityRuler;

    private List<LutManager.LutEntry> entries = new ArrayList<>();
    private int activeSlot = 0; // 0 = LUT 1, 1 = LUT 2
    private String lut1Id = LutManager.ID_OFF;
    private int lut1Intensity = 100;
    private String lut2Id = LutManager.ID_OFF;
    private int lut2Intensity = 65;

    public LutDrawerView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(VERTICAL);
        int padH = dp(10);
        setPadding(padH, dp(8), padH, dp(8));
        setBackgroundColor(Color.TRANSPARENT);

        float dens = getResources().getDisplayMetrics().density;

        // Row 1: [ LUT 1 ]  +  [ LUT 2 ]   [ + IMPORT ]
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        slot1Btn = createSlotButton(context);
        slot1Btn.setOnClickListener(v -> {
            activeSlot = 0;
            refreshUi();
        });
        LayoutParams s1Lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        topRow.addView(slot1Btn, s1Lp);

        plusBadge = new TextView(context);
        plusBadge.setText("+");
        plusBadge.setTextSize(15f);
        plusBadge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        plusBadge.setGravity(Gravity.CENTER);
        plusBadge.setPadding(dp(6), 0, dp(6), 0);
        topRow.addView(plusBadge);

        slot2Btn = createSlotButton(context);
        slot2Btn.setOnClickListener(v -> {
            activeSlot = 1;
            refreshUi();
        });
        LayoutParams s2Lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        topRow.addView(slot2Btn, s2Lp);

        importBtn = new TextView(context);
        importBtn.setText("+ IMPORT");
        importBtn.setTextSize(10.5f);
        importBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        importBtn.setTextColor(0xFFFFD60A);
        importBtn.setGravity(Gravity.CENTER);
        importBtn.setSingleLine(true);
        importBtn.setPadding(dp(11), dp(8), dp(11), dp(8));
        importBtn.setBackground(LiquidGlassDrawable.pill(dens, false, true));
        importBtn.setOnClickListener(v -> {
            if (listener != null) listener.onImportCubeRequested();
        });
        LayoutParams impLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        impLp.leftMargin = dp(8);
        topRow.addView(importBtn, impLp);

        addView(topRow);

        // Row 2: Horizontal scrollable LUT chips (OFF + Built-in Cinema + Imported .cube)
        chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        chipContainer = new LinearLayout(context);
        chipContainer.setOrientation(HORIZONTAL);
        chipContainer.setGravity(Gravity.CENTER_VERTICAL);
        chipScroll.addView(chipContainer, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        LayoutParams scLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        scLp.topMargin = dp(8);
        addView(chipScroll, scLp);

        // Row 3: Stack readout header + RESET button
        LinearLayout infoRow = new LinearLayout(context);
        infoRow.setOrientation(HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams irLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        irLp.topMargin = dp(6);

        stackSummaryText = new TextView(context);
        stackSummaryText.setTextColor(0xFFFFD60A);
        stackSummaryText.setTextSize(11.5f);
        stackSummaryText.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        stackSummaryText.setSingleLine(true);
        stackSummaryText.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams sumLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        infoRow.addView(stackSummaryText, sumLp);

        resetBtn = new TextView(context);
        resetBtn.setText("OFF ALL");
        resetBtn.setTextSize(9.5f);
        resetBtn.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        resetBtn.setTextColor(0xE6FFFFFF);
        resetBtn.setPadding(dp(8), dp(3), dp(8), dp(3));
        resetBtn.setBackground(LiquidGlassDrawable.pill(dens, false, false));
        resetBtn.setOnClickListener(v -> {
            lut1Id = LutManager.ID_OFF;
            lut2Id = LutManager.ID_OFF;
            refreshUi();
            notifyStackChanged();
        });
        LayoutParams rstLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rstLp.leftMargin = dp(8);
        infoRow.addView(resetBtn, rstLp);

        addView(infoRow, irLp);

        // Row 4: Cinema Tick-Grid Ruler Slider for active slot intensity (0%..100%)
        intensityRuler = new ProRulerSliderView(context);
        String[] labels = new String[INTENSITY_STEPS.length];
        for (int i = 0; i < INTENSITY_STEPS.length; i++) {
            labels[i] = INTENSITY_STEPS[i] + "%";
        }
        intensityRuler.configure(labels, 4, 2, INTENSITY_STEPS.length - 1);
        intensityRuler.setListener(new ProRulerSliderView.Listener() {
            @Override
            public void onValueChanged(int index, boolean fromUser) {
                if (!fromUser) return;
                int clamped = Math.max(0, Math.min(INTENSITY_STEPS.length - 1, index));
                int val = INTENSITY_STEPS[clamped];
                if (activeSlot == 0) {
                    lut1Intensity = val;
                } else {
                    lut2Intensity = val;
                }
                refreshHeaderAndSlotsOnly();
                notifyStackChanged();
            }

            @Override
            public void onInteractionChanged(boolean dragging) {
            }
        });
        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(2);
        addView(intensityRuler, rLp);

        refreshUi();
    }

    private TextView createSlotButton(Context ctx) {
        TextView tv = new TextView(ctx);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(10.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(dp(6), dp(5), dp(6), dp(5));
        return tv;
    }

    public int getActiveSlot() {
        return activeSlot;
    }

    public void setState(List<LutManager.LutEntry> catalog,
                         String l1Id, int l1Int,
                         String l2Id, int l2Int) {
        this.entries = (catalog != null) ? new ArrayList<>(catalog) : new ArrayList<>();
        this.lut1Id = (l1Id != null && !l1Id.isEmpty()) ? l1Id : LutManager.ID_OFF;
        this.lut1Intensity = Math.max(0, Math.min(100, l1Int));
        this.lut2Id = (l2Id != null && !l2Id.isEmpty()) ? l2Id : LutManager.ID_OFF;
        this.lut2Intensity = Math.max(0, Math.min(100, l2Int));
        refreshUi();
    }

    public void applyImportedLutToActiveSlot(List<LutManager.LutEntry> catalog, String importedId) {
        this.entries = (catalog != null) ? new ArrayList<>(catalog) : new ArrayList<>();
        if (activeSlot == 0) {
            this.lut1Id = importedId;
            if (this.lut1Intensity < 10) this.lut1Intensity = 100;
        } else {
            this.lut2Id = importedId;
            if (this.lut2Intensity < 10) this.lut2Intensity = 65;
        }
        refreshUi();
        notifyStackChanged();
        chipScroll.post(() -> chipScroll.fullScroll(View.FOCUS_RIGHT));
    }

    private void refreshUi() {
        refreshHeaderAndSlotsOnly();
        rebuildChips();
        int curInt = (activeSlot == 0) ? lut1Intensity : lut2Intensity;
        intensityRuler.setSelectedIndex(closestIntensityIdx(curInt), false);
    }

    private void refreshHeaderAndSlotsOnly() {
        float dens = getResources().getDisplayMetrics().density;
        boolean l1On = !LutManager.ID_OFF.equals(lut1Id) && lut1Intensity > 0;
        boolean l2On = !LutManager.ID_OFF.equals(lut2Id) && lut2Intensity > 0;
        boolean bothOn = l1On && l2On;

        String name1 = nameForId(lut1Id);
        String name2 = nameForId(lut2Id);

        slot1Btn.setText("LUT 1\n" + name1);
        slot1Btn.setTextColor(activeSlot == 0 ? 0xFFFFD60A : (l1On ? 0xFFFFFFFF : 0xB8FFFFFF));
        slot1Btn.setBackground(LiquidGlassDrawable.pill(dens, activeSlot == 0, l1On && activeSlot == 0));

        slot2Btn.setText("LUT 2\n" + name2);
        slot2Btn.setTextColor(activeSlot == 1 ? 0xFFFFD60A : (l2On ? 0xFFFFFFFF : 0xB8FFFFFF));
        slot2Btn.setBackground(LiquidGlassDrawable.pill(dens, activeSlot == 1, l2On && activeSlot == 1));

        plusBadge.setTextColor(bothOn ? 0xFFFFD60A : 0x80FFFFFF);

        if (bothOn) {
            stackSummaryText.setText("STACK: " + name1 + " " + lut1Intensity + "% + " + name2 + " " + lut2Intensity + "%");
            stackSummaryText.setTextColor(0xFFFFD60A);
        } else if (l1On) {
            stackSummaryText.setText("LUT 1 · " + name1 + " · " + lut1Intensity + "% (tap LUT 2 untuk stack)");
            stackSummaryText.setTextColor(0xFFFFD60A);
        } else if (l2On) {
            stackSummaryText.setText("LUT 2 · " + name2 + " · " + lut2Intensity + "%");
            stackSummaryText.setTextColor(0xFFFFD60A);
        } else {
            stackSummaryText.setText("LUT OFF · Pilih preset atau + IMPORT .cube");
            stackSummaryText.setTextColor(0xCCFFFFFF);
        }

        boolean anyOn = !LutManager.ID_OFF.equals(lut1Id) || !LutManager.ID_OFF.equals(lut2Id);
        resetBtn.setVisibility(anyOn ? VISIBLE : GONE);

        // Dim intensity ruler slightly when the active slot itself is OFF
        String activeId = (activeSlot == 0) ? lut1Id : lut2Id;
        intensityRuler.setAlpha(LutManager.ID_OFF.equals(activeId) ? 0.38f : 1.0f);
    }

    private void rebuildChips() {
        chipContainer.removeAllViews();
        Context ctx = getContext();
        float dens = getResources().getDisplayMetrics().density;
        String activeId = (activeSlot == 0) ? lut1Id : lut2Id;
        String otherId = (activeSlot == 0) ? lut2Id : lut1Id;

        for (int i = 0; i < entries.size(); i++) {
            final LutManager.LutEntry entry = entries.get(i);
            boolean isSelectedInActive = entry.id.equals(activeId);
            boolean isUsedInOther = !LutManager.ID_OFF.equals(entry.id) && entry.id.equals(otherId);

            LinearLayout chip = new LinearLayout(ctx);
            chip.setOrientation(HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            chip.setBackground(LiquidGlassDrawable.pill(dens, isSelectedInActive || isUsedInOther, isSelectedInActive));

            // Small cinema color dot (omitted for OFF to keep it crisp)
            if (!LutManager.ID_OFF.equals(entry.id)) {
                View dot = new View(ctx);
                GradientDrawable gd = new GradientDrawable();
                gd.setShape(GradientDrawable.OVAL);
                gd.setColor(entry.badgeColor);
                dot.setBackground(gd);
                LayoutParams dLp = new LayoutParams(dp(7), dp(7));
                dLp.rightMargin = dp(6);
                chip.addView(dot, dLp);
            }

            TextView tv = new TextView(ctx);
            String label = entry.name;
            if (isUsedInOther && !isSelectedInActive) {
                label = label + (activeSlot == 0 ? " ·2" : " ·1");
            }
            tv.setText(label);
            tv.setTextSize(11f);
            tv.setSingleLine(true);
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF,
                    (isSelectedInActive || isUsedInOther) ? Typeface.BOLD : Typeface.NORMAL));
            tv.setTextColor(isSelectedInActive ? 0xFFFFD60A : (isUsedInOther ? 0xFFFFFFFF : 0xD8FFFFFF));
            chip.addView(tv);

            chip.setOnClickListener(v -> {
                if (activeSlot == 0) {
                    lut1Id = entry.id;
                    if (!LutManager.ID_OFF.equals(entry.id) && lut1Intensity == 0) lut1Intensity = 100;
                } else {
                    lut2Id = entry.id;
                    if (!LutManager.ID_OFF.equals(entry.id) && lut2Intensity == 0) lut2Intensity = 65;
                }
                refreshUi();
                notifyStackChanged();
            });

            if (entry.isCustom) {
                chip.setOnLongClickListener(v -> {
                    new AlertDialog.Builder(ctx)
                            .setTitle("Hapus LUT Custom?")
                            .setMessage("Hapus file LUT \"" + entry.name + "\" dari aplikasi?")
                            .setPositiveButton("Hapus", (d, w) -> {
                                if (listener != null) listener.onDeleteCustomLutRequested(entry);
                            })
                            .setNegativeButton("Batal", null)
                            .show();
                    return true;
                });
            }

            LayoutParams cLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) cLp.leftMargin = dp(6);
            chipContainer.addView(chip, cLp);
        }
    }

    private void notifyStackChanged() {
        if (listener != null) {
            listener.onLutStackChanged(lut1Id, lut1Intensity, lut2Id, lut2Intensity);
        }
    }

    private String nameForId(String id) {
        if (id == null || LutManager.ID_OFF.equals(id)) return "OFF";
        for (LutManager.LutEntry e : entries) {
            if (e.id.equals(id)) return e.name;
        }
        return "OFF";
    }

    private int closestIntensityIdx(int val) {
        int best = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < INTENSITY_STEPS.length; i++) {
            int d = Math.abs(INTENSITY_STEPS[i] - val);
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
