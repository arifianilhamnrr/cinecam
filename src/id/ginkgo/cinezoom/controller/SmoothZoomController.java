package id.ginkgo.cinezoom.controller;

import android.view.Choreographer;

import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.LensRole;
import id.ginkgo.cinezoom.model.ZoomLensSelector;
import id.ginkgo.cinezoom.model.ZoomPlan;

/**
 * Exponential zoom curve + critically damped spring animation at display refresh rate (60fps),
 * giving iPhone-like buttery zoom feel across 0.6x -> 1.0x -> 8.0x.
 */
public class SmoothZoomController implements Choreographer.FrameCallback {

    public interface Listener {
        /**
         * Called on every interpolated frame.
         * @param globalZoom    unified zoom, e.g. 0.6x..8x
         * @param lens          physical camera that should be showing this zoom
         * @param lensZoomRatio zoom to apply on that camera
         */
        void onZoomUpdated(float globalZoom, LensRole lens, float lensZoomRatio);

        /** Requests an immediate Main ISP zoom target (e.g. pre-draining 2x -> 1x on frame 0). */
        default void onMainIspTarget(float targetMainIspZoom) {}
    }

    public interface DeliveredZoomSource {
        /** Returns the actual optical ISP zoom on the current delivered Main camera frame. */
        float getDeliveredZoom();
    }

    private final Listener listener;
    private DeliveredZoomSource deliveredZoomSource;
    private ZoomPlan plan = ZoomPlan.singleLens(8.0f);
    private boolean lockedToSingleLens = false;
    private LensRole lockedLens = LensRole.MAIN;

    private LensRole activeLens = LensRole.MAIN;
    private double currentLogZoom = 0.0; // ln(1.0) = 0.0
    private double targetLogZoom = 0.0;
    private double velocityLog = 0.0;

    private float presetStiffness = 165.0f; // Smooth iPhone-like progressive preset ramp (0.6->0.7->0.8->0.9->1.0)
    private boolean userDragging = false;
    private boolean crossingLensBoundary = false;
    private boolean instantUwSwapReady = false;
    private boolean awaitingUwSwap = false;
    private long uwSwapHoldStartMs = 0L;
    private boolean awaitingMainIspDrain = false;
    private long mainDrainStartMs = 0L;
    private boolean awaitingPreZoomOutDrain = false;
    private float preDrainTargetIsp = 1.0f;
    private long preDrainStartMs = 0L;
    private long lastFrameNs = 0L;
    private boolean running = false;

    public SmoothZoomController(Listener listener) {
        this.listener = listener;
    }

    /** Supplies the live delivered Main ISP zoom so zoom-out waits cleanly for ISP 1.0x delivery. */
    public void setDeliveredZoomSource(DeliveredZoomSource source) {
        this.deliveredZoomSource = source;
    }

    public boolean isAnimating() {
        return running || awaitingPreZoomOutDrain || awaitingMainIspDrain || awaitingUwSwap;
    }

    public boolean isUserDragging() {
        return userDragging;
    }

    /** When true, the companion lens is already streaming live so 1x -> 0.6x never pauses to wait. */
    public void setInstantUwSwapReady(boolean ready) {
        this.instantUwSwapReady = ready;
        if (ready) {
            this.awaitingUwSwap = false;
        }
    }

    public void notifyLensSwapSettled() {
        awaitingUwSwap = false;
    }

    public void configure(ZoomPlan plan) {
        this.plan = plan;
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
        boolean wasDragging = this.userDragging;
        this.userDragging = dragging;
        if (dragging) {
            crossingLensBoundary = false;
            awaitingPreZoomOutDrain = false;
        } else if (wasDragging && !running) {
            // Finger lifted after manual zoom: commit native ISP sharpness at the settled zoom
            dispatchCurrent();
        }
    }

    public void setSingleLensLock(boolean locked, LensRole lens) {
        this.lockedToSingleLens = locked;
        this.lockedLens = lens;
        clampTargets();
    }

    public void setActiveLens(LensRole lens) {
        this.activeLens = lens;
    }

