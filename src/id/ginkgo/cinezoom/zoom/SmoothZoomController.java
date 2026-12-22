package id.ginkgo.cinezoom.zoom;

import android.view.Choreographer;

import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Exponential zoom curve + critically damped spring animation at display refresh rate (60fps),
 * giving iPhone-like buttery zoom feel across 0.6x -> 1.0x -> 8.0x.
 */
public class SmoothZoomController implements Choreographer.FrameCallback {

    public interface Listener {
        /**
         * Called on every interpolated frame.
         * @param globalZoom Unified zoom in [minGlobalZoom, maxGlobalZoom] (e.g. 0.6f..8.0f)
         * @param wantUltrawide Whether globalZoom maps to ultrawide lens
         * @param lensZoomRatio Local zoom ratio to apply on active physical lens (>= 1.0f)
         */
        void onZoomUpdated(float globalZoom, boolean wantUltrawide, float lensZoomRatio);
    }

    private final Listener listener;
    private boolean hasUltrawide = false;
    private float ultrawideBase = 0.6f;
    private float minGlobalZoom = 1.0f;
    private float maxGlobalZoom = 8.0f;
    private boolean lockedToSingleLens = false;
    private boolean lockedLensIsUltrawide = false;

    private boolean activeLensIsUltrawide = false;
    private double currentLogZoom = 0.0; // ln(1.0) = 0.0
    private double targetLogZoom = 0.0;
    private double velocityLog = 0.0;

    private float presetStiffness = 165.0f; // Smooth iPhone-like progressive preset ramp (0.6->0.7->0.8->0.9->1.0)
    private boolean userDragging = false;
    private boolean awaitingUwSwap = false;
    private long uwSwapHoldStartMs = 0L;
    private long lastFrameNs = 0L;
    private boolean running = false;

    public SmoothZoomController(Listener listener) {
        this.listener = listener;
    }

    public void notifyLensSwapSettled() {
        awaitingUwSwap = false;
    }

    public void configure(boolean hasUltrawide, float ultrawideBase, float maxMainZoom) {
        this.hasUltrawide = hasUltrawide;
        this.ultrawideBase = ultrawideBase;
        this.minGlobalZoom = hasUltrawide ? ultrawideBase : 1.0f;
        this.maxGlobalZoom = Math.max(2.0f, maxMainZoom);
        clampTargets();
    }

    public void setZoomSpeedMode(int speedMode) {
        if (speedMode == AppSettings.ZOOM_SPEED_CINEMATIC) {
            this.presetStiffness = 28.0f;  // ~750ms silky cinematic ramp on preset taps
        } else {
            this.presetStiffness = 165.0f; // ~270ms progressive iPhone ramp on preset taps
        }
    }

    public void setUserDragging(boolean dragging) {
        this.userDragging = dragging;
    }

    public void setSingleLensLock(boolean locked, boolean isUltrawide) {
        this.lockedToSingleLens = locked;
        this.lockedLensIsUltrawide = isUltrawide;
        clampTargets();
    }

    public void setActiveLensIsUltrawide(boolean isUltrawide) {
        this.activeLensIsUltrawide = isUltrawide;
    }

    public float getMinAllowedZoom() {
        if (lockedToSingleLens) {
            return lockedLensIsUltrawide ? ultrawideBase : 1.0f;
        }
        return minGlobalZoom;
    }

    public float getMaxAllowedZoom() {
        if (lockedToSingleLens && lockedLensIsUltrawide) {
            return ultrawideBase * 6.0f;
        }
        return maxGlobalZoom;
    }

    public float getCurrentGlobalZoom() {
        return (float) Math.exp(currentLogZoom);
    }

    public float getTargetGlobalZoom() {
        return (float) Math.exp(targetLogZoom);
    }

    /** Normalized [0..1] position in exponential space for the curved wheel UI */
    public float zoomToProgress(float zoom) {
        float minZ = minGlobalZoom;
        float maxZ = maxGlobalZoom;
        float clamped = Math.max(minZ, Math.min(maxZ, zoom));
        double denom = Math.log(maxZ / minZ);
        if (denom <= 1e-6) return 0f;
        return (float) (Math.log(clamped / minZ) / denom);
    }

    public float progressToZoom(float progress) {
        float p = Math.max(0f, Math.min(1f, progress));
        float minZ = minGlobalZoom;
        float maxZ = maxGlobalZoom;
        return (float) (minZ * Math.pow(maxZ / minZ, p));
    }

    public void snapToZoom(float zoom) {
        float clamped = clampZoom(zoom);
        currentLogZoom = Math.log(clamped);
        targetLogZoom = currentLogZoom;
        velocityLog = 0.0;
        awaitingUwSwap = false;
        activeLensIsUltrawide = decideWantUltrawide(clamped);
        dispatchCurrent();
    }

