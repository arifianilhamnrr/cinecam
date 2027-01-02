package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.List;

import id.ginkgo.cinezoom.R;
import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.model.DeviceCameras;
import id.ginkgo.cinezoom.model.ZoomPlan;

/**
 * The camera screen. It draws what the models say and reports user input through
 * {@link ScreenActions}; it never changes settings or talks to the camera itself.
 */
public final class CameraScreenView extends FrameLayout {
    final SurfaceView surfaceView;
    final GridOverlayView gridOverlay;
    private final PanoramaGuideView panoramaGuide;
    private final CodeFrameView codeFrame;
    private final TextView codeButton;
    final FocusOverlayView focusOverlay;
    private final View shutterFlashOverlay;
    private final TextView timerCountdownView;
    final TopBarView top;
    final BottomDeckView bottom;
    final CaptureConfirmView captureConfirm;
    SettingsGlassSheet settingsSheet;

    private final AppSettings settings;
    private final ScreenActions actions;
    private GlassDialog dialog;
    private final GlassSync glassSync;
    private GlassSink glassSink;
    private FrameSink frameSink;
    private final android.graphics.RectF lastFrameSent = new android.graphics.RectF();
    private float uiRotation = 0f;
    private final Runnable hideLiveBadgeRunnable;

    /** Receives the positions of the glass elements. */
    public interface GlassSink {
        void setGlassShapes(GlVideoEngine.GlassShape[] shapes);
    }

    /** Receives the exact WYSIWYG preview rectangle (16:9, 4:3, or 1:1) inside the screen. */
    public interface FrameSink {
        void onPreviewFrameChanged(android.graphics.RectF rect);
    }

