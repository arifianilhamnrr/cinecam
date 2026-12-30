package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.CaptureMode;
import id.ginkgo.cinezoom.scan.CodeReader;
import id.ginkgo.cinezoom.scan.ScannedCode;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Looks for QR codes and barcodes in Photo mode and offers to open what it finds. */
public final class ScanController implements GlVideoEngine.FrameTap {
    private static final int FRAME_W = 720;
    private static final long PAUSE_MS = 150L;
    /** The frame goes soon after the code is lost, the button stays long enough to tap. */
    private static final long FRAME_LINGER_MS = 1000L;
    private static final long BUTTON_LINGER_MS = 3000L;

    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final CodeOpener opener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideFrame;
    private final Runnable hideButton;

    private volatile boolean running = false;
    private volatile boolean busy = false;
    private volatile Handler worker;
    private volatile long nextFrameMs = 0L;
    private byte[] pixels;         // handed back and forth, guarded by busy
    private GlVideoEngine tapped;
    private HandlerThread thread;
    private int frameH = 0;
    private volatile ScannedCode current;

    public ScanController(Activity activity, AppSettings settings, CameraState state, CameraScreenView view,
                          CameraSession session) {
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
        this.opener = new CodeOpener(activity, view);
        hideFrame = () -> view.renderCodeFrame(null);
        hideButton = this::forget;
    }

    /** Starts or stops scanning, whichever fits the current mode and settings. */
    public void sync() {
        GlVideoEngine gl = session.gl();
        View viewfinder = view.viewfinder();
        boolean shouldRun = state.mode() == CaptureMode.PHOTO
                && settings.isCodeScanEnabled()
                && gl != null
                && session.isSurfaceReady()
                && !view.isSettingsOpen()
                && !view.isDialogOpen()
                && viewfinder.getWidth() > 0 && viewfinder.getHeight() > 0;
        if (!shouldRun) {
            stop();
            return;
        }
        int height = FRAME_W * viewfinder.getHeight() / viewfinder.getWidth();
        if (running && tapped == gl && frameH == height) return;
        stop();
        frameH = height;
        thread = new HandlerThread("CineZoomCodes", Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        final CodeReader reader = new CodeReader();
        final byte[] luma = new byte[FRAME_W * height];
        worker = new Handler(thread.getLooper(), message -> {
            read(reader, luma, height, (byte[]) message.obj);
            return true;
        });
        pixels = null;
        busy = false;
        running = true;
        tapped = gl;
        gl.setViewfinderTap(this, FRAME_W, height);
    }

    public void stop() {
        if (!running) return;
        running = false;
        tapped.setFrameTap(null, 0, 0);
        tapped = null;
        thread.quitSafely();
        thread = null;
        forget();
    }

    // ==================== Frames ====================

    @Override
    public boolean wantsFrame() {
        return running && !busy && SystemClock.uptimeMillis() >= nextFrameMs;
    }

    @Override
    public byte[] buffer(int size) {
        byte[] reused = pixels;
        return reused != null && reused.length == size ? reused : new byte[size];
    }

    @Override
    public void onFrame(byte[] rgba) {
        pixels = rgba;
        busy = true;
        Handler target = worker;
        if (!target.sendMessage(target.obtainMessage(0, rgba))) busy = false;
    }

    private void read(CodeReader reader, byte[] luma, int height, byte[] rgba) {
        long started = SystemClock.uptimeMillis();
        try {
            if (rgba.length != FRAME_W * height * 4) return; // from before the viewfinder was resized
            for (int y = 0; y < height; y++) {
                int from = (height - 1 - y) * FRAME_W * 4; // OpenGL starts at the bottom
                int to = y * FRAME_W;
                for (int x = 0; x < FRAME_W; x++, from += 4) {
                    luma[to + x] = (byte) (((rgba[from] & 0xFF) + 2 * (rgba[from + 1] & 0xFF)
                            + (rgba[from + 2] & 0xFF)) >> 2);
                }
            }
            CodeReader.Detection found = reader.read(luma, FRAME_W, height);
            if (found != null) {
                // Understand the content here, off the main thread
                ScannedCode known = current;
                ScannedCode code = known != null && known.text.equals(found.text)
                        ? known : ScannedCode.of(found.text, found.format);
                mainHandler.post(() -> show(code, found.corners));
            }
        } finally {
            // Rest at least as long as it took, so a slow phone stays cool
            long now = SystemClock.uptimeMillis();
            nextFrameMs = now + Math.max(PAUSE_MS, now - started);
            busy = false;
        }
    }

    // ==================== Screen ====================

    private void show(ScannedCode code, float[] corners) {
        if (!running) return;
        if (state.isFront() && settings.isMirrorFrontPhotoEnabled()) {
            for (int i = 0; i < corners.length; i += 2) corners[i] = 1f - corners[i];
        }
        boolean isNew = current == null || !current.text.equals(code.text);
        current = code;
        view.renderCodeFrame(corners);
        if (isNew) view.showCodeButton(code.label);
        mainHandler.removeCallbacks(hideFrame);
        mainHandler.removeCallbacks(hideButton);
        mainHandler.postDelayed(hideFrame, FRAME_LINGER_MS);
        mainHandler.postDelayed(hideButton, BUTTON_LINGER_MS);
    }

    private void forget() {
        mainHandler.removeCallbacks(hideFrame);
        mainHandler.removeCallbacks(hideButton);
        current = null;
        view.renderCodeFrame(null);
        view.hideCodeButton();
    }

    public void openCurrent() {
        if (current != null) opener.open(current);
    }

    public void showCurrentDetails() {
        if (current != null) opener.showDetails(current);
    }
}
