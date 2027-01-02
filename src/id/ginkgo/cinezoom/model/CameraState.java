package id.ginkgo.cinezoom.model;

/**
 * What the camera screen is doing right now, plus the rules derived from it. Controllers
 * change it; views only read it.
 */
public final class CameraState {
    private final VideoPreferences prefs;
    private final SubjectState subject = new SubjectState();

    private DeviceCameras cameras;
    private CaptureMode mode = CaptureMode.VIDEO;
    private LensRole lens = LensRole.MAIN;
    private boolean front;
    private boolean dualCamSwapped;
    private boolean recording;
    private int deviceRotation;

    public CameraState(VideoPreferences prefs) {
        this.prefs = prefs;
    }

    public SubjectState subject() { return subject; }
    /** Null until the camera permission was granted and discovery ran. */
    public DeviceCameras cameras() { return cameras; }
    public CaptureMode mode() { return mode; }
    /** The rear lens in use while zooming: main, ultrawide or telephoto. */
    public LensRole lens() { return lens; }
    public boolean isFront() { return front && !isDualCamActive(); }
    public boolean isRecording() { return recording; }
    public int deviceRotation() { return deviceRotation; }

    public boolean isStillMode() { return mode.isStill(); }
    public boolean isPanorama() { return mode == CaptureMode.PANORAMA; }
    public boolean isBokehMode() { return mode.usesBokeh(); }

    /** True only when the device HAL reports concurrent Front + Rear streaming support. */
    public boolean supportsDualCam() {
        return cameras != null && cameras.main != null && cameras.front != null
                && cameras.halConcurrentFrontRear;
    }

    /** Simultaneous rear + front video mode (Video mode only, and only when HAL supports it). */
    public boolean isDualCamActive() {
        return mode == CaptureMode.VIDEO
                && prefs.isDualCamEnabled()
                && supportsDualCam();
    }

    /** True when the user tapped Flip in Dual Cam to put Front in the main/bottom frame. */
    public boolean isDualCamSwapped() { return dualCamSwapped && isDualCamActive(); }
    public void toggleDualCamSwap() { dualCamSwapped = !dualCamSwapped; }
    public void resetDualCamSwap() { dualCamSwapped = false; }

    public void setCameras(DeviceCameras cameras) { this.cameras = cameras; }
    public void setLens(LensRole lens) { this.lens = lens; }
    public void setRecording(boolean recording) { this.recording = recording; }
    public void setDeviceRotation(int degrees) { this.deviceRotation = degrees; }

    public void setMode(CaptureMode next) {
        mode = next;
        if (next == CaptureMode.MACRO || next == CaptureMode.PANORAMA) {
            front = false;
            lens = LensRole.MAIN;
        }
        if (next != CaptureMode.VIDEO) {
            dualCamSwapped = false;
        }
        subject.reset();
    }

    public void flipCamera() {
        front = !front;
        lens = LensRole.MAIN;
    }

    /** Macro mode with its own lens, as opposed to a 2x crop of the main camera. */
    public boolean usesMacroLens() {
        return mode == CaptureMode.MACRO && !isFront() && cameras != null && cameras.macroLens() != null;
    }

    public CameraProfile selectedProfile() {
        if (cameras == null) return null;
        if (isFront() && cameras.front != null) return cameras.front;
        if (usesMacroLens()) return cameras.macroLens();
        return cameras.profileFor(lens);
    }

    public ZoomPlan zoomPlan() {
        CameraProfile p = selectedProfile();
        if (p == null) return ZoomPlan.singleLens(8f);
        // A panorama is swept with the main lens at 1x
        if (isFront() || usesMacroLens() || mode == CaptureMode.PANORAMA) return ZoomPlan.singleLens(p.maxZoomRatio);
        CameraProfile main = cameras.main;
        if (mode == CaptureMode.MACRO) {
            return ZoomPlan.rear(1f, main.maxZoomRatio, 0f, 0f, 0f, 0f);
        }
        return ZoomPlan.rear(main.minZoomRatio, main.maxZoomRatio, cameras.ultrawideZoom,
                cameras.teleZoom, cameras.tele != null ? cameras.tele.maxZoomRatio : 0f,
                main.logicalTeleZoom);
    }

    private CameraProfile formatProfile() {
        if (cameras == null) return null;
        return isFront() ? cameras.front : cameras.main;
    }

    /** Judged on the main (or front) camera so 4K survives a lens switch. */
    public boolean supports4K() {
        CameraProfile p = formatProfile();
        return p != null && p.supports4KVideo;
    }

    public boolean supports60Fps() {
        CameraProfile p = formatProfile();
        return p != null && p.supports60Fps;
    }

    public boolean isEffective4K() {
        return !mode.isStill() && mode != CaptureMode.SLOMO && mode != CaptureMode.TIMELAPSE
                && mode != CaptureMode.PANORAMA && !isDualCamActive() && supports4K()
                && prefs.getVideoResolution() == AppSettings.RES_4K;
    }

    public int effectiveVideoFps() {
        if (mode == CaptureMode.SLOMO || mode == CaptureMode.TIMELAPSE || mode == CaptureMode.PANORAMA) {
            return AppSettings.FPS_30;
        }
        int wanted = prefs.getVideoFps();
        if (isDualCamActive()) {
            return wanted == AppSettings.FPS_24 ? AppSettings.FPS_24 : AppSettings.FPS_30;
        }
        if (isEffective4K()) {
            // 4K is kept at 24 or 30 fps.
            return wanted == AppSettings.FPS_24 ? AppSettings.FPS_24 : AppSettings.FPS_30;
        }
        if (wanted == AppSettings.FPS_60 && supports60Fps()) return AppSettings.FPS_60;
        if (wanted == AppSettings.FPS_24) return AppSettings.FPS_24;
        return AppSettings.FPS_30;
    }

    /**
     * In 4K the GPU zooms while the sensor stays at 1x, which avoids ISP stutter. Logical
     * multi-cameras are left to the HAL so their optical lenses still engage.
     */
    public boolean useGpuZoomOnMain() {
        return !isFront() && !mode.isStill() && isEffective4K()
                && cameras != null && cameras.main != null && !cameras.main.logicalMultiCamera;
    }
}