    public CameraScreenView(Context context, AppSettings settings, ScreenActions actions) {
        super(context);
        this.settings = settings;
        this.actions = actions;
        setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(context);
        addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 2. Hairline Grid + Horizon Leveler + Live Aspect Ratio Framing Overlay
        gridOverlay = new GridOverlayView(context);
        gridOverlay.setShowGrid(settings.isGridEnabled());
        gridOverlay.setShowLeveler(settings.isLevelerEnabled());
        gridOverlay.setPhotoAspectFraming(true, AppSettings.ASPECT_16_9);
        addView(gridOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 3. Tap-to-Focus + EV Sun Slider + Face Bracket Overlay
        focusOverlay = new FocusOverlayView(context);
        addView(focusOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        codeFrame = new CodeFrameView(context);
        codeFrame.setVisibility(View.GONE);
        addView(codeFrame, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. Shutter flash effect overlay
        shutterFlashOverlay = new View(context);
        shutterFlashOverlay.setBackgroundColor(Color.WHITE);
        shutterFlashOverlay.setVisibility(View.GONE);
        addView(shutterFlashOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4b. Centered Photo Timer Countdown Overlay ("3", "2", "1")
        timerCountdownView = new TextView(context);
        timerCountdownView.setTextColor(Color.WHITE);
        timerCountdownView.setTextSize(80f);
        timerCountdownView.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        timerCountdownView.setShadowLayer(Ui.dp(context, 12), 0f, Ui.dp(context, 3), 0xAA000000);
        timerCountdownView.setGravity(Gravity.CENTER);
        timerCountdownView.setVisibility(View.GONE);
        addView(timerCountdownView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        panoramaGuide = new PanoramaGuideView(context);
        panoramaGuide.setVisibility(View.GONE);
        addView(panoramaGuide, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(context, 150), Gravity.CENTER));

        top = new TopBarView(context, settings, actions);
        addView(top, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));
        bottom = new BottomDeckView(context, actions);
        addView(bottom, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        captureConfirm = new CaptureConfirmView(context);
        addView(captureConfirm, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        glassSync = new GlassSync(this, settings);

        // What a scanned code offers to do; sits just above the bottom deck
        codeButton = new TextView(context);
        codeButton.setTextSize(13f);
        codeButton.setTextColor(Color.BLACK);
        codeButton.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        codeButton.setSingleLine(true);
        codeButton.setGravity(Gravity.CENTER);
        codeButton.setPadding(Ui.dp(context, 18), Ui.dp(context, 11), Ui.dp(context, 18), Ui.dp(context, 11));
        GradientDrawable codeBg = new GradientDrawable();
        codeBg.setColor(0xF2FFD60A);
        codeBg.setCornerRadius(Ui.dp(context, 22));
        codeButton.setBackground(codeBg);
        codeButton.setVisibility(View.GONE);
        codeButton.setOnClickListener(v -> actions.onOpenCode());
        codeButton.setOnLongClickListener(v -> {
            actions.onCodeDetails();
            return true;
        });
        addView(codeButton, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        hideLiveBadgeRunnable = () -> top.badgeLiveCapturing.animate().alpha(0f).setDuration(180)
                .withEndAction(() -> {
                    top.badgeLiveCapturing.setVisibility(View.GONE);
                    top.badgeLiveCapturing.setAlpha(1f);
                }).start();

        // Keep the top bar below tall notches and punch holes
        final int basePadTop = Ui.dp(context, 34);
        top.setOnApplyWindowInsetsListener((v, insets) -> {
            int cutout = insets.getInsets(WindowInsets.Type.displayCutout()).top;
            v.setPadding(v.getPaddingLeft(), Math.max(basePadTop, cutout + Ui.dp(context, 6)),
                    v.getPaddingRight(), v.getPaddingBottom());
            return insets;
        });

        // Re-align the glass whenever layout bounds change
        View.OnLayoutChangeListener layoutSync = (v, l, t, r, b, ol, ot, or, ob) -> syncGlass();
        top.addOnLayoutChangeListener(layoutSync);
        bottom.addOnLayoutChangeListener(layoutSync);
        bottom.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placeCodeButton());
        getViewTreeObserver().addOnGlobalLayoutListener(this::syncGlass);
    }

    // ---- glass ----

    public void setGlassSink(GlassSink sink) {
        glassSink = sink;
    }

    public void setFrameSink(FrameSink sink) {
        frameSink = sink;
    }

    public void syncGlass() {
        if (glassSink == null) return;
        List<GlVideoEngine.GlassShape> shapes = glassSync.measure();
        if (shapes != null) glassSink.setGlassShapes(shapes.toArray(new GlVideoEngine.GlassShape[0]));
        syncPreviewFrame(false);
    }

    public void scheduleGlassSync() {
        post(this::syncGlass);
    }

    public android.graphics.RectF previewFrameRect() {
        return gridOverlay.getFrameRect();
    }

    public void syncPreviewFrame(boolean force) {
        android.graphics.RectF r = gridOverlay.getFrameRect();
        if (r.width() <= 0f || r.height() <= 0f) return;
        focusOverlay.setPreviewFrameRect(r);
        codeFrame.setPreviewFrameRect(r);
        if (frameSink != null && (force
                || Math.abs(r.left - lastFrameSent.left) > 1f
                || Math.abs(r.top - lastFrameSent.top) > 1f
                || Math.abs(r.right - lastFrameSent.right) > 1f
                || Math.abs(r.bottom - lastFrameSent.bottom) > 1f)) {
            lastFrameSent.set(r);
            frameSink.onPreviewFrameChanged(r);
        }
    }

    // ---- viewfinder ----

    public SurfaceView viewfinder() {
        return surfaceView;
    }

    public FocusOverlayView focus() {
        return focusOverlay;
    }

    public void setHorizonDegrees(float degrees) {
        gridOverlay.setHorizonDegrees(degrees);
    }

    public void renderFraming(CameraState state) {
        boolean framed = !state.isPanorama();
        int aspect = state.isStillMode() ? settings.getPhotoAspectRatio() : AppSettings.ASPECT_16_9;
        gridOverlay.setPhotoAspectFraming(framed, aspect);
        syncPreviewFrame(false);
    }

    public void renderGrid() {
        gridOverlay.setShowGrid(settings.isGridEnabled());
        gridOverlay.setShowLeveler(settings.isLevelerEnabled());
    }

    public void showCountdown(int seconds) {
        timerCountdownView.setText(String.valueOf(seconds));
        timerCountdownView.setVisibility(View.VISIBLE);
        timerCountdownView.setScaleX(1.25f);
        timerCountdownView.setScaleY(1.25f);
        timerCountdownView.setAlpha(1f);
        timerCountdownView.animate().scaleX(1f).scaleY(1f).setDuration(240).start();
        timerCountdownView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
    }

    public void hideCountdown() {
        timerCountdownView.setVisibility(View.GONE);
    }

    public boolean isCountdownVisible() {
        return timerCountdownView.getVisibility() == View.VISIBLE;
    }

    /** Short white blink when a photo is taken. */
    public void blinkShutter() {
        shutterFlashOverlay.setAlpha(0.70f);
        shutterFlashOverlay.setVisibility(View.VISIBLE);
        shutterFlashOverlay.animate().alpha(0f).setDuration(130).withEndAction(() ->
                shutterFlashOverlay.setVisibility(View.GONE)).start();
    }

    /** Warm white screen used as a selfie flash. */
    public void showScreenFlash() {
        shutterFlashOverlay.animate().cancel();
        shutterFlashOverlay.setBackgroundColor(0xFFFFF8EC);
        shutterFlashOverlay.setAlpha(0.96f);
        shutterFlashOverlay.setVisibility(View.VISIBLE);
    }

    public void hideScreenFlash() {
        shutterFlashOverlay.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            shutterFlashOverlay.setVisibility(View.GONE);
            shutterFlashOverlay.setBackgroundColor(Color.WHITE);
        }).start();
    }

    // ---- rendering ----

    public void renderTopBar(CameraState state, String formatText) {
        int fm = settings.getFlashMode();
        top.btnFlash.setImageResource(fm == AppSettings.FLASH_ON ? R.drawable.ic_flash_on
                : (fm == AppSettings.FLASH_AUTO ? R.drawable.ic_flash_auto : R.drawable.ic_flash_off));
        top.btnLivePhoto.setVisibility(state.mode().allowsLivePhoto() ? View.VISIBLE : View.GONE);
        top.btnLivePhoto.setImageResource(settings.isLivePhotoEnabled()
                ? R.drawable.ic_live_photo_on : R.drawable.ic_live_photo_off);
        top.formatPill.setText(formatText);
        boolean dualCam = state.isDualCamActive();
        String dualText = settings.getDualCamLayout() == AppSettings.DUAL_CAM_SPLIT ? "50/50" : "PiP";
        top.btnDualLayout.setText(dualText);
        top.badgeDualRecLayout.setText(dualText);
        top.btnDualLayout.setVisibility(dualCam ? View.VISIBLE : View.GONE);
        top.badgeDualRecLayout.setVisibility((dualCam && state.isRecording()) ? View.VISIBLE : View.GONE);
        boolean bokeh = state.isBokehMode();
        top.aperturePill.setVisibility(bokeh ? View.VISIBLE : View.GONE);
        if (!bokeh) {
            top.apertureDrawer.setVisibility(View.GONE);
            top.rackFocusBadge.setVisibility(View.GONE);
        }
        renderBokehHint(state);
        scheduleGlassSync();
    }

    public void renderBokehHint(CameraState state) {
        boolean show = state.isBokehMode() && !state.subject().hasSubject() && !state.isRecording();
        top.bokehHintBadge.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    public void renderControls(CameraState state) {
        bottom.controlsPopover.render(state, settings, isProOpen());
    }

    public void renderQuickSettings(CameraState state) {
        top.quickPopover.render(state, settings);
    }

    public void renderShutter(CameraState state) {
        // A panorama starts from the white photo button and shows the stop square while sweeping
        boolean still = state.isStillMode() || (state.isPanorama() && !state.isRecording());
        bottom.renderShutter(still, state.isRecording());
    }

    public void renderLutButton() {
        boolean l1 = settings.isLutSlotActive(1);
        boolean l2 = settings.isLutSlotActive(2);
        top.btnLut.setText(l1 && l2 ? "LUT+" : "LUT");
        top.btnLut.setTextColor((l1 || l2 || isLutDrawerOpen()) ? 0xFFFFD60A : Color.WHITE);
    }

    public void setFStop(float fStop) {
        top.setFStop(fStop);
    }

    // ---- zoom, lens and pro controls ----

    public void configureZoom(ZoomPlan plan, boolean visible) {
        bottom.zoomWheel.configure(plan);
        bottom.zoomWheel.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    public void setZoom(float zoom) {
        bottom.zoomWheel.setCurrentZoom(zoom);
    }

    public ProDrawerView pro() {
        return bottom.proDrawer;
    }

    public LutDrawerView luts() {
        return bottom.lutDrawer;
    }

    public void renderLutDrawer(LutManager manager) {
        bottom.lutDrawer.setState(manager.getAllLuts(),
                settings.getLut1Id(), settings.getLut1Intensity(),
                settings.getLut2Id(), settings.getLut2Intensity());
    }

    public void selectMode(CaptureMode mode, boolean animate) {
        bottom.modeSwitcher.setMode(mode.ordinal(), animate);
    }

    public void setThumbnail(android.graphics.Bitmap bitmap) {
        if (bitmap != null) {
            bottom.thumbBtn.setImageBitmap(bitmap);
        } else {
            bottom.thumbBtn.setImageDrawable(null);
        }
    }

    /** A light tick and a wink of the button for every photo of a series. */
    public void tickShutter() {
        bottom.shutterBtn.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        bottom.shutterInner.animate().cancel();
        bottom.shutterInner.setScaleX(0.86f);
        bottom.shutterInner.setScaleY(0.86f);
        bottom.shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(90).start();
    }

    public void pressShutterHaptic() {
        bottom.shutterBtn.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
    }

    public void animateFlipButton() {
        bottom.flipBtn.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        bottom.flipBtn.animate().rotationBy(180f).setDuration(260).start();
    }

    /** Turns icons and overlays with the phone while the layout stays portrait. */
    public void setUiRotation(float degrees) {
        uiRotation = degrees;
        bottom.zoomWheel.setIconRotation(degrees);
        focusOverlay.setUiRotationDegrees(degrees);
        gridOverlay.setDeviceOrientationDegrees(degrees);
        bottom.flipBtn.animate().rotation(degrees).setDuration(180).start();
        bottom.thumbBtn.animate().rotation(degrees).setDuration(180).start();
    }

    public float uiRotation() {
        return uiRotation;
    }

    // ---- badges ----

    public void setAeAfLockBadge(boolean visible) {
        top.badgeAeAfLock.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    public void setRackFocusBadge(boolean visible) {
        top.rackFocusBadge.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    public void showLiveCapturing(long durationMs) {
        removeCallbacks(hideLiveBadgeRunnable);
        top.badgeLiveCapturing.animate().cancel();
        top.badgeLiveCapturing.setAlpha(1f);
        top.badgeLiveCapturing.setVisibility(View.VISIBLE);
        postDelayed(hideLiveBadgeRunnable, durationMs);
    }

    public void clearLiveCapturing() {
        removeCallbacks(hideLiveBadgeRunnable);
        top.badgeLiveCapturing.setVisibility(View.GONE);
    }

    public PanoramaGuideView panoramaGuide() {
        return panoramaGuide;
    }

    public void renderPanoramaGuide(boolean panoramaMode) {
        panoramaGuide.setVisibility(panoramaMode ? View.VISIBLE : View.GONE);
        if (panoramaMode) panoramaGuide.reset();
    }

    public void renderDoubleExposure(boolean active, boolean hasFirst) {
        TextView badge = top.doubleBadge;
        badge.setVisibility(active ? View.VISIBLE : View.GONE);
        badge.setText(hasFirst ? "Jepretan 2 dari 2 · Tap Ulang" : "Jepretan 1 dari 2");
        badge.setTextColor(hasFirst ? Color.BLACK : 0xE6FFFFFF);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(hasFirst ? 0xEEFFD60A : 0x7814141A);
        bg.setCornerRadius(Ui.dp(getContext(), 14));
        badge.setBackground(bg);
        badge.setClickable(hasFirst);
    }

    /** @param corners four x, y pairs, each 0..1 of the viewfinder, or null for no code */
    public void renderCodeFrame(float[] corners) {
        codeFrame.setVisibility(corners != null ? View.VISIBLE : View.GONE);
        codeFrame.setCorners(corners);
    }

    public void showCodeButton(String label) {
        codeButton.setText(label);
        codeButton.setMaxWidth(getWidth() - Ui.dp(getContext(), 32));
        placeCodeButton();
        codeButton.setVisibility(View.VISIBLE);
        codeButton.setAlpha(0f);
        codeButton.animate().alpha(1f).setDuration(160).start();
        codeButton.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    public void hideCodeButton() {
        codeButton.animate().cancel();
        codeButton.setVisibility(View.GONE);
    }

    /** Moves up with the deck when a drawer opens. */
    private void placeCodeButton() {
        codeButton.setTranslationY(-bottom.getHeight() - Ui.dp(getContext(), 8));
    }

    public void showProgress(String text) {
        top.progressBadge.setText(text);
        top.progressBadge.setVisibility(View.VISIBLE);
    }

    public void hideProgress() {
        top.progressBadge.setVisibility(View.GONE);
    }

    public void setRecordingTime(String text) {
        top.badgeRecTimer.setText(text);
    }

    /** Strips the screen down to shutter, zoom, and optional Video flip / Dual Cam layout toggle while recording. */
    public void setRecordingChrome(boolean recording, CameraState state) {
        top.badgeRecTimer.setVisibility(recording ? View.VISIBLE : View.GONE);
        top.formatPill.setVisibility(recording ? View.INVISIBLE : View.VISIBLE);
        top.topRightRow.setVisibility(recording ? View.INVISIBLE : View.VISIBLE);
        boolean dualRec = recording && state.isDualCamActive();
        top.badgeDualRecLayout.setVisibility(dualRec ? View.VISIBLE : View.GONE);
        if (dualRec) {
            top.badgeDualRecLayout.setText(settings.getDualCamLayout() == AppSettings.DUAL_CAM_SPLIT ? "50/50" : "PiP");
        }
        if (recording) {
            top.bokehHintBadge.setVisibility(View.GONE);
        } else {
            renderBokehHint(state);
        }
        int vis = recording ? View.INVISIBLE : View.VISIBLE;
        for (View v : new View[]{bottom.modeSwitcher, bottom.thumbBtn, bottom.btnControlsDots}) {
            v.setEnabled(!recording);
            v.setVisibility(vis);
        }
        boolean keepFlip = recording
                && state.cameras() != null && state.cameras().front != null
                && (state.isDualCamActive()
                || (state.mode() == id.ginkgo.cinezoom.model.CaptureMode.VIDEO
                && settings.isFlipCameraWhileRecordingEnabled()));
        bottom.flipBtn.setEnabled(!recording || keepFlip);
        bottom.flipBtn.setVisibility((!recording || keepFlip) ? View.VISIBLE : View.INVISIBLE);
        top.formatPill.setEnabled(!recording);
        top.btnSettings.setEnabled(!recording);
    }

    // ---- panels: only one of the popovers and drawers is open at a time ----

    private static boolean shown(View v) {
        return v.getVisibility() == View.VISIBLE;
    }

    private static boolean close(View v) {
        if (!shown(v)) return false;
        v.setVisibility(View.GONE);
        return true;
    }

    public boolean isControlsOpen() { return shown(bottom.controlsPopover); }
    public boolean isLutDrawerOpen() { return shown(bottom.lutDrawer); }
    public boolean isProOpen() { return shown(bottom.proDrawer); }

    public boolean hasOpenPanel() {
        return shown(top.quickPopover) || shown(top.apertureDrawer) || isControlsOpen() || isLutDrawerOpen();
    }

    /** Closes popovers and the LUT drawer. The PRO drawer stays until toggled. */
    public boolean closePanels() {
        boolean changed = close(top.quickPopover);
        changed |= close(top.apertureDrawer);
        changed |= close(bottom.controlsPopover);
        changed |= close(bottom.lutDrawer);
        if (changed) {
            renderLutButton();
            scheduleGlassSync();
        }
        return changed;
    }

    public void toggleApertureDrawer() {
        boolean open = !shown(top.apertureDrawer);
        closePanels();
        top.apertureDrawer.setVisibility(open ? View.VISIBLE : View.GONE);
        scheduleGlassSync();
    }

    public void toggleControls() {
        close(top.quickPopover);
        close(top.apertureDrawer);
        boolean open = !isControlsOpen();
        if (open) {
            close(bottom.proDrawer);
            close(bottom.lutDrawer);
        }
        bottom.controlsPopover.setVisibility(open ? View.VISIBLE : View.GONE);
        bottom.post(this::syncGlass);
    }

    public void toggleQuickSettings() {
        close(bottom.controlsPopover);
        if (close(bottom.lutDrawer)) renderLutButton();
        top.quickPopover.setVisibility(shown(top.quickPopover) ? View.GONE : View.VISIBLE);
        top.post(this::syncGlass);
    }

    public void toggleLutDrawer(LutManager manager) {
        close(top.quickPopover);
        close(top.apertureDrawer);
        close(bottom.controlsPopover);
        close(bottom.proDrawer);
        boolean open = !isLutDrawerOpen();
        if (open) renderLutDrawer(manager);
        bottom.lutDrawer.setVisibility(open ? View.VISIBLE : View.GONE);
        renderLutButton();
        bottom.post(this::syncGlass);
    }

    public void openLutDrawer() {
        bottom.lutDrawer.setVisibility(View.VISIBLE);
        bottom.post(this::syncGlass);
    }

    public void toggleProDrawer() {
        boolean open = !isProOpen();
        closePanels();
        bottom.proDrawer.setVisibility(open ? View.VISIBLE : View.GONE);
        scheduleGlassSync();
    }

    public void closeProDrawer() {
        close(bottom.proDrawer);
    }

    // ---- settings sheet ----

    public boolean isSettingsOpen() {
        return settingsSheet != null && settingsSheet.getVisibility() == View.VISIBLE;
    }

    // ---- dialogs ----

    /** A new dialog; fill it and call show(). It replaces one that is still open. */
    public GlassDialog dialog(String title) {
        return new GlassDialog(getContext(), title, settings.getLiquidGlassTint(), new GlassDialog.Host() {
            @Override
            public void attach(GlassDialog shown) {
                if (dialog != null) removeView(dialog);
                dialog = shown;
                // Glass shows what is behind it, so nothing but the picture may be there
                setChromeVisible(false);
                if (settingsSheet != null) settingsSheet.setAlpha(0f);
                addView(shown, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                actions.onDialogChanged();
            }

            @Override
            public void detach(GlassDialog closed) {
                if (dialog != closed) return; // replaced in the meantime
                removeView(closed);
                dialog = null;
                if (settingsSheet != null) {
                    settingsSheet.setAlpha(1f);
                } else {
                    setChromeVisible(true);
                }
                scheduleGlassSync();
                actions.onDialogChanged();
            }

            @Override
            public void onMoved() {
                syncGlass();
            }
        });
    }

    public boolean isDialogOpen() {
        return dialog != null;
    }

    /** @return true when there was a dialog to close */
    public boolean dismissDialog() {
        if (dialog == null) return false;
        dialog.dismiss();
        return true;
    }

    View dialogCard() {
        return dialog != null ? dialog.card() : null;
    }

    private void setChromeVisible(boolean visible) {
        int vis = visible ? View.VISIBLE : View.INVISIBLE;
        top.setVisibility(vis);
        bottom.setVisibility(vis);
        gridOverlay.setVisibility(vis);
        focusOverlay.setVisibility(vis);
    }

    /** Hides the camera controls so nothing bleeds through behind the glass sheet. */
    public void showSettings(String version, DeviceCameras cameras, String lensSummary,
                             boolean hasCrashLog, boolean dualCamSupported,
                             SettingsGlassSheet.Callbacks callbacks) {
        removeSettings();
        setChromeVisible(false);
        int highRes = cameras != null && cameras.main != null && cameras.main.supportsHighResPhoto()
                ? cameras.main.photoMegapixels(true) : 0;
        settingsSheet = new SettingsGlassSheet(getContext(), settings, version, lensSummary,
                highRes, hasCrashLog, dualCamSupported, callbacks);
        addView(settingsSheet, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        settingsSheet.showAnimated(this::syncGlass);
        settingsSheet.post(this::syncGlass);
    }

    public void dismissSettings() {
        if (settingsSheet != null) settingsSheet.dismiss();
    }

    /** Called once the sheet's closing animation finished. */
    public void removeSettings() {
        if (settingsSheet == null) return;
        removeView(settingsSheet);
        settingsSheet = null;
        setChromeVisible(true);
    }

    public void setSettingsUpdateState(String label, int textColor, int progressPercent, String hint, boolean enabled) {
        if (settingsSheet != null) {
            settingsSheet.setUpdateState(label, textColor, progressPercent, hint, enabled);
        }
    }

    public void setCaptureConfirmListener(CaptureConfirmView.Listener listener) {
        captureConfirm.setListener(listener);
    }

    public void showCaptureConfirm(android.graphics.Bitmap preview, String caption) {
        closePanels();
        setChromeVisible(false);
        captureConfirm.show(preview, caption);
        syncGlass();
    }

    public void setCaptureConfirmSending() {
        captureConfirm.setSending();
    }

    public void hideCaptureConfirm() {
        captureConfirm.hide();
        setChromeVisible(true);
        scheduleGlassSync();
    }

    public boolean isCaptureConfirmShowing() {
        return captureConfirm.isShowing();
    }

    /** Simplifies bottom deck when launched by WhatsApp/Telegram for a single photo or video. */
    public void setExternalCaptureChrome(boolean external) {
        bottom.thumbBtn.setVisibility(external ? View.INVISIBLE : View.VISIBLE);
        bottom.modeSwitcher.setVisibility(external ? View.GONE : View.VISIBLE);
        scheduleGlassSync();
    }
}
