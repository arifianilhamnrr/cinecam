package id.ginkgo.cinezoom.view;

import id.ginkgo.cinezoom.lut.LutManager;

/** Everything the user can ask for on the camera screen. Views report, controllers decide. */
public interface ScreenActions extends ProDrawerView.Listener {
    void onShutter();
    /** @return true when holding does something, so that letting go is no tap */
    boolean onShutterHeld();
    void onShutterReleased();
    void onFlipCamera();
    void onOpenGallery();
    void onModeSelected(int modeIndex);

    void onFormatPill();
    void onApertureToggle();
    void onControlsToggle();
    void onLutToggle();
    void onSettings();

    void onFlashCycle();
    void onTimerCycle();
    void onAspectOrResolutionToggle();
    void onGridToggle();
    void onLevelToggle();
    void onProToggle();
    void onLivePhotoToggle();
    void onDualCamLayoutToggle();

    void onStyleSelected(int style);
    void onApertureChanged(float fStop);
    void onSlowMoSelected(int factor);
    void onTimeLapseSelected(int speed);
    void onExposureBlendSelected(int blend);
    void onDoubleExposureReset();
    void onZoomSpeedSelected(int speed);
    void onResolutionSelected(int resolution);
    void onFpsSelected(int fps);
    void onStabilizationSelected(int mode);

    void onDialogChanged();

    void onOpenCode();
    void onCodeDetails();

    void onUnlockAeAf();
    void onReleaseTapFocus();

    void onZoomPreset(float zoom);
    void onZoomDragged(float zoom);
    void onLayoutChanged();

    void onLutStackChanged(String lut1Id, int intensity1, String lut2Id, int intensity2);
    void onImportLut();
    void onDeleteLut(LutManager.LutEntry entry);
}
