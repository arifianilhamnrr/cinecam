package id.ginkgo.cinezoom.gl;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

/**
 * Feeds the motion sensors to the {@link VideoStabilizer} and brings sensor and camera times
 * together. Also knows the horizon tilt and the light direction for the glass.
 */
public class GyroStabilizer implements SensorEventListener {
    private static final String TAG = "CineZoom.Gyro";
    private static final int GYRO_PERIOD_US = 5000; // the fastest allowed without a permission
    /** Used when the camera does not say how long it takes to read all rows. */
    private static final long TYPICAL_READOUT_NS = 20_000_000L;

    private final SensorManager sensorManager;
    private final Sensor gyroSensor;
    private final Sensor accelSensor;
    private final VideoStabilizer stabilizer = new VideoStabilizer();
    private final VideoStabilizer.Optics optics = new VideoStabilizer.Optics(); // GL thread only

    /** Tries per lens and app start; a scene full of movement cannot be used. */
    private static final int CALIBRATION_TRIES = 5;

    private final SharedPreferences found;
    // GL thread only
    private String lensKey = "";
    private GyroCalibrator calibrator;
    private int triesLeft = 0;
    private long middleNs = 0L;
    private long offsetNs = 0L;
    private volatile String solved;

    private HandlerThread thread;
    private Handler handler;
    private volatile boolean eisActive = false;
    private volatile float[] affine = VideoStabilizer.identity();

    private volatile long exposureNs = 10_000_000L;
    private volatile long readoutNs = TYPICAL_READOUT_NS;
    private volatile float equivalentFocalMm = 26f;
    private volatile float cameraZoom = 1f;

    /** Focus of the latest frames, to be matched with the pictures by time. */
    private final long[] focusTimes = new long[8];
    private final float[] focusSizes = new float[8];
    private int focusCount = 0;

    private long lastTurnTs = 0L;
    private volatile float turnX = 0f;
    private volatile float turnY = 0f;
    private volatile float turnSpeed = 0f;
    private volatile float horizonDegrees = 0f;
    private volatile float lightDirX = -0.58f;
    private volatile float lightDirY = -0.81f;

