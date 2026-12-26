package id.ginkgo.cinezoom.media;

/**
 * A disc shaped blur like a wide aperture: bright points become round spots. Pixels of the
 * sharp subject are left out of the average, so it never glows into the background.
 */
public final class LensBlur {
    private static final int SAMPLES = 80;

    private LensBlur() {}

    /** @param background 0 for subject pixels, 1 for background pixels */
    public static int[] apply(int[] src, float[] background, int w, int h, int radius) {
        // Golden angle spiral: evenly spread points over a disc
        int[] dx = new int[SAMPLES];
        int[] dy = new int[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            double r = radius * Math.sqrt((i + 0.5) / SAMPLES);
            double a = i * 2.399963;
            dx[i] = (int) Math.round(r * Math.cos(a));
            dy[i] = (int) Math.round(r * Math.sin(a));
        }
        float[] boost = new float[256];
        for (int l = 0; l < 256; l++) {
            float t = Math.max(0f, (l - 190) / 65f);
            boost[l] = 1f + 2.5f * t * t;
        }

        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int here = y * w + x;
                if (background[here] <= 0.001f) {
                    out[here] = src[here];
                    continue;
                }
                float r = 0, g = 0, b = 0, total = 0;
                for (int i = 0; i < SAMPLES; i++) {
                    int sx = Math.max(0, Math.min(w - 1, x + dx[i]));
                    int sy = Math.max(0, Math.min(h - 1, y + dy[i]));
                    int p = src[sy * w + sx];
                    int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
                    float weight = (0.01f + background[sy * w + sx]) * boost[(pr * 77 + pg * 150 + pb * 29) >> 8];
                    r += pr * weight;
                    g += pg * weight;
                    b += pb * weight;
                    total += weight;
                }
                out[here] = 0xFF000000 | ((int) (r / total + 0.5f) << 16)
                        | ((int) (g / total + 0.5f) << 8) | (int) (b / total + 0.5f);
            }
        }
        return out;
    }
}