    public float getMinAllowedZoom() {
        if (lockedToSingleLens) {
            // A locked main camera can still go below 1x when it zooms to its own ultrawide.
            if (lockedLens == LensRole.MAIN) return plan.ultrawideZoom > 0f ? 1.0f : plan.min;
            return plan.baseZoom(lockedLens);
        }
        return plan.min;
    }

    public float getMaxAllowedZoom() {
        if (lockedToSingleLens && lockedLens == LensRole.ULTRAWIDE) {
            return plan.ultrawideZoom * 6.0f;
        }
        return plan.max;
    }

    public float getCurrentGlobalZoom() {
        return (float) Math.exp(currentLogZoom);
    }

    public float getTargetGlobalZoom() {
        return (float) Math.exp(targetLogZoom);
    }

    public void snapToZoom(float zoom) {
        float clamped = clampZoom(zoom);
        currentLogZoom = Math.log(clamped);
        targetLogZoom = currentLogZoom;
        velocityLog = 0.0;
        awaitingUwSwap = false;
        awaitingMainIspDrain = false;
        awaitingPreZoomOutDrain = false;
        crossingLensBoundary = false;
        activeLens = selectLens(clamped);
        dispatchCurrent();
    }

    public void animateToZoom(float zoom) {
        float clamped = clampZoom(zoom);
        targetLogZoom = Math.log(clamped);
        if (clamped >= 0.99f) {
            awaitingUwSwap = false;
            awaitingMainIspDrain = false;
        }
        ensureRunning();
    }

    public void dragToZoom(float zoom) {
        userDragging = true;
        crossingLensBoundary = false;
        awaitingPreZoomOutDrain = false;
        animateToZoom(zoom);
    }

    public void tapPresetZoom(float zoom) {
        userDragging = false;
        float cur = getCurrentGlobalZoom();
        float tgt = clampZoom(zoom);
        crossingLensBoundary = !lockedToSingleLens && plan.ultrawideZoom > 0f
                && ((cur < 0.99f && tgt >= 0.99f) || (cur >= 0.99f && tgt < 0.99f));
        awaitingPreZoomOutDrain = false;
        // When zooming OUT on Main (e.g. 2x -> 1x or 2x -> 0.6x) while ISP is cropped > target,
        // pre-request the wide ISP target immediately on frame 0 and hold ~66-110ms invisibly
        // (GPU bridge keeps visual at 2.0x!) so the entire zoom-out runs at pure 60fps on GPU!
        if (activeLens == LensRole.MAIN && deliveredZoomSource != null) {
            float desiredIsp = Math.max(1.0f, tgt);
            float delivered = deliveredZoomSource.getDeliveredZoom();
            if (delivered > desiredIsp + 0.12f) {
                preDrainTargetIsp = desiredIsp;
                awaitingPreZoomOutDrain = true;
                preDrainStartMs = android.os.SystemClock.uptimeMillis();
                velocityLog = 0.0;
                if (listener != null) {
                    listener.onMainIspTarget(desiredIsp);
                }
            }
        }
        animateToZoom(tgt);
    }

    public void scaleByFactor(float scaleFactor) {
        if (scaleFactor <= 0.01f) return;
        userDragging = true;
        crossingLensBoundary = false;
        awaitingPreZoomOutDrain = false;
        float nextTarget = getTargetGlobalZoom() * scaleFactor;
        animateToZoom(nextTarget);
    }

