package id.ginkgo.cinezoom.model;

/**
 * Notices when the camera looks at something else than before, or when the picture has become
 * soft. Fed a few times per second with a tiny copy of the picture and a piece of its middle.
 */
public final class SceneWatch {
    public static final int SMALL_W = 36;
    public static final int SMALL_H = 64;
    public static final int PATCH = 256;

    /** Patches are taken in turns from the middle, above it and below it. */
    public static final int PLACES = 3;
    /** Detail that only a focused picture has. */
    private static final float CLEARLY_SHARP = 0.10f;
    /** A focused picture may lose this much detail by showing something else. */
    private static final float STILL_SHARP = 0.45f;

    private static final int COLUMNS = 6;
    private static final int ROWS = 8;
    /** Average change per area, as a part of the brightness, that counts as another scene. */
    private static final float OTHER_SCENE = 0.16f;
    /** One area alone changing this much, like someone stepping in. */
    private static final float OTHER_AREA = 0.45f;
    private static final float DRIFT = 0.03f;
    private static final float SOFT = 0.4f;
    /** What plain noise adds to the detail of a patch. */
    private static final double NOISE = 90;
    /** Below this a scene has too little detail to judge focus by it. */
    private static final float PLAIN = 0.06f;
    private static final int SOFT_SAMPLES = 6;
    private static final int LEARNING_SAMPLES = 4;

    /** Change from one sample to the next while something is still moving. */
    private static final float MOVING_SCENE = 0.028f;
    private static final float MOVING_AREA = 0.13f;

    private float[] areas;
    private float[] previous;
    private int settledInRow = 0;
    private float changeX = 0.5f;
    private float changeY = 0.5f;
    private float sharpness;
    private final float[] details = {-1f, -1f, -1f};
    private float detailWhenHeld = -1f;
    private int samples = 0;
    private int differentInRow = 0;
    private int softInRow = 0;
    private boolean changed = false;
    private boolean soft = false;

    /** Takes the coming pictures as the scene to compare with. */
    public synchronized void begin() {
        detailWhenHeld = -1f;
        areas = null;
        samples = 0;
        differentInRow = 0;
        softInRow = 0;
        changed = false;
        soft = false;
    }

    /**
     * @param small RGBA, {@link #SMALL_W} x {@link #SMALL_H}
     * @param patch RGBA, {@link #PATCH} squared, in the resolution of the camera; null when left out
     * @param place 0 for the middle, 1 above, 2 below
     * @param still false while the phone moves so fast that everything is blurred
     */
    public synchronized void add(byte[] small, byte[] patch, int place, boolean still) {
        float[] now = areasOf(small);
        float any = patch != null ? sharpnessOf(patch) : -1f;
        if (!still) {
            java.util.Arrays.fill(details, -1f); // blurred by movement, says nothing about focus
        } else if (patch != null) {
            details[place] = any;
        }
        float most = most(details);
        if (samples >= LEARNING_SAMPLES && detailWhenHeld < 0f && most >= 0f) detailWhenHeld = most;
        if (place != 0) patch = null; // softness is judged by the middle alone
        float sharp = patch != null ? any : -1f;
        if (previous != null) {
            boolean moving = average(now, previous) > MOVING_SCENE || most(now, previous) > MOVING_AREA;
            settledInRow = moving ? 0 : settledInRow + 1;
        }
        previous = now;
        if (samples < LEARNING_SAMPLES) {
            if (areas == null) areas = now;
            for (int i = 0; i < now.length; i++) areas[i] += (now[i] - areas[i]) / (samples + 1);
            sharpness = samples == 0 ? sharp : Math.max(sharpness, sharp); // of what is known so far
            samples++;
            return;
        }
        boolean different = average(now, areas) > OTHER_SCENE || most(now, areas) > OTHER_AREA;
        differentInRow = different ? differentInRow + 1 : 0;
        if (different) {
            locateChange(now);
        } else if (!changed) {
            // Hands drift slowly over many seconds; things that come in are quick
            for (int i = 0; i < now.length; i++) areas[i] += (now[i] - areas[i]) * DRIFT;
        }
        if (still && patch != null) softInRow = sharpness > PLAIN && sharp < sharpness * SOFT ? softInRow + 1 : 0;
        if (differentInRow >= 2) changed = true;
        if (softInRow >= SOFT_SAMPLES) soft = true;
    }