    public GyroStabilizer(Context context) {
        found = context.getSharedPreferences("gyro_calibration", Context.MODE_PRIVATE);
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        gyroSensor = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) : null;
        accelSensor = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
    }

    public boolean hasGyroscope() {
        return gyroSensor != null;
    }

    /** Rotation about the phone's x and y axes in radians since some fixed moment. */
    public float[] turned() {
        return new float[]{turnX, turnY};
    }

    /** False while the phone moves so fast that the picture blurs. */
    public boolean isCalm() {
        return turnSpeed < 0.25f;
    }

    public void start() {
        if (thread != null || sensorManager == null) return;
        reset();
        // A thread of its own, so that a busy screen never delays the readings
        thread = new HandlerThread("CineZoomSensors", Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        handler = new Handler(thread.getLooper());
        if (gyroSensor != null) sensorManager.registerListener(this, gyroSensor, GYRO_PERIOD_US, handler);
        if (accelSensor != null) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI, handler);
        }
    }

    public void stop() {
        if (thread == null) return;
        sensorManager.unregisterListener(this);
        thread.quitSafely();
        thread = null;
        reset();
    }

    public void setEisActive(boolean active) {
        boolean next = active && hasGyroscope();
        if (next == eisActive) return;
        eisActive = next;
        reset();
    }

    public boolean isEisActive() {
        return eisActive;
    }

    private void reset() {
        stabilizer.reset();
        affine = VideoStabilizer.identity();
    }

    /**
     * What the camera reports with every frame.
     *
     * @param readoutNs time to read the whole sensor, 0 when unknown
     * @param focalMm   35 mm equivalent of the lens
     * @param zoom      magnification by the camera itself
     */
    public void setCameraTiming(long exposureNs, long readoutNs, float focalMm, float zoom) {
        this.exposureNs = exposureNs;
        this.readoutNs = readoutNs > 0L ? readoutNs : TYPICAL_READOUT_NS;
        this.equivalentFocalMm = focalMm;
        this.cameraZoom = zoom;
    }

    /**
     * Where the lens stood for a frame.
     *
     * @param diopters   focus distance as the camera reports it
     * @param calibrated false when that is only a rough number
     */
    public void setFocus(long timestampNs, float focalMm, float diopters, boolean calibrated) {
        float size = VideoStabilizer.Optics.breathing(focalMm, diopters);
        if (!calibrated) size = 1f + (size - 1f) * 0.7f;
        synchronized (focusTimes) {
            int at = focusCount++ % focusTimes.length;
            focusTimes[at] = timestampNs;
            focusSizes[at] = size;
        }
    }

    /** Magnification of a frame; one frame ahead is guessed when its report is not here yet. */
    private float breathAt(long timestampNs) {
        synchronized (focusTimes) {
            if (focusCount == 0) return 1f;
            int length = focusTimes.length;
            for (int i = 1; i <= Math.min(focusCount, length); i++) {
                int at = (focusCount - i) % length;
                if (Math.abs(focusTimes[at] - timestampNs) < 2_000_000L) return focusSizes[at];
            }
            float last = focusSizes[(focusCount - 1) % length];
            if (focusCount < 2) return last;
            float step = last - focusSizes[(focusCount - 2) % length];
            return last + Math.max(-0.01f, Math.min(0.01f, step));
        }
    }

    /** Works out the correction for the camera frame that is about to be drawn; GL thread. */
    void onFrame(long timestampNs, float[] textureMatrix, boolean front, int streamW, int streamH, float gpuZoom) {
        if (!eisActive) return;
        if (solved != null) { // take over what the calibration found
            if (solved.equals(lensKey)) {
                useCalibrationOf(lensKey);
                triesLeft = 0;
            }
            solved = null;
        }
        float tall = Math.max(streamW, streamH) / (float) Math.max(1, Math.min(streamW, streamH));
        String key = (front ? "front " : "rear ") + Math.round(equivalentFocalMm) + "mm " + streamW + "x" + streamH;
        if (!key.equals(lensKey)) useCalibrationOf(key);
        optics.setLens((equivalentFocalMm > 5f ? equivalentFocalMm : 26f) * cameraZoom, tall);
        optics.setTextureMatrix(textureMatrix, front);
        optics.gpuZoom = gpuZoom;
        optics.breath = breathAt(timestampNs);
        // A wide stream leaves out rows above and below, which are still read
        optics.readoutSec = readoutNs * 1e-9f * Math.min(1f, (4f / 3f) / tall);
        middleNs = sinceBoot(timestampNs) + (exposureNs + readoutNs) / 2;
        affine = stabilizer.frame(middleNs + offsetNs, optics);
    }

    // ---- calibration, GL thread ----

    private void useCalibrationOf(String key) {
        lensKey = key;
        calibrator = null;
        triesLeft = CALIBRATION_TRIES;
        offsetNs = found.getLong(key + " offset", 0L);
        optics.scaleX = found.getFloat(key + " x", 1f);
        optics.scaleY = found.getFloat(key + " y", 1f);
    }

    /** True when a small copy of the current frame would help to match picture and gyroscope. */
    boolean wantsSample() {
        return eisActive && triesLeft > 0 && stabilizer.isMoving(middleNs);
    }

    /** @param rgba the whole stream, {@link GyroCalibrator#WIDTH} x {@link GyroCalibrator#HEIGHT}, bottom up */
    void onSample(byte[] rgba) {
        if (calibrator == null) calibrator = new GyroCalibrator();
        calibrator.add(rgba, middleNs);
        if (!calibrator.isReady()) return;
        triesLeft--;
        final GyroCalibrator full = calibrator;
        calibrator = null;
        final String key = lensKey;
        final VideoStabilizer.History history = stabilizer.copyHistory();
        final VideoStabilizer.Optics plain = optics.uncorrected();
        Handler worker = handler;
        if (worker == null) return;
        worker.post(() -> {
            GyroCalibrator.Result result = full.solve(history, plain);
            Log.i(TAG, key + ": " + (result == null ? "no clear match" : "offset " + result.offsetNs / 1000
                    + " us, scale " + result.scaleX + " / " + result.scaleY));
            if (result == null) return;
            found.edit().putLong(key + " offset", result.offsetNs)
                    .putFloat(key + " x", result.scaleX).putFloat(key + " y", result.scaleY).apply();
            solved = key;
        });
    }

    /** See {@link VideoStabilizer#frame}; no change while stabilization is off. */
    float[] affine() {
        return eisActive ? affine : VideoStabilizer.identity();
    }

    public float getCropScale() {
        return eisActive ? VideoStabilizer.CROP : 1.0f;
    }

    /**
     * Sensors and cameras count either all time since boot or only the time awake, depending on
     * the phone. Whichever clock was at this value a moment ago is the right one.
     */
    static long sinceBoot(long timestampNs) {
        long boot = SystemClock.elapsedRealtimeNanos();
        long awake = System.nanoTime();
        boolean isAwakeTime = Math.abs(awake - timestampNs) < Math.abs(boot - timestampNs);
        return isAwakeTime ? timestampNs + (boot - awake) : timestampNs;
    }

    /** Horizon tilt in degrees relative to nearest 90-degree orientation */
    public float getHorizonDegrees() {
        return horizonDegrees;
    }

    /** Normalized 2D light direction driven by phone tilt for QWEA0 Liquid Glass specular rims */
    public float getLightDirX() {
        return lightDirX;
    }

    public float getLightDirY() {
        return lightDirY;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            if (lastTurnTs != 0L && event.timestamp - lastTurnTs < 100_000_000L) {
                float step = (event.timestamp - lastTurnTs) * 1e-9f;
                turnX += event.values[0] * step;
                turnY += event.values[1] * step;
            }
            lastTurnTs = event.timestamp;
            turnSpeed = turnSpeed * 0.9f + 0.1f * (float) Math.hypot(event.values[0], event.values[1]);
            if (eisActive) {
                stabilizer.addGyro(sinceBoot(event.timestamp), event.values[0], event.values[1], event.values[2]);
            }
        } else if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            float ax = event.values[0];
            float ay = event.values[1];
            double angle = Math.toDegrees(Math.atan2(ax, ay));
            while (angle > 45.0) angle -= 90.0;
            while (angle < -45.0) angle += 90.0;
            horizonDegrees = horizonDegrees * 0.8f + (float) angle * 0.2f;

            // Smooth tilt-reactive top-left biased light direction (QWEA0 Liquid Glass sensor highlight)
            float tx = -0.55f - clamp(ax / 14.0f, -0.45f, 0.45f);
            float ty = -0.80f + clamp((ay - 7.0f) / 16.0f, -0.35f, 0.35f);
            float len = (float) Math.hypot(tx, ty);
            if (len > 0.01f) {
                lightDirX = lightDirX * 0.86f + (tx / len) * 0.14f;
                lightDirY = lightDirY * 0.86f + (ty / len) * 0.14f;
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
