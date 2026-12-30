package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

import id.ginkgo.cinezoom.R;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.model.ExposureBlend;

/**
 * The 6-dot popover: a row of round toggles, the photographic style bar, and one row that
 * depends on the mode (aperture, slo-mo, time-lapse or zoom speed).
 */
public final class ControlsPopover extends LinearLayout {
    private final ScreenActions actions;
    private ImageView ctrlFlashIcon, ctrlTimerIcon, ctrlGridIcon, ctrlLevelIcon, ctrlProIcon;
    private TextView ctrlAspectCircle;
    private TextView ctrlFlashLbl, ctrlTimerLbl, ctrlAspectLbl, ctrlGridLbl, ctrlLevelLbl, ctrlProLbl;
    private FrameLayout ctrlFlashWrap, ctrlTimerWrap, ctrlAspectWrap, ctrlGridWrap, ctrlLevelWrap, ctrlProWrap;
    private final TextView[] styleLabels = new TextView[5];
    private final View[] styleDots = new View[5];
    private LinearLayout ctrlContextRow;

    public ControlsPopover(Context context, ScreenActions actions) {
        super(context);
        this.actions = actions;
        float density = context.getResources().getDisplayMetrics().density;
        setOrientation(LinearLayout.VERTICAL);
        setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 12));
        setBackgroundColor(Color.TRANSPARENT);

        // Top Grabber
        View grab = new View(context);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(0x55FFFFFF);
        gb.setCornerRadius(Ui.dp(context, 2));
        grab.setBackground(gb);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(Ui.dp(context, 34), Ui.dp(context, 3.5f));
        gLp.gravity = Gravity.CENTER_HORIZONTAL;
        gLp.bottomMargin = Ui.dp(context, 10);
        addView(grab, gLp);

        // Row 1: 6 UNIFORM Circular Icon Toggles (Flash | Timer | Aspect/Res | Grid | Level | PRO)
        LinearLayout iconRow = new LinearLayout(context);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);

        // 1. Flash
        LinearLayout colFlash = makeUniformIconSlot("Flash");
        ctrlFlashWrap = (FrameLayout) colFlash.getChildAt(0);
        ctrlFlashLbl = (TextView) colFlash.getChildAt(1);
        ctrlFlashIcon = makeSlotImageIcon(R.drawable.ic_flash_off);
        ctrlFlashWrap.addView(ctrlFlashIcon);
        colFlash.setOnClickListener(v -> tick(v, actions::onFlashCycle));
        iconRow.addView(colFlash);

        // 2. Timer
        LinearLayout colTimer = makeUniformIconSlot("Timer");
        ctrlTimerWrap = (FrameLayout) colTimer.getChildAt(0);
        ctrlTimerLbl = (TextView) colTimer.getChildAt(1);
        ctrlTimerIcon = makeSlotImageIcon(R.drawable.ic_timer);
        ctrlTimerWrap.addView(ctrlTimerIcon);
        colTimer.setOnClickListener(v -> tick(v, actions::onTimerCycle));
        iconRow.addView(colTimer);

        // 3. Aspect (Photo/Portrait: 4:3 -> 16:9 -> 1:1) / Resolution (Video: 1080p <-> 4K)
        LinearLayout colAspect = makeUniformIconSlot("Aspect");
        ctrlAspectWrap = (FrameLayout) colAspect.getChildAt(0);
        ctrlAspectLbl = (TextView) colAspect.getChildAt(1);
        ctrlAspectCircle = new TextView(context);
        ctrlAspectCircle.setText("4:3");
        ctrlAspectCircle.setTextColor(Color.WHITE);
        ctrlAspectCircle.setTextSize(10.5f);
        ctrlAspectCircle.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        ctrlAspectCircle.setGravity(Gravity.CENTER);
        ctrlAspectCircle.setSingleLine(true);
        ctrlAspectWrap.addView(ctrlAspectCircle, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        colAspect.setOnClickListener(v -> tick(v, actions::onAspectOrResolutionToggle));
        iconRow.addView(colAspect);

        // 4. Grid
        LinearLayout colGrid = makeUniformIconSlot("Grid");
        ctrlGridWrap = (FrameLayout) colGrid.getChildAt(0);
        ctrlGridLbl = (TextView) colGrid.getChildAt(1);
        ctrlGridIcon = makeSlotImageIcon(R.drawable.ic_grid);
        ctrlGridWrap.addView(ctrlGridIcon);
        colGrid.setOnClickListener(v -> tick(v, actions::onGridToggle));
        iconRow.addView(colGrid);

        // 5. Level
        LinearLayout colLevel = makeUniformIconSlot("Level");
        ctrlLevelWrap = (FrameLayout) colLevel.getChildAt(0);
        ctrlLevelLbl = (TextView) colLevel.getChildAt(1);
        ctrlLevelIcon = makeSlotImageIcon(R.drawable.ic_level);
        ctrlLevelWrap.addView(ctrlLevelIcon);
        colLevel.setOnClickListener(v -> tick(v, actions::onLevelToggle));
        iconRow.addView(colLevel);

        // 6. PRO
        LinearLayout colPro = makeUniformIconSlot("PRO");
        ctrlProWrap = (FrameLayout) colPro.getChildAt(0);
        ctrlProLbl = (TextView) colPro.getChildAt(1);
        ctrlProIcon = makeSlotImageIcon(R.drawable.ic_sliders);
        ctrlProWrap.addView(ctrlProIcon);
        colPro.setOnClickListener(v -> tick(v, actions::onProToggle));
        iconRow.addView(colPro);

        addView(iconRow);

        // Row 2: Sleek Horizontal Photographic Style Trough (Standard | Vibrant | Authentic | B&W Nat | B&W HC)
        LinearLayout styleTrough = new LinearLayout(context);
        styleTrough.setOrientation(LinearLayout.HORIZONTAL);
        styleTrough.setGravity(Gravity.CENTER_VERTICAL);
        styleTrough.setPadding(Ui.dp(context, 4), Ui.dp(context, 5), Ui.dp(context, 4), Ui.dp(context, 5));
        styleTrough.setBackground(LiquidGlassDrawable.pill(density, false, false, 0.35f));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 36));
        stLp.topMargin = Ui.dp(context, 12);
        styleTrough.setLayoutParams(stLp);

        String[] styleNames = {"Standard", "Vibrant", "Authentic", "B&W Nat", "B&W HC"};
        for (int i = 0; i < 5; i++) {
            final int filterIdx = i;
            LinearLayout item = new LinearLayout(context);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

            TextView tv = new TextView(context);
            tv.setText(styleNames[i]);
            tv.setTextSize(10.5f);
            tv.setSingleLine(true);
            tv.setGravity(Gravity.CENTER);
            tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

            View dot = new View(context);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(0xFFFFD60A);
            dot.setBackground(dotBg);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(Ui.dp(context, 4), Ui.dp(context, 4));
            dotLp.topMargin = Ui.dp(context, 2);
            dot.setVisibility(View.INVISIBLE);

            item.addView(tv);
            item.addView(dot, dotLp);
            item.setOnClickListener(v -> tick(v, () -> actions.onStyleSelected(filterIdx)));

            styleLabels[i] = tv;
            styleDots[i] = dot;
            styleTrough.addView(item);
        }
        addView(styleTrough);

        // Row 3: Contextual Control Row (Aperture f/1.4-f/8.0 slider, Slo-Mo 2x/4x, Time-Lapse 5x/15x/30x, or Zoom Speed)
        ctrlContextRow = new LinearLayout(context);
        ctrlContextRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlContextRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.topMargin = Ui.dp(context, 10);
        ctrlContextRow.setLayoutParams(spLp);
        addView(ctrlContextRow);

    }

    private static void tick(View v, Runnable action) {
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        action.run();
    }

    private LinearLayout makeUniformIconSlot(String label) {
        Context context = getContext();
        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout circleWrap = new FrameLayout(context);
        circleWrap.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(context, 42), Ui.dp(context, 42)));

        TextView lbl = new TextView(context);
        lbl.setText(label);
        lbl.setTextColor(0xCCFFFFFF);
        lbl.setTextSize(10f);
        lbl.setSingleLine(true);
        lbl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = Ui.dp(context, 5);
        lbl.setLayoutParams(lLp);

        col.addView(circleWrap);
        col.addView(lbl);
        return col;
    }

    private ImageView makeSlotImageIcon(int resId) {
        Context context = getContext();
        ImageView iv = new ImageView(context);
        iv.setImageResource(resId);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(Ui.dp(context, 10), Ui.dp(context, 10), Ui.dp(context, 10), Ui.dp(context, 10));
        iv.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return iv;
    }

    public void render(CameraState state, AppSettings settings, boolean proVisible) {
        Context context = getContext();
        float d = getResources().getDisplayMetrics().density;
        float tint = settings.getLiquidGlassTint();

        int style = settings.getLeicaFilter();
        for (int i = 0; i < styleLabels.length; i++) {
            styleLabels[i].setTextColor(i == style ? 0xFFFFD60A : 0xCCFFFFFF);
            styleDots[i].setVisibility(i == style ? View.VISIBLE : View.INVISIBLE);
        }

        int fm = settings.getFlashMode();
        ctrlFlashIcon.setImageResource(fm == AppSettings.FLASH_ON ? R.drawable.ic_flash_on
                : (fm == AppSettings.FLASH_AUTO ? R.drawable.ic_flash_auto : R.drawable.ic_flash_off));
        styleCircleSlot(ctrlFlashWrap, ctrlFlashLbl, fm != AppSettings.FLASH_OFF,
                fm == AppSettings.FLASH_ON ? "On" : (fm == AppSettings.FLASH_AUTO ? "Auto" : "Flash"), d, tint);

        int timerSec = settings.getPhotoTimerSeconds();
        styleCircleSlot(ctrlTimerWrap, ctrlTimerLbl, timerSec > 0,
                timerSec > 0 ? (timerSec + "s") : "Timer", d, tint);

        if (state.isStillMode()) {
            ctrlAspectCircle.setText(Labels.aspect(settings.getPhotoAspectRatio()));
            styleCircleSlot(ctrlAspectWrap, ctrlAspectLbl, settings.getPhotoAspectRatio() != AppSettings.ASPECT_4_3, "Aspect", d, tint);
        } else {
            boolean is4K = state.isEffective4K();
            ctrlAspectCircle.setText(is4K ? "4K" : "HD");
            styleCircleSlot(ctrlAspectWrap, ctrlAspectLbl, is4K, "Res", d, tint);
        }

        styleCircleSlot(ctrlGridWrap, ctrlGridLbl, settings.isGridEnabled(), "Grid", d, tint);
        styleCircleSlot(ctrlLevelWrap, ctrlLevelLbl, settings.isLevelerEnabled(), "Level", d, tint);
        styleCircleSlot(ctrlProWrap, ctrlProLbl, proVisible, "PRO", d, tint);

        // Contextual Row 3
        if (ctrlContextRow == null) return;
        ctrlContextRow.removeAllViews();
        if (state.isBokehMode()) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            final float[] fStops = {1.4f, 1.6f, 1.8f, 2.0f, 2.2f, 2.5f, 2.8f, 3.2f, 3.5f, 4.0f, 4.5f, 5.0f, 5.6f, 6.3f, 7.1f, 8.0f};
            String[] fLabels = new String[fStops.length];
            int bestIdx = 3;
            float bestDiff = 99f;
            float curF = settings.getCinematicFStop();
            for (int i = 0; i < fStops.length; i++) {
                fLabels[i] = String.format(Locale.US, "f/%.1f", fStops[i]);
                float df = Math.abs(fStops[i] - curF);
                if (df < bestDiff) {
                    bestDiff = df;
                    bestIdx = i;
                }
            }
            ProRulerSliderView fRuler = new ProRulerSliderView(context);
            fRuler.configure(fLabels, 2, 3, bestIdx);
            fRuler.setListener(new ProRulerSliderView.Listener() {
                @Override
                public void onValueChanged(int index, boolean fromUser) {
                    if (!fromUser) return;
                    actions.onApertureChanged(fStops[Math.max(0, Math.min(fStops.length - 1, index))]);
                }

                @Override
                public void onInteractionChanged(boolean dragging) {}
            });
            ctrlContextRow.addView(fRuler, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else if (state.mode() == CaptureMode.SLOMO) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            int cur = settings.getSlowMoFactor();
            TextView c2 = Ui.chip(context, "Slo-Mo 2x");
            TextView c4 = Ui.chip(context, "Slo-Mo 4x");
            Ui.styleChip(c2, cur == 2, tint);
            Ui.styleChip(c4, cur == 4, tint);
            c2.setOnClickListener(v -> tick(v, () -> actions.onSlowMoSelected(2)));
            c4.setOnClickListener(v -> tick(v, () -> actions.onSlowMoSelected(4)));
            ctrlContextRow.addView(c2);
            ctrlContextRow.addView(c4);
        } else if (state.mode() == CaptureMode.TIMELAPSE) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            int cur = settings.getTimeLapseSpeed();
            int[] speeds = {5, 15, 30};
            for (int spd : speeds) {
                TextView ch = Ui.chip(context, "Lapse " + spd + "x");
                Ui.styleChip(ch, cur == spd, tint);
                ch.setOnClickListener(v -> tick(v, () -> actions.onTimeLapseSelected(spd)));
                ctrlContextRow.addView(ch);
            }
        } else if (state.mode() == CaptureMode.DOUBLE_EXPOSURE) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            for (ExposureBlend blend : ExposureBlend.values()) {
                TextView ch = Ui.chip(context, blend.label());
                Ui.styleChip(ch, settings.getExposureBlend() == blend, tint);
                ch.setOnClickListener(v -> tick(v, () -> actions.onExposureBlendSelected(blend.ordinal())));
                ctrlContextRow.addView(ch);
            }
        } else if (!state.isStillMode() && !state.isPanorama()) {
            ctrlContextRow.setVisibility(View.VISIBLE);
            boolean isCineZoom = settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_CINEMATIC;
            TextView zNorm = Ui.chip(context, "Zoom Normal");
            TextView zCine = Ui.chip(context, "Cinematic Zoom");
            Ui.styleChip(zNorm, !isCineZoom, tint);
            Ui.styleChip(zCine, isCineZoom, tint);
            zNorm.setOnClickListener(v -> tick(v, () -> actions.onZoomSpeedSelected(AppSettings.ZOOM_SPEED_NORMAL)));
            zCine.setOnClickListener(v -> tick(v, () -> actions.onZoomSpeedSelected(AppSettings.ZOOM_SPEED_CINEMATIC)));
            ctrlContextRow.addView(zNorm);
            ctrlContextRow.addView(zCine);
        } else {
            ctrlContextRow.setVisibility(View.GONE);
        }
    }

    private static void styleCircleSlot(FrameLayout wrap, TextView lbl, boolean active, String text, float d, float tint) {
        wrap.setBackground(LiquidGlassDrawable.pill(d, active, active, tint * 0.6f));
        lbl.setText(text);
        lbl.setTextColor(active ? 0xFFFFD60A : 0xCCFFFFFF);
    }
}