    /** The best of all places, or -1 until every one of them has been seen. */
    private static float most(float[] values) {
        float most = 0f;
        for (float v : values) {
            if (v < 0f) return -1f;
            most = Math.max(most, v);
        }
        return most;
    }

    /**
     * Whether the picture is in focus somewhere, for when the phone was turned to something
     * else at about the same distance. Null while that cannot be told.
     */
    public synchronized Boolean looksSharp() {
        float now = most(details);
        if (now < 0f) return null;
        return now >= CLEARLY_SHARP || detailWhenHeld > PLAIN && now >= detailWhenHeld * STILL_SHARP;
    }

    /** Forgets what was seen of the detail so far, because the phone moved on. */
    public synchronized void lookAgain() {
        java.util.Arrays.fill(details, -1f);
    }

    private static float average(float[] a, float[] b) {
        float sum = 0f;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / a.length;
    }

    private static float most(float[] a, float[] b) {
        float most = 0f;
        for (int i = 0; i < a.length; i++) most = Math.max(most, Math.abs(a[i] - b[i]));
        return most;
    }

    /** Middle of what is different, which is where the eye goes as well. */
    private void locateChange(float[] now) {
        float x = 0f, y = 0f, total = 0f;
        for (int i = 0; i < now.length; i++) {
            float d = now[i] - areas[i];
            x += d * d * (i % COLUMNS + 0.5f) / COLUMNS;
            y += d * d * (i / COLUMNS + 0.5f) / ROWS;
            total += d * d;
        }
        changeX = x / total;
        changeY = 1f - y / total; // samples start at the bottom
    }

    /** True once nothing moves any more, so that a search can arrive somewhere. */
    public synchronized boolean isSettled() {
        return settledInRow >= 2;
    }

    /** True as soon as nothing moved between the last two pictures. */
    public synchronized boolean isResting() {
        return settledInRow >= 1;
    }

    /** Where the change happened, 0..1 of the upright camera picture from the top left. */
    public synchronized float[] placeOfChange() {
        return new float[]{changeX, changeY};
    }

    public synchronized boolean hasChanged() {
        return changed || soft;
    }

    /** True when something moved or came in, false when the picture only became soft. */
    public synchronized boolean hasPlaceOfChange() {
        return changed;
    }

    /** Brightness by area relative to the whole, so that exposure changes do not matter. */
    private static float[] areasOf(byte[] small) {
        float[] sum = new float[COLUMNS * ROWS];
        float total = 0f;
        for (int y = 0, i = 0; y < SMALL_H; y++) {
            for (int x = 0; x < SMALL_W; x++, i += 4) {
                int light = (small[i] & 0xFF) + 2 * (small[i + 1] & 0xFF) + (small[i + 2] & 0xFF);
                sum[y * ROWS / SMALL_H * COLUMNS + x * COLUMNS / SMALL_W] += light;
                total += light;
            }
        }
        float usual = Math.max(total / sum.length, SMALL_W * SMALL_H / (float) sum.length * 4f * 8f);
        for (int i = 0; i < sum.length; i++) sum[i] /= usual;
        return sum;
    }

    /**
     * Detail a few pixels wide compared with the contrast of the whole patch; falls when the
     * lens is out of focus. Pairs of pixels are averaged and the noise taken off, because noise
     * looks like perfect detail. It is measured from pixel to pixel, finer than a lens can draw.
     */
    static float sharpnessOf(byte[] patch) {
        double detail = 0, grain = 0, sum = 0, square = 0;
        int count = 0;
        for (int y = 0; y < PATCH; y += 2) {
            int row = y * PATCH * 4 + 1;
            for (int x = 4; x < PATCH - 6; x += 2) {
                int p = row + x * 4;
                int middle = (patch[p] & 0xFF) + (patch[p + 4] & 0xFF);
                int left = (patch[p - 16] & 0xFF) + (patch[p - 12] & 0xFF);
                int right = (patch[p + 16] & 0xFF) + (patch[p + 20] & 0xFF);
                int d = 2 * middle - left - right;
                detail += d * d;
                int g = 2 * (patch[p] & 0xFF) - (patch[p - 4] & 0xFF) - (patch[p + 4] & 0xFF);
                grain += g * g;
                sum += middle;
                square += middle * middle;
                count++;
            }
        }
        double spread = square / count - sum / count * sum / count;
        return (float) (Math.max(0, detail / count - Math.max(NOISE, 2 * grain / count)) / (spread + 200));
    }
}
