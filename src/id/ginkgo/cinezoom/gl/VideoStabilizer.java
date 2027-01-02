package id.ginkgo.cinezoom.gl;

/**
 * Turns gyroscope readings into a steady picture. It follows the true rotation of the phone,
 * lets a virtual camera follow it smoothly, and says for every frame which part of the camera
 * picture the virtual camera sees. Plain math without Android classes, so it can be tested.
 *
 * <p>Axes are those of Android sensors: x right, y up, z out of the screen. Picture coordinates
 * are 0..1 across the upright camera stream, measured from its center, y up as in OpenGL.
 */
public final class VideoStabilizer {
    /** The part of the picture kept in reserve for corrections. */
    public static final float CROP = 1.25f;

    private static final int SIZE = 1024; // about five seconds at 200 Hz
    /** How eagerly the virtual camera follows: calm for shake, quick when room runs out. */
    private static final float CALM = 1.1f;
    private static final float QUICK = 9f;
    /** How much of the room is free to use before it hurries. */
    private static final float RELAXED = 0.6f;
    private static final float PAN_MEMORY_SEC = 0.6f;

    /** What the lens and the sensor do; angles become picture shifts through these. */
    public static final class Optics {
        /** Picture widths and heights per radian. */
        float perRadianX = 1.33f;
        float perRadianY = 0.75f;
        /** Height / width of the upright stream. */
        float tall = 16f / 9f;
        boolean front = false;
        /** The stream arrives flipped left to right. */
        boolean mirrored = false;
        /** Seconds between reading the first and the last row of the stream. */
        float readoutSec = 0f;
        /** How the row number (0..1) grows across the picture. */
        float rowX = 0f;
        float rowY = 0f;
        /** Corrections found by {@link GyroCalibrator}; negative when a direction is reversed. */
        float scaleX = 1f;
        float scaleY = 1f;
        /** Extra magnification by the GL engine, which leaves more room. */
        float gpuZoom = 1f;
        /** True while zooming or swapping lenses so EIS smoothly centers instead of clamping hard. */
        boolean recenterUrgent = false;

        /** @param equivalentFocalMm 35 mm equivalent, including zoom done by the camera itself */
        public void setLens(float equivalentFocalMm, float streamTall) {
            tall = streamTall;
            float f = equivalentFocalMm > 5f ? equivalentFocalMm : 26f;
            // A 4:3 sensor is 34.6 x 26 mm in 35 mm terms; streams are cut from its middle
            float height = Math.min(34.6f, 25.96f * streamTall);
            perRadianY = f / height;
            perRadianX = f / (height / streamTall);
        }

        /** The same without the corrections, to look for them afresh. */
        Optics uncorrected() {
            Optics o = new Optics();
            o.perRadianX = perRadianX;
            o.perRadianY = perRadianY;
            o.tall = tall;
            o.front = front;
            o.mirrored = mirrored;
            return o;
        }

        /** Reads mirroring and the direction of the sensor rows from SurfaceTexture's matrix. */
        public void setTextureMatrix(float[] st, boolean frontCamera) {
            front = frontCamera;
            // Buffers start at the top, OpenGL at the bottom: one flip is normal, two are a mirror
            mirrored = st[0] * st[5] - st[1] * st[4] > 0f;
            rowX = st[1];
            rowY = st[5];
        }
    }

    /** The rotation of the phone during the last seconds. */
    public static final class History {
        private final long[] times;
        private final double[][] turns;
        private int count;

        History() {
            times = new long[SIZE];
            turns = new double[SIZE][];
        }

        private History(History other) {
            times = other.times.clone();
            turns = other.turns.clone(); // the rotations themselves never change
            count = other.count;
        }

        void add(long timeNs, float x, float y, float z) {
            double[] next;
            if (count == 0) {
                next = new double[]{1, 0, 0, 0};
            } else {
                int last = (count - 1) % SIZE;
                double dt = (timeNs - times[last]) * 1e-9;
                if (dt <= 0) return;
                if (dt > 0.2) dt = 0; // the sensor was off
                next = multiply(turns[last], fromVector(x * dt, y * dt, z * dt));
            }
            times[count % SIZE] = timeNs;
            turns[count % SIZE] = next;
            count++;
            if (count >= SIZE * 1024) count -= SIZE * 512; // keeps the position in the ring
        }

