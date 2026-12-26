package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import id.ginkgo.cinezoom.R;
import id.ginkgo.cinezoom.lut.LutManager;

/** Drawers, zoom control, shutter row and mode rail at the bottom of the screen. */
public final class BottomDeckView extends LinearLayout {
    ProDrawerView proDrawer;
    LutDrawerView lutDrawer;
    ControlsPopover controlsPopover;
    ZoomWheelView zoomWheel;
    ModeSwitcherView modeSwitcher;
    ImageView thumbBtn, btnControlsDots, flipBtn;
    FrameLayout shutterBtn;
    View shutterInner;

    public BottomDeckView(Context context, ScreenActions actions) {
        super(context);
        setOrientation(LinearLayout.VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setPadding(Ui.dp(context, 14), Ui.dp(context, 4), Ui.dp(context, 14), Ui.dp(context, 16));
        setBackgroundColor(Color.TRANSPARENT);


        // Collapsible Semi-Pro Glass Drawer
        proDrawer = new ProDrawerView(context, actions);
        proDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams proLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        proLp.bottomMargin = Ui.dp(context, 8);
        addView(proDrawer, proLp);

        // Collapsible Floating Liquid Glass 3D Cinema LUT Studio (Import .cube + Dual LUT Stacking)
        lutDrawer = new LutDrawerView(context, new LutDrawerView.Listener() {
            @Override
            public void onLutStackChanged(String lut1Id, int intensity1, String lut2Id, int intensity2) {
                actions.onLutStackChanged(lut1Id, intensity1, lut2Id, intensity2);
            }

            @Override
            public void onImportCubeRequested() {
                actions.onImportLut();
            }

            @Override
            public void onDeleteCustomLutRequested(LutManager.LutEntry entry) {
                actions.onDeleteLut(entry);
            }
        });
        lutDrawer.setVisibility(View.GONE);
        LinearLayout.LayoutParams lutLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lutLp.bottomMargin = Ui.dp(context, 8);
        addView(lutDrawer, lutLp);

        // iOS 27 Floating Liquid Glass Controls Popover (matching approved mockup 1:1!)
        controlsPopover = new ControlsPopover(context, actions);
        controlsPopover.setVisibility(View.GONE);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cpLp.bottomMargin = Ui.dp(context, 8);
        addView(controlsPopover, cpLp);

        // Liquid Glass Zoom Capsule (0.6 · 1x · 2) / Curved Rotary Dial (up to 8x)
        zoomWheel = new ZoomWheelView(context);
        zoomWheel.setListener(new ZoomWheelView.Listener() {
            @Override
            public void onPresetTapped(float zoom) {
                actions.onZoomPreset(zoom);
            }

            @Override
            public void onWheelDraggedToZoom(float zoom) {
                actions.onZoomDragged(zoom);
            }

            @Override
            public void onExpandedChanged(boolean expanded) {
                actions.onLayoutChanged();
            }
        });
        addView(zoomWheel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Capture Row (iOS 27 layout): Thumbnail | Large Shutter | 6-Dot Controls | Flip Camera
        FrameLayout shutterRow = new FrameLayout(context);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 78));
        srLp.topMargin = Ui.dp(context, 4);
        srLp.bottomMargin = Ui.dp(context, 9);
        shutterRow.setLayoutParams(srLp);

        // Left: Rounded-square Gallery Thumbnail
        thumbBtn = new ImageView(context);
        thumbBtn.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable thumbRect = new GradientDrawable();
        thumbRect.setShape(GradientDrawable.RECTANGLE);
        thumbRect.setCornerRadius(Ui.dp(context, 12));
        thumbRect.setColor(0x551C1C24);
        thumbRect.setStroke(Ui.dp(context, 1.2f), 0x80FFFFFF);
        thumbBtn.setBackground(thumbRect);
        thumbBtn.setClipToOutline(true);
        thumbBtn.setOnClickListener(v -> actions.onOpenGallery());
        FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(Ui.dp(context, 48), Ui.dp(context, 48), Gravity.START | Gravity.CENTER_VERTICAL);
        thLp.leftMargin = Ui.dp(context, 14);
        shutterRow.addView(thumbBtn, thLp);

        // Center: Iconic iOS 27 Shutter Ring
        shutterBtn = new FrameLayout(context);
        GradientDrawable outerRing = new GradientDrawable();
        outerRing.setShape(GradientDrawable.OVAL);
        outerRing.setColor(0x22FFFFFF);
        outerRing.setStroke(Ui.dp(context, 3.5f), Color.WHITE);
        shutterBtn.setBackground(outerRing);
        shutterBtn.setElevation(Ui.dp(context, 4));

        shutterInner = new View(context);
        shutterBtn.addView(shutterInner, new FrameLayout.LayoutParams(Ui.dp(context, 58), Ui.dp(context, 58), Gravity.CENTER));
        shutterBtn.setOnClickListener(v -> actions.onShutter());
        shutterBtn.setOnTouchListener(new HoldListener(actions));
        shutterRow.addView(shutterBtn, new FrameLayout.LayoutParams(Ui.dp(context, 74), Ui.dp(context, 74), Gravity.CENTER));

        // Right cluster: Uniform 46dp Circular 6-Dot Controls + 46dp Flip Camera
        LinearLayout rightActionCluster = new LinearLayout(context);
        rightActionCluster.setOrientation(LinearLayout.HORIZONTAL);
        rightActionCluster.setGravity(Gravity.CENTER_VERTICAL);

        btnControlsDots = new ImageView(context);
        btnControlsDots.setImageResource(R.drawable.ic_controls_dots);
        btnControlsDots.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnControlsDots.setPadding(Ui.dp(context, 11), Ui.dp(context, 11), Ui.dp(context, 11), Ui.dp(context, 11));
        btnControlsDots.setBackgroundColor(Color.TRANSPARENT);
        btnControlsDots.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            actions.onControlsToggle();
        });
        LinearLayout.LayoutParams cdLp = new LinearLayout.LayoutParams(Ui.dp(context, 46), Ui.dp(context, 46));
        cdLp.rightMargin = Ui.dp(context, 10);
        rightActionCluster.addView(btnControlsDots, cdLp);

        flipBtn = new ImageView(context);
        flipBtn.setImageResource(R.drawable.ic_flip_camera);
        flipBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        flipBtn.setPadding(Ui.dp(context, 11), Ui.dp(context, 11), Ui.dp(context, 11), Ui.dp(context, 11));
        flipBtn.setBackgroundColor(Color.TRANSPARENT);
        flipBtn.setOnClickListener(v -> actions.onFlipCamera());
        rightActionCluster.addView(flipBtn, new LinearLayout.LayoutParams(Ui.dp(context, 46), Ui.dp(context, 46)));

        FrameLayout.LayoutParams racLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        racLp.rightMargin = Ui.dp(context, 10);
        shutterRow.addView(rightActionCluster, racLp);

        addView(shutterRow);

        // Bottommost: Signature iOS 27 Floating Liquid Glass 6-Mode Rail
        modeSwitcher = new ModeSwitcherView(context);
        modeSwitcher.setElevation(Ui.dp(context, 4));
        modeSwitcher.setListener(actions::onModeSelected);
        addView(modeSwitcher, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    void renderShutter(boolean still, boolean recording) {
        Context context = getContext();
        GradientDrawable inner = new GradientDrawable();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) shutterInner.getLayoutParams();
        if (still) {
            inner.setShape(GradientDrawable.OVAL);
            inner.setColor(Color.WHITE);
            lp.width = Ui.dp(context, 58);
            lp.height = Ui.dp(context, 58);
        } else if (recording) {
            inner.setShape(GradientDrawable.RECTANGLE);
            inner.setCornerRadius(Ui.dp(context, 9));
            inner.setColor(0xFFFF3B30);
            lp.width = Ui.dp(context, 28);
            lp.height = Ui.dp(context, 28);
        } else {
            inner.setShape(GradientDrawable.OVAL);
            inner.setColor(0xFFFF3B30);
            lp.width = Ui.dp(context, 58);
            lp.height = Ui.dp(context, 58);
        }
        shutterInner.setLayoutParams(lp);
        shutterInner.setBackground(inner);
    }

    /** Tells holding the shutter from tapping it, sooner than Android's own long press. */
    private static final class HoldListener implements View.OnTouchListener {
        private static final long HOLD_MS = 300L;
        private final ScreenActions actions;
        private boolean held = false;
        private final Runnable hold;

        HoldListener(ScreenActions actions) {
            this.actions = actions;
            hold = () -> held = actions.onShutterHeld();
        }

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    held = false;
                    v.postDelayed(hold, HOLD_MS);
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(hold);
                    if (!held) return false;
                    held = false;
                    actions.onShutterReleased();
                    v.setPressed(false);
                    return true; // no tap on top
                default:
                    return false;
            }
        }
    }
}
