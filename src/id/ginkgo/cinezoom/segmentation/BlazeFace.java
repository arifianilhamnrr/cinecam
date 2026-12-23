package id.ginkgo.cinezoom.segmentation;

import java.util.ArrayList;
import java.util.List;

/** Turns the raw output of the full-range BlazeFace model into face boxes. */
public final class BlazeFace {
    public static final int INPUT = 192;
    /** One anchor per cell of a 48x48 grid. */
    public static final int GRID = 48;
    public static final int VALUES = 16;
    private static final float MIN_SCORE = 0.5f;

    private BlazeFace() {}

    public static List<FaceBox> decode(float[] boxes, float[] logits) {
        List<FaceBox> found = new ArrayList<>();
        for (int i = 0; i < GRID * GRID; i++) {
            float score = (float) (1.0 / (1.0 + Math.exp(-MaskOps.clamp(logits[i], -80f, 80f))));
            if (score < MIN_SCORE) continue;
            float x = boxes[i * VALUES] / INPUT + (i % GRID + 0.5f) / GRID;
            float y = boxes[i * VALUES + 1] / INPUT + (i / GRID + 0.5f) / GRID;
            FaceBox face = new FaceBox(x, y, boxes[i * VALUES + 2] / INPUT, boxes[i * VALUES + 3] / INPUT, score);
            // Neighbouring anchors report the same face; keep the most confident
            boolean duplicate = false;
            for (int k = 0; k < found.size(); k++) {
                if (found.get(k).overlap(face) > 0.3f) {
                    if (score > found.get(k).score) found.set(k, face);
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) found.add(face);
        }
        return found;
    }
}