        /** The rotation at a moment, or null without readings. */
        double[] at(long timeNs) {
            int available = Math.min(count, SIZE);
            if (available < 2) return null;
            int newest = count - 1;
            int oldest = count - available;
            if (timeNs >= times[newest % SIZE]) return turns[newest % SIZE];
            if (timeNs <= times[oldest % SIZE]) return turns[oldest % SIZE];
            int low = oldest, high = newest;
            while (high - low > 1) {
                int middle = (low + high) >>> 1;
                if (times[middle % SIZE] <= timeNs) low = middle; else high = middle;
            }
            double[] from = turns[low % SIZE];
            double[] step = toVector(multiply(conjugate(from), turns[high % SIZE]));
            double part = (timeNs - times[low % SIZE]) / (double) (times[high % SIZE] - times[low % SIZE]);
            return multiply(from, fromVector(step[0] * part, step[1] * part, step[2] * part));
        }

        /** Turning speed around a moment, in radians per second. */
        double[] rateAt(long timeNs) {
            long half = 8_000_000L;
            double[] rate = toVector(multiply(conjugate(at(timeNs - half)), at(timeNs + half)));
            long newest = times[(count - 1) % SIZE];
            double span = (Math.min(timeNs + half, newest) - (timeNs - half)) * 1e-9;
            for (int i = 0; i < 3; i++) rate[i] = span > 0.004 ? rate[i] / span : 0;
            return rate;
        }
    }

    private History history = new History();

    private double[] real;        // rotation of the phone at the last frame
    private double[] steady;      // rotation of the virtual camera
    private final double[] speed = new double[3];
    private final double[] panSpeed = new double[3];
    private long lastFrameNs = 0L;
    private float lastPerRadianX = 0f;
    private double recenterLeftSec = 0.0;

    public synchronized void reset() {
        history = new History();
        real = null;
        steady = null;
        lastFrameNs = 0L;
        lastPerRadianX = 0f;
        recenterLeftSec = 0.0;
    }

    /** One gyroscope reading in radians per second; times on the same clock as the frames. */
    public synchronized void addGyro(long timeNs, float x, float y, float z) {
        history.add(timeNs, x, y, z);
    }

    public synchronized History copyHistory() {
        return new History(history);
    }

    /** True while the phone moves enough to compare picture and gyroscope. */
    synchronized boolean isMoving(long timeNs) {
        if (history.at(timeNs) == null) return false;
        double[] rate = history.rateAt(timeNs);
        return Math.hypot(rate[0], rate[1]) > 0.02;
    }

    /**
     * The picture shown for a frame.
     *
     * @param middleNs when the middle row of the frame was exposed
     * @return a, b, c, d, e, f: sample at (a*x + b*y + c, d*x + e*y + f) for the point (x, y)
     */
    public synchronized float[] frame(long middleNs, Optics optics) {
        double[] now = history.at(middleNs);
        if (now == null) return identity();
        double dt = (middleNs - lastFrameNs) * 1e-9;
        if (steady == null || dt > 0.5 || dt < -0.5) {
            steady = now;
            real = now;
            java.util.Arrays.fill(speed, 0);
            java.util.Arrays.fill(panSpeed, 0);
            lastFrameNs = middleNs;
            lastPerRadianX = optics.perRadianX;
            recenterLeftSec = 0.0;
        } else if (dt > 0.0005) {
            follow(now, dt, optics);
            lastFrameNs = middleNs;
        }

        double[] off = toVector(multiply(conjugate(steady), now));
        float[] shift = shift(off, optics);
        // Rows are read one after the other while the phone keeps turning
        float[] sheer = new float[2];
        if (optics.readoutSec > 0f) {
            double[] rate = history.rateAt(middleNs);
            for (int i = 0; i < 3; i++) rate[i] *= optics.readoutSec;
            float[] during = shift(rate, optics);
            sheer[0] = during[0];
            sheer[1] = during[1];
        }

        // Turn in square units, then shift, then undo the rolling shutter
        float roll = shift[2];
        float cos = (float) Math.cos(roll);
        float sin = (float) Math.sin(roll);
        float a = cos, b = -sin * optics.tall;
        float d = sin / optics.tall, e = cos;
        float c = shift[0], f = shift[1];
        float kx = sheer[0], ky = sheer[1];
        float rowA = optics.rowX * a + optics.rowY * d;
        float rowB = optics.rowX * b + optics.rowY * e;
        float rowC = optics.rowX * c + optics.rowY * f;
        return new float[]{a + kx * rowA, b + kx * rowB, c + kx * rowC,
                d + ky * rowA, e + ky * rowB, f + ky * rowC};
    }

    public static float[] identity() {
        return new float[]{1f, 0f, 0f, 0f, 1f, 0f};
    }

