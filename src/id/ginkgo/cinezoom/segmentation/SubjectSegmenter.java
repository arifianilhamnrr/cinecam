package id.ginkgo.cinezoom.segmentation;

/**
 * Decides what stays sharp. People are found by the model; a tapped object that is not a
 * person, or a phone that cannot run the model, falls back to {@link ColorSegmenter}.
 */
public final class SubjectSegmenter {
    /** Person blobs smaller than this share of the frame are treated as noise. */
    private static final float MIN_SUBJECT_AREA = 0.012f;
    /** Size the color segmenter was tuned for. */
    private static final int COLOR_W = 96;
    private static final int COLOR_H = 128;

    /** Where the user or the face detector says the subject is, in normalized coordinates. */
    public static final class Hint {
        public final boolean face;
        public final boolean tap;
        public final float x, y, width, height;

        public Hint(boolean face, boolean tap, float x, float y, float width, float height) {
            this.face = face;
            this.tap = tap;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }

    private final ProbabilityModel model;

    /** @param model may be null, in which case only the color segmenter is used */
    public SubjectSegmenter(ProbabilityModel model) {
        this.model = model;
    }

    /** Side of the square image {@link #segment} works best with. */
    public int inputSize() {
        return model != null ? model.size() : 256;
    }

    /**
     * @param argb  upright frame stretched to {@code inputSize()} squared
     * @param out   receives the background amount per pixel: 0 sharp, 1 blurred
     * @return false when there is no subject, in which case nothing should be blurred
     */
    public boolean segment(int[] argb, Hint hint, float[] out) {
        int size = inputSize();
        float[] person = model != null ? model.predict(argb) : null;
        if (person != null) {
            boolean personAtTap = !hint.tap || at(person, size, hint.x, hint.y) > 0.5f;
            if (personAtTap) {
                boolean focus = hint.tap || hint.face;
                int kept = MaskOps.keepSubjects(person, size, size, 0.5f,
                        focus ? hint.x : -1f, focus ? hint.y : -1f);
                if (kept >= size * size * MIN_SUBJECT_AREA) {
                    toBackgroundMask(argb, person, size, size, out);
                    return true;
                }
                if (!hint.tap) return false;
            }
        }
        return segmentByColor(argb, size, hint, out);
    }

    /** Turns person probability into an edge-snapped background mask. */
    static void toBackgroundMask(int[] argb, float[] person, int w, int h, float[] out) {
        int n = w * h;
        float[] refined = new float[n];
        MaskOps.guidedFilter(MaskOps.luma(argb, n), person, refined, w, h, Math.max(2, w / 64), 0.002f);
        for (int i = 0; i < n; i++) {
            out[i] = 1f - MaskOps.smoothstep(0.25f, 0.75f, refined[i]);
        }
    }

    private boolean segmentByColor(int[] argb, int size, Hint hint, float[] out) {
        int[] small = new int[COLOR_W * COLOR_H];
        for (int y = 0; y < COLOR_H; y++) {
            int row = y * size / COLOR_H * size;
            for (int x = 0; x < COLOR_W; x++) small[y * COLOR_W + x] = argb[row + x * size / COLOR_W];
        }
        float[] mask = new float[COLOR_W * COLOR_H];
        boolean found = ColorSegmenter.computeMask(small, COLOR_W, COLOR_H, hint.face, hint.tap,
                hint.x, hint.y, hint.width, hint.height, mask);
        if (!found) return false;
        System.arraycopy(MaskOps.resize(mask, COLOR_W, COLOR_H, size, size), 0, out, 0, size * size);
        return true;
    }

    private static float at(float[] plane, int size, float x, float y) {
        int px = (int) MaskOps.clamp(x * size, 0, size - 1);
        int py = (int) MaskOps.clamp(y * size, 0, size - 1);
        return plane[py * size + px];
    }

    /**
     * Person probability for a still photo. A second pass on the region around the person
     * gives noticeably finer edges when they fill only part of the frame.
     *
     * @param full  square {@code inputSize()} view of the whole photo
     * @param crop  returns the square view of a normalized region {left, top, right, bottom}
     * @return probability over the whole photo at {@code inputSize()}, or null without a person
     */
    public float[] personInPhoto(int[] full, java.util.function.Function<float[], int[]> crop, Hint hint) {
        int size = inputSize();
        float[] person = model != null ? model.predict(full) : null;
        if (person == null || (hint.tap && at(person, size, hint.x, hint.y) <= 0.5f)) return null;
        boolean focus = hint.tap || hint.face;
        int kept = MaskOps.keepSubjects(person, size, size, 0.5f,
                focus ? hint.x : -1f, focus ? hint.y : -1f);
        if (kept < size * size * MIN_SUBJECT_AREA) return null;

        float[] box = boundingBox(person, size, 0.08f);
        if (box == null || (box[2] - box[0]) * (box[3] - box[1]) > 0.7f) return person;
        float[] fine = model.predict(crop.apply(box));
        if (fine == null) return person;
        for (int y = 0; y < size; y++) {
            float v = ((y + 0.5f) / size - box[1]) / (box[3] - box[1]);
            if (v < 0f || v > 1f) continue;
            for (int x = 0; x < size; x++) {
                float u = ((x + 0.5f) / size - box[0]) / (box[2] - box[0]);
                if (u < 0f || u > 1f) continue;
                int i = y * size + x;
                if (person[i] > 0f) person[i] = at(fine, size, u, v);
            }
        }
        return person;
    }

    private static float[] boundingBox(float[] prob, int size, float margin) {
        int left = size, top = size, right = -1, bottom = -1;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (prob[y * size + x] < 0.5f) continue;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
        }
        if (right < 0) return null;
        return new float[]{
                Math.max(0f, left / (float) size - margin), Math.max(0f, top / (float) size - margin),
                Math.min(1f, (right + 1) / (float) size + margin), Math.min(1f, (bottom + 1) / (float) size + margin)};
    }
}