    public void animateToZoom(float zoom) {
        float clamped = clampZoom(zoom);
        targetLogZoom = Math.log(clamped);
        if (clamped >= 0.99f) {
            awaitingUwSwap = false;
        }
        ensureRunning();
    }

    public void dragToZoom(float zoom) {
        userDragging = true;
        animateToZoom(zoom);
    }

    public void tapPresetZoom(float zoom) {
        userDragging = false;
        animateToZoom(zoom);
    }

    public void scaleByFactor(float scaleFactor) {
        if (scaleFactor <= 0.01f) return;
        userDragging = true;
        float nextTarget = getTargetGlobalZoom() * scaleFactor;
        animateToZoom(nextTarget);
    }

    public void stop() {
        awaitingUwSwap = false;
        if (running) {
            running = false;
            Choreographer.getInstance().removeFrameCallback(this);
        }
    }

    private void clampTargets() {
        float t = clampZoom(getTargetGlobalZoom());
        float c = clampZoom(getCurrentGlobalZoom());
        targetLogZoom = Math.log(t);
        currentLogZoom = Math.log(c);
    }

    private float clampZoom(float z) {
        return Math.max(getMinAllowedZoom(), Math.min(getMaxAllowedZoom(), z));
    }

    private boolean decideWantUltrawide(float globalZoom) {
        if (!hasUltrawide) return false;
        if (lockedToSingleLens) return lockedLensIsUltrawide;
        float target = getTargetGlobalZoom();
        if (activeLensIsUltrawide) {
            // Stay on ultrawide smoothly through 0.7x -> 0.8x -> 0.9x and hand off cleanly to Main at ~0.975x
            if (target >= 1.0f && globalZoom >= 0.975f) return false;
            return globalZoom < 0.99f;
        } else {
            // Switch into Ultrawide right at ~0.95x (0.9x) BEFORE dropping to 0.6x so 1x frame never shrinks tiny!
            if (target < 0.95f && globalZoom <= 0.985f) return true;
            return globalZoom < 0.94f;
        }
    }

    private void ensureRunning() {
        if (!running) {
            running = true;
            lastFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) return;
        if (lastFrameNs == 0L) {
            lastFrameNs = frameTimeNanos;
            Choreographer.getInstance().postFrameCallback(this);
            return;
        }

        double dt = (frameTimeNanos - lastFrameNs) / 1_000_000_000.0;
        lastFrameNs = frameTimeNanos;
        if (dt > 0.05) dt = 0.05; // clamp hitch

        if (awaitingUwSwap) {
            // Wait up to 420ms for Ultrawide's first live frame at 0.95x before smoothly gliding 0.9->0.8->0.7->0.6!
            if (android.os.SystemClock.uptimeMillis() - uwSwapHoldStartMs < 420L) {
                dispatchCurrent();
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            awaitingUwSwap = false;
        }

        // Silky critically damped tracking during active drags + cinematic/iPhone preset ramps
        double k = userDragging ? 520.0 : presetStiffness;
        double c = 2.0 * Math.sqrt(k);
        double disp = currentLogZoom - targetLogZoom;
        double accel = -k * disp - c * velocityLog;

        velocityLog += accel * dt;
        currentLogZoom += velocityLog * dt;

        boolean settled = Math.abs(currentLogZoom - targetLogZoom) < 0.0008
                && Math.abs(velocityLog) < 0.005;
        if (settled) {
            currentLogZoom = targetLogZoom;
            velocityLog = 0.0;
            running = false;
        }

        dispatchCurrent();

        if (running) {
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void dispatchCurrent() {
        float gZoom = clampZoom((float) Math.exp(currentLogZoom));
        boolean prevUw = activeLensIsUltrawide;
        boolean wantUw = decideWantUltrawide(gZoom);
        if (!prevUw && wantUw && !lockedToSingleLens && getTargetGlobalZoom() < 0.94f) {
            // Crossing 1.0x -> Ultrawide: snap handoff point to 0.95x and wait for live UW frame
            // so the 1x frame never shrinks down; once UW arrives, it glides 0.95 -> 0.9 -> 0.8 -> 0.7 -> 0.6!
            gZoom = Math.max(ultrawideBase, 0.95f);
            currentLogZoom = Math.log(gZoom);
            velocityLog = 0.0;
            awaitingUwSwap = true;
            uwSwapHoldStartMs = android.os.SystemClock.uptimeMillis();
        }
        activeLensIsUltrawide = wantUw;
        float localRatio = wantUw ? Math.max(1.0f, gZoom / ultrawideBase) : Math.max(1.0f, gZoom);
        if (listener != null) {
            listener.onZoomUpdated(gZoom, wantUw, localRatio);
        }
    }
}
