package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.widget.Toast;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.media.PhotoPostProcessor;
import id.ginkgo.cinezoom.media.pano.PanoramaStitcher;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.util.ProcessingNotifier;
import id.ginkgo.cinezoom.view.CameraScreenView;
import id.ginkgo.cinezoom.view.PanoramaGuideView;

/**
 * Runs a panorama sweep: locks exposure, feeds frames and the turn angle to the stitcher,
 * guides the user, and saves the result.
 */
public final class PanoramaController implements GlVideoEngine.FrameTap, SensorEventListener {
    private static final String TAG = "CineZoom.Panorama";
    /** Height of the frames that are stitched; the panorama is about as tall. */
    private static final int FRAME_H = 1440;
    private static final int FRAME_W = 810;
    private static final int MAX_WIDTH = 7200;

    private final Activity activity;
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;
    private final LutController luts;
    private final SensorManager sensors;
    private final Sensor gyroscope;
    private Runnable onSaved;

    private HandlerThread thread;
    private Handler worker;
    private volatile boolean sweeping = false;
    private volatile boolean busy = false;
    /** How far the camera has turned right since the start, in radians. */
    private volatile float turned = 0f;
    private long lastGyroNs = 0L;
    private PanoramaStitcher stitcher; // worker thread only
    private float focalEquivalent = 26f;

    public PanoramaController(Activity activity, AppSettings settings, CameraState state,
                              CameraScreenView view, CameraSession session, LutController luts) {
        this.activity = activity;
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
        this.luts = luts;
        this.sensors = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
        this.gyroscope = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
    }

    public void setOnSaved(Runnable onSaved) {
        this.onSaved = onSaved;
    }

    public void toggle() {
        if (sweeping) {
            stop();
        } else {
            start();
        }
    }

    private void start() {
        GlVideoEngine gl = session.gl();
        CameraProfile profile = state.selectedProfile();
        if (sweeping || gl == null || profile == null || !session.isSurfaceReady()) return;
        focalEquivalent = profile.equivalentFocalMm > 0f ? profile.equivalentFocalMm : 26f;
        // The long side of a 16:9 frame spans the width of a 4:3 sensor, 34.6 mm in 35mm terms
        float focalPx = FRAME_H * focalEquivalent / 34.6f;
        try {
            stitcher = new PanoramaStitcher(FRAME_W, FRAME_H, focalPx, MAX_WIDTH);
        } catch (OutOfMemoryError e) {
            toast("Memori tidak cukup untuk panorama");
            return;
        }
        thread = new HandlerThread("CineZoomPanorama");
        thread.start();
        worker = new Handler(thread.getLooper());
        turned = 0f;
        lastGyroNs = 0L;
        busy = false;
        sweeping = true;
        if (gyroscope != null) sensors.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME);
        // Constant exposure and white balance, otherwise the joins show as bands
        if (session.camera() != null) session.camera().setAeAfLock(true);