    public void stop() {
        awaitingUwSwap = false;
        awaitingMainIspDrain = false;
        awaitingPreZoomOutDrain = false;
        crossingLensBoundary = false;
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

    private LensRole selectLens(float globalZoom) {
        if (lockedToSingleLens) return lockedLens;
        return ZoomLensSelector.select(plan, activeLens, globalZoom, getTargetGlobalZoom());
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

        if (awaitingPreZoomOutDrain) {
            // Wait up to 115ms (2-3 frames) at current zoom until Main ISP delivers the wide target frame;
            // GPU bridge keeps the visual steady, then the entire 2x -> 1x / 0.6x glides at 60fps with zero stutter!
            float delivered = deliveredZoomSource != null ? deliveredZoomSource.getDeliveredZoom() : 1.0f;
            if (delivered > preDrainTargetIsp + 0.12f
                    && (android.os.SystemClock.uptimeMillis() - preDrainStartMs) < 115L) {
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            awaitingPreZoomOutDrain = false;
        }

        if (awaitingMainIspDrain) {
            // Safety fallback: hold briefly at 1.0x if Main ISP still hasn't reached ~1.0x before UW handoff
            float delivered = deliveredZoomSource != null ? deliveredZoomSource.getDeliveredZoom() : 1.0f;
            if (delivered > 1.12f && (android.os.SystemClock.uptimeMillis() - mainDrainStartMs) < 150L) {
                if (listener != null) {
                    listener.onZoomUpdated(1.0f, LensRole.MAIN, 1.0f);
                }
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            awaitingMainIspDrain = false;
        }

        if (awaitingUwSwap) {
            // Wait up to 420ms for Ultrawide's first live frame at 0.95x before smoothly gliding 0.9->0.8->0.7->0.6!
            if (android.os.SystemClock.uptimeMillis() - uwSwapHoldStartMs < 420L) {
                dispatchCurrent();
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            awaitingUwSwap = false;
        }

        // Silky critically damped tracking: soften preset taps crossing 0.6x <-> 1x (~340ms)
        // so the 210ms parallax-aligned crossfade melts seamlessly inside the zoom motion.
        double presetK = (crossingLensBoundary && presetStiffness > 105.0f) ? 105.0 : presetStiffness;
        double k = userDragging ? 520.0 : presetK;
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
            crossingLensBoundary = false;
            running = false;
        }

        dispatchCurrent();

        if (running) {
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void dispatchCurrent() {
        float gZoom = clampZoom((float) Math.exp(currentLogZoom));
        LensRole previous = activeLens;
        LensRole lens = selectLens(gZoom);
        if (previous == LensRole.MAIN && lens == LensRole.ULTRAWIDE && !lockedToSingleLens
                && getTargetGlobalZoom() < 0.95f && deliveredZoomSource != null
                && !awaitingMainIspDrain && deliveredZoomSource.getDeliveredZoom() > 1.12f) {
            // Main's Camera2 ISP pipeline is still draining from 2x+: hold cleanly at 1.0x until it lands near 1.0x!
            gZoom = 1.0f;
            currentLogZoom = 0.0;
            velocityLog = 0.0;
            lens = LensRole.MAIN;
            awaitingMainIspDrain = true;
            mainDrainStartMs = android.os.SystemClock.uptimeMillis();
            ensureRunning();
        } else if (previous == LensRole.ULTRAWIDE && lens == LensRole.MAIN && !lockedToSingleLens
                && !instantUwSwapReady && getTargetGlobalZoom() > 1.05f) {
            // Single-camera fallback (e.g. if HAL rejected concurrent in 4K/60fps): hold cleanly at 1.0x until
            // Main's first frame arrives so we never stretch a frozen 0.6x snapshot to blurry 3.33x mush!
            gZoom = 1.0f;
            currentLogZoom = 0.0;
            velocityLog = 0.0;
            awaitingUwSwap = true;
            uwSwapHoldStartMs = android.os.SystemClock.uptimeMillis();
        } else if (previous != LensRole.ULTRAWIDE && lens == LensRole.ULTRAWIDE && !lockedToSingleLens
                && !instantUwSwapReady
                && getTargetGlobalZoom() < 0.94f) {
            // Crossing 1.0x -> Ultrawide (single-camera mode): snap handoff point to 0.95x and wait for live UW frame
            // so the 1x frame never shrinks down; once UW arrives, it glides 0.95 -> 0.9 -> 0.8 -> 0.7 -> 0.6!
            gZoom = Math.max(plan.ultrawideZoom, 0.95f);
            currentLogZoom = Math.log(gZoom);
            velocityLog = 0.0;
            awaitingUwSwap = true;
            uwSwapHoldStartMs = android.os.SystemClock.uptimeMillis();
        }
        activeLens = lens;
        if (listener != null) {
            listener.onZoomUpdated(gZoom, lens, plan.localZoom(lens, gZoom));
        }
    }
}