    /** Moves the virtual camera on by one frame. */
    private void follow(double[] now, double dt, Optics optics) {
        if (lastPerRadianX > 0f && Math.abs(optics.perRadianX - lastPerRadianX) > lastPerRadianX * 0.06f) {
            recenterLeftSec = 0.45;
        }
        lastPerRadianX = optics.perRadianX;
        boolean recenter = optics.recenterUrgent || recenterLeftSec > 0.0;
        if (recenterLeftSec > 0.0) recenterLeftSec = Math.max(0.0, recenterLeftSec - dt);

        double[] step = toVector(multiply(conjugate(real), now));
        real = now;
        double keep = Math.exp(-dt / PAN_MEMORY_SEC);
        double[] off = toVector(multiply(conjugate(steady), now));
        double used = roomUsed(shift(off, optics), optics);
        double urgent = clamp((used - RELAXED) / (1 - RELAXED), 0, 1);
        double eager = CALM + (QUICK - CALM) * urgent * urgent * (3 - 2 * urgent);
        if (recenter) {
            // Smoothly pull virtual camera closer to real during zoom/lens changes so focal jumps never slam into crop
            eager = Math.max(eager, 5.5);
        }
        double[] move = new double[3];
        for (int i = 0; i < 3; i++) {
            panSpeed[i] = panSpeed[i] * keep + step[i] / dt * (1 - keep);
            if (recenter) panSpeed[i] *= 0.65;
            // A critically damped spring that also expects a steady pan to go on
            speed[i] = (speed[i] + dt * (eager * eager * off[i] + 2 * eager * panSpeed[i]))
                    / (1 + 2 * eager * dt);
            move[i] = speed[i] * dt;
        }
        steady = multiply(steady, fromVector(move[0], move[1], move[2]));

        // Never show anything beyond the edge of the camera picture
        off = toVector(multiply(conjugate(steady), now));
        used = roomUsed(shift(off, optics), optics);
        if (used > 1) {
            double back = 1 - 1 / used;
            steady = multiply(steady, fromVector(off[0] * back, off[1] * back, off[2] * back));
            // Damp spring momentum on clamp so focal-length jumps never bounce back
            double damp = 1.0 / used;
            for (int i = 0; i < 3; i++) {
                speed[i] *= damp;
                panSpeed[i] *= 0.4;
            }
        }
    }

    /** 1 when a correction reaches the edge of the camera picture. */
    private static double roomUsed(float[] shift, Optics optics) {
        // Keep a consistent reserve margin regardless of gpuZoom so ultrawide -> main handoff never shrinks room suddenly
        double half = 0.5 / CROP;
        double room = 0.5 - half - 0.01;
        double roll = Math.abs(shift[2]);
        double x = (Math.abs(shift[0]) + roll * half * optics.tall) / room;
        double y = (Math.abs(shift[1]) + roll * half / optics.tall) / room;
        return Math.max(x, y);
    }

    /**
     * How a small rotation of the phone moves the picture: right, up, and counterclockwise in
     * radians. The output has to look for its content in the same direction.
     */
    static float[] shift(double[] turn, Optics optics) {
        double x = turn[1] * optics.perRadianX;
        double y = -turn[0] * optics.perRadianY;
        double roll = -turn[2];
        if (optics.front) { // looks the other way
            y = -y;
            roll = -roll;
        }
        if (optics.mirrored) {
            x = -x;
            roll = -roll;
        }
        return new float[]{(float) x * optics.scaleX, (float) y * optics.scaleY, (float) roll};
    }

    // ---- quaternions: w, x, y, z ----

    static double[] multiply(double[] p, double[] q) {
        return new double[]{
                p[0] * q[0] - p[1] * q[1] - p[2] * q[2] - p[3] * q[3],
                p[0] * q[1] + p[1] * q[0] + p[2] * q[3] - p[3] * q[2],
                p[0] * q[2] - p[1] * q[3] + p[2] * q[0] + p[3] * q[1],
                p[0] * q[3] + p[1] * q[2] - p[2] * q[1] + p[3] * q[0]};
    }

    static double[] conjugate(double[] q) {
        return new double[]{q[0], -q[1], -q[2], -q[3]};
    }

    /** The rotation around a vector by its length in radians. */
    static double[] fromVector(double x, double y, double z) {
        double angle = Math.sqrt(x * x + y * y + z * z);
        double s = angle < 1e-9 ? 0.5 : Math.sin(angle / 2) / angle;
        double w = Math.cos(angle / 2);
        double[] q = {w, x * s, y * s, z * s};
        double length = Math.sqrt(w * w + s * s * angle * angle);
        for (int i = 0; i < 4; i++) q[i] /= length;
        return q;
    }

    static double[] toVector(double[] q) {
        double w = q[0], x = q[1], y = q[2], z = q[3];
        if (w < 0) {
            w = -w;
            x = -x;
            y = -y;
            z = -z;
        }
        double s = Math.sqrt(x * x + y * y + z * z);
        double k = s < 1e-9 ? 2 : 2 * Math.atan2(s, w) / s;
        return new double[]{x * k, y * k, z * k};
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
