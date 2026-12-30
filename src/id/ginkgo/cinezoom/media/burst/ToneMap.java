package id.ginkgo.cinezoom.media.burst;

/**
 * Opens up shadows and calms highlights by area rather than by pixel, so that contrast inside
 * each area stays. How much depends on the scene: evenly lit pictures are left nearly alone.
 */
final class ToneMap {
    private final int width;
    private final int height;
    private final float[] gain;

    /** @param small the picture at an eighth of its size */
    ToneMap(Grey small) {
        width = small.width;
        height = small.height;
        float[] light = new float[width * height];
        int[] counts = new int[256];
        for (int i = 0; i < light.length; i++) {
            int v = small.light[i] & 0xFF;
            counts[v]++;
            light[i] = v / 255f;
        }
        float dark = below(counts, light.length, 0.20f);
        float bright = below(counts, light.length, 0.90f);
        // Shadows next to brightness are worth opening; a night scene should stay a night scene
        float spread = Math.max(0f, Math.min(1f, (bright - dark - 0.25f) / 0.45f));
        float deep = Math.max(0f, Math.min(1f, (0.40f - dark) / 0.30f));
        float lift = 0.10f + 0.75f * spread * deep;
        float calm = 0.05f + 0.07f * spread;

        float[] area = areas(light, Math.max(4, Math.min(width, height) / 16), 0.006f);
        gain = new float[light.length];
        for (int i = 0; i < gain.length; i++) {
            float b = Math.max(0.02f, Math.min(1f, area[i]));
            float shade = (1f - b) * (1f - b) * (1f - b);
            float up = lift * shade * Math.min(1f, b / 0.06f); // black stays black
            float over = Math.max(0f, (b - 0.7f) / 0.3f);
            gain[i] = 1f + up - calm * over * over;
        }
    }

    private static float below(int[] counts, int total, float part) {
        int sum = 0;
        for (int v = 0; v < 256; v++) {
            sum += counts[v];
            if (sum >= total * part) return v / 255f;
        }
        return 1f;
    }

    /** Smooths inside areas but not across strong edges (guided filter), so no halos appear. */
    private float[] areas(float[] in, int reach, float edge) {
        float[] square = new float[in.length];
        for (int i = 0; i < in.length; i++) square[i] = in[i] * in[i];
        float[] mean = box(in, reach);
        float[] meanSquare = box(square, reach);
        float[] a = new float[in.length];
        float[] b = new float[in.length];
        for (int i = 0; i < in.length; i++) {
            float variance = Math.max(0f, meanSquare[i] - mean[i] * mean[i]);
            a[i] = variance / (variance + edge);
            b[i] = mean[i] * (1f - a[i]);
        }
        a = box(a, reach);
        b = box(b, reach);
        for (int i = 0; i < in.length; i++) a[i] = a[i] * in[i] + b[i];
        return a;
    }

    private float[] box(float[] in, int reach) {
        double[] sum = new double[(width + 1) * (height + 1)];
        for (int y = 0; y < height; y++) {
            double row = 0;
            for (int x = 0; x < width; x++) {
                row += in[y * width + x];
                sum[(y + 1) * (width + 1) + x + 1] = sum[y * (width + 1) + x + 1] + row;
            }
        }
        float[] out = new float[in.length];
        for (int y = 0; y < height; y++) {
            int t = Math.max(0, y - reach), b = Math.min(height, y + reach + 1);
            for (int x = 0; x < width; x++) {
                int l = Math.max(0, x - reach), r = Math.min(width, x + reach + 1);
                out[y * width + x] = (float) ((sum[b * (width + 1) + r] - sum[t * (width + 1) + r]
                        - sum[b * (width + 1) + l] + sum[t * (width + 1) + l]) / ((b - t) * (r - l)));
            }
        }
        return out;
    }

    /** Brightness factors along one row of the full picture. */
    void row(int y, int fullWidth, int fullHeight, float[] out) {
        float v = Math.max(0f, Math.min(height - 1.001f, (y + 0.5f) * height / fullHeight - 0.5f));
        int top = (int) v;
        float fy = v - top;
        int below = Math.min(height - 1, top + 1);
        float step = width / (float) fullWidth;
        for (int x = 0; x < fullWidth; x++) {
            float u = Math.max(0f, Math.min(width - 1.001f, (x + 0.5f) * step - 0.5f));
            int left = (int) u;
            float fx = u - left;
            int right = Math.min(width - 1, left + 1);
            out[x] = (gain[top * width + left] * (1 - fx) + gain[top * width + right] * fx) * (1 - fy)
                    + (gain[below * width + left] * (1 - fx) + gain[below * width + right] * fx) * fy;
        }
    }
}
