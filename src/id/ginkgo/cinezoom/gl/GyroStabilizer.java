package id.ginkgo.cinezoom.gl;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * Lightweight high-pass gyroscope stabilizer (for GPU crop EIS when hardware EIS is unavailable)
 * plus horizon leveler tilt angle.
 */
public class GyroStabilizer implements SensorEventListener {
    private static final float MAX_SHIFT = 0.065f; // max UV shift within ~10-12% crop margin
    private static final float MAX_ROLL_RAD = (float) Math.toRadians(3.5);
    private static final float GAIN_XY = 0.38f;
    private static final float GAIN_ROLL = 0.45f;
    private static final float DECAY_TAU_SEC = 0.16f; // fast settle so panning feels natural

    private final SensorManager sensorManager;
    private final Sensor gyroSensor;
    private final Sensor accelSensor;

    private boolean registered = false;
    private volatile boolean eisActive = false;

    private long lastGyroTs = 0L;
    private long lastTurnTs = 0L;
    private volatile float turnX = 0f;
    private volatile float turnY = 0f;
    private float hpPitch = 0f; // vertical shake
    private float hpYaw = 0f;   // horizontal shake
    private float hpRoll = 0f;  // rotational shake

    private volatile float shiftX = 0f;
    private volatile float shiftY = 0f;
    private volatile float rollRad = 0f;
    private volatile float horizonDegrees = 0f;
    private volatile float lightDirX = -0.58f;
    private volatile float lightDirY = -0.81f;

    public GyroStabilizer(Context context) {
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

    public void start() {
        if (registered || sensorManager == null) return;
        lastGyroTs = 0L;
        reset();
        if (gyroSensor != null) {
            sensorManager.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_FASTEST);
        }
        if (accelSensor != null) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI);
        }
        registered = true;
    }

    public void stop() {
        if (!registered || sensorManager == null) return;
        sensorManager.unregisterListener(this);
        registered = false;
        reset();
    }

    public void setEisActive(boolean active) {
        this.eisActive = active && hasGyroscope();
        if (!this.eisActive) {
            reset();
        }
    }

    public boolean isEisActive() {
        return eisActive;
    }

    public void reset() {
        hpPitch = 0f;
        hpYaw = 0f;
        hpRoll = 0f;
        shiftX = 0f;
        shiftY = 0f;
        rollRad = 0f;
    }

    public float getShiftX() {
        return eisActive ? shiftX : 0f;
    }

    public float getShiftY() {
        return eisActive ? shiftY : 0f;
    }

    public float getRollRad() {
        return eisActive ? rollRad : 0f;
    }

    public float getCropScale() {
        return eisActive ? 1.14f : 1.0f;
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
            if (!eisActive) return;
            if (lastGyroTs == 0L) {
                lastGyroTs = event.timestamp;
                return;
            }
            float dt = (event.timestamp - lastGyroTs) * 1e-9f;
            lastGyroTs = event.timestamp;
            if (dt <= 0f || dt > 0.1f) return;

            float decay = (float) Math.exp(-dt / DECAY_TAU_SEC);
            hpPitch = (hpPitch + event.values[0] * dt) * decay;
            hpYaw = (hpYaw + event.values[1] * dt) * decay;
            hpRoll = (hpRoll + event.values[2] * dt) * decay;

            shiftX = clamp(-hpYaw * GAIN_XY, -MAX_SHIFT, MAX_SHIFT);
            shiftY = clamp(hpPitch * GAIN_XY, -MAX_SHIFT, MAX_SHIFT);
            rollRad = clamp(-hpRoll * GAIN_ROLL, -MAX_ROLL_RAD, MAX_ROLL_RAD);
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