        state.setRecording(true);
        view.closePanels();
        view.setRecordingChrome(true, state);
        view.setRecordingTime("PANO");
        view.renderShutter(state);
        view.panoramaGuide().show(null, 0f, 0, "Geser pelan, jaga tetap sejajar");
        view.scheduleGlassSync();
        gl.setFrameTap(this, FRAME_W, FRAME_H);
    }

    /** Ends the sweep and saves what was captured. Safe to call when not sweeping. */
    public void stop() {
        if (!sweeping) return;
        sweeping = false;
        GlVideoEngine gl = session.gl();
        if (gl != null) gl.setFrameTap(null, 0, 0);
        sensors.unregisterListener(this);
        if (session.camera() != null) session.camera().setAeAfLock(false);

        state.setRecording(false);
        view.setRecordingChrome(false, state);
        view.renderShutter(state);
        view.panoramaGuide().reset();
        view.scheduleGlassSync();

        final PhotoPostProcessor.PhotoMeta meta = buildMeta();
        final PanoramaStitcher finished = stitcher;
        final HandlerThread done = thread;
        ProcessingNotifier.showPhotoProcessing(activity, "Menyimpan panorama…");
        worker.post(() -> {
            save(finished, meta);
            done.quitSafely();
        });
    }

    private PhotoPostProcessor.PhotoMeta buildMeta() {
        PhotoPostProcessor.PhotoMeta meta = new PhotoPostProcessor.PhotoMeta();
        meta.equivalentFocalMm = focalEquivalent;
        CameraProfile profile = state.selectedProfile();
        if (profile != null) meta.focalMm = profile.focalLength;
        if (session.camera() != null) {
            meta.iso = session.camera().meteredIso();
            meta.exposureNs = session.camera().meteredExposureNs();
        }
        meta.leicaFilter = settings.getLeicaFilter();
        meta.composedLutRgba = luts.composed();
        meta.leicaWatermark = settings.isLeicaWatermarkEnabled();
        meta.watermarkStyle = settings.getWatermarkStyle();
        return meta;
    }

    private void save(PanoramaStitcher finished, PhotoPostProcessor.PhotoMeta meta) {
        String errorMessage = null;
        try {
            PanoramaStitcher.Image image = finished.finish();
            if (image == null) {
                errorMessage = "Panorama terlalu pendek, geser lebih jauh";
            } else {
                Bitmap bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888);
                bitmap.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height);
                PhotoPostProcessor.savePanorama(activity, bitmap, meta);
            }
        } catch (Throwable e) {
            Log.e(TAG, "Saving the panorama failed", e);
            errorMessage = "Gagal menyimpan panorama";
        }
        ProcessingNotifier.clearPhotoProcessing(activity);
        final String err = errorMessage;
        activity.runOnUiThread(() -> {
            if (err != null) toast(err);
            if (onSaved != null) onSaved.run();
        });
    }

    // ==================== GlVideoEngine.FrameTap (GL thread) ====================

    @Override
    public boolean wantsFrame() {
        return sweeping && !busy;
    }

    @Override
    public void onFrame(byte[] rgba) {
        busy = true;
        final float angle = gyroscope != null ? turned : Float.NaN;
        final PanoramaStitcher current = stitcher;
        worker.post(() -> {
            try {
                PanoramaStitcher.Status status = current.add(topDown(rgba), angle);
                int[] strip = current.thumbnail(PanoramaGuideView.STRIP_WIDTH, PanoramaGuideView.STRIP_HEIGHT);
                float progress = current.progress();
                int direction = current.direction();
                activity.runOnUiThread(() -> {
                    if (!sweeping) return;
                    view.panoramaGuide().show(strip, progress, direction, hintFor(status));
                    if (status == PanoramaStitcher.Status.FULL) stop();
                });
            } catch (Throwable e) {
                Log.e(TAG, "Stitching failed", e);
            } finally {
                busy = false;
            }
        });
    }

    private static String hintFor(PanoramaStitcher.Status status) {
        switch (status) {
            case TOO_FAST: return "Terlalu cepat, mundur sedikit";
            case LOST: return "Gambar tidak terbaca, geser lebih pelan";
            default: return "Geser pelan, jaga tetap sejajar";
        }
    }

    private static int[] topDown(byte[] rgba) {
        int[] argb = new int[FRAME_W * FRAME_H];
        for (int y = 0; y < FRAME_H; y++) {
            int src = (FRAME_H - 1 - y) * FRAME_W * 4;
            for (int x = 0; x < FRAME_W; x++, src += 4) {
                argb[y * FRAME_W + x] = 0xFF000000 | ((rgba[src] & 0xFF) << 16)
                        | ((rgba[src + 1] & 0xFF) << 8) | (rgba[src + 2] & 0xFF);
            }
        }
        return argb;
    }

    // ==================== SensorEventListener ====================

    @Override
    public void onSensorChanged(SensorEvent event) {
        // Held in portrait, turning right is a negative rotation about the device's y axis
        if (lastGyroNs != 0L) turned -= event.values[1] * (event.timestamp - lastGyroNs) * 1e-9f;
        lastGyroNs = event.timestamp;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }
}
