package id.ginkgo.cinezoom.segmentation;

/** Image math on row-major float planes. Free of Android types so it can be unit tested. */
public final class MaskOps {
    private MaskOps() {}

    public static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static float smoothstep(float edge0, float edge1, float x) {
        float t = clamp((x - edge0) / Math.max(1e-5f, edge1 - edge0), 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    public static float[] luma(int[] argb, int n) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            int p = argb[i];
            out[i] = (0.299f * ((p >> 16) & 0xFF) + 0.587f * ((p >> 8) & 0xFF) + 0.114f * (p & 0xFF)) / 255f;
        }
        return out;
    }

    /** Bilinear resampling of a plane. */
    public static float[] resize(float[] src, int sw, int sh, int dw, int dh) {
        float[] out = new float[dw * dh];
        for (int y = 0; y < dh; y++) {
            float fy = clamp((y + 0.5f) * sh / dh - 0.5f, 0f, sh - 1);
            int y0 = (int) fy;
            int y1 = Math.min(sh - 1, y0 + 1);
            float wy = fy - y0;
            for (int x = 0; x < dw; x++) {
                float fx = clamp((x + 0.5f) * sw / dw - 0.5f, 0f, sw - 1);
                int x0 = (int) fx;
                int x1 = Math.min(sw - 1, x0 + 1);
                float wx = fx - x0;
                float top = src[y0 * sw + x0] * (1f - wx) + src[y0 * sw + x1] * wx;
                float bottom = src[y1 * sw + x0] * (1f - wx) + src[y1 * sw + x1] * wx;
                out[y * dw + x] = top * (1f - wy) + bottom * wy;
            }
        }
        return out;
    }

    /**
     * Keeps the person the user means among several detected blobs. With a focus point, the
     * blob under it wins; otherwise the largest one. Blobs at least a third of its size stay
     * too, so people standing together are all sharp. Everything else is set to zero.
     *
     * @param focusX normalized point, or negative when there is none
     * @return number of pixels kept
     */
    public static int keepSubjects(float[] prob, int w, int h, float threshold, float focusX, float focusY) {
        int n = w * h;
        int[] label = new int[n];
        int[] stack = new int[n];
        int[] size = new int[n + 1];
        int labels = 0;
        int largest = 0;
        for (int start = 0; start < n; start++) {
            if (label[start] != 0 || prob[start] < threshold) continue;
            int id = ++labels;
            int top = 0;
            stack[top++] = start;
            label[start] = id;
            while (top > 0) {
                int i = stack[--top];
                size[id]++;
                int x = i % w;
                if (x > 0) top = visit(prob, label, stack, top, i - 1, id, threshold);
                if (x < w - 1) top = visit(prob, label, stack, top, i + 1, id, threshold);
                if (i >= w) top = visit(prob, label, stack, top, i - w, id, threshold);
                if (i < n - w) top = visit(prob, label, stack, top, i + w, id, threshold);
            }
            if (largest == 0 || size[id] > size[largest]) largest = id;
        }
        if (labels == 0) {
            java.util.Arrays.fill(prob, 0, n, 0f);
            return 0;
        }
        int chosen = largest;
        if (focusX >= 0f) {
            int fx = (int) clamp(focusX * w, 0, w - 1);
            int fy = (int) clamp(focusY * h, 0, h - 1);
            if (label[fy * w + fx] != 0) chosen = label[fy * w + fx];
        }
        boolean[] keep = new boolean[labels + 1];
        for (int id = 1; id <= labels; id++) {
            keep[id] = id == chosen || size[id] * 3 >= size[chosen];
        }

        // Grow the kept blobs a little so soft edges such as hair survive the cut.
        int margin = Math.max(2, w / 64);
        float[] near = new float[n];
        int kept = 0;
        for (int i = 0; i < n; i++) {
            if (keep[label[i]] && label[i] != 0) {
                near[i] = 1f;
                kept++;
            }
        }
        float[] grown = new float[n];
        boxFilter(near, grown, new float[n], w, h, margin);
        for (int i = 0; i < n; i++) {
            if (grown[i] <= 0f) prob[i] = 0f;
        }
        return kept;
    }

    private static int visit(float[] prob, int[] label, int[] stack, int top, int i, int id, float threshold) {
        if (label[i] == 0 && prob[i] >= threshold) {
            label[i] = id;
            stack[top++] = i;
        }
        return top;
    }

    /** Average change between two masks, 0..1. */
    public static float difference(float[] a, float[] b) {
        float sum = 0f;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / Math.max(1, a.length);
    }

    /**
     * Temporal smoothing: steady while the scene is still, quick to follow when it moves.
     * Updates {@code previous} in place.
     */
    public static void blendOverTime(float[] previous, float[] current) {
        float blend = clamp(0.35f + difference(previous, current) * 12f, 0.35f, 1f);
        for (int i = 0; i < previous.length; i++) {
            previous[i] += (current[i] - previous[i]) * blend;
        }
    }

    /** O(N) guided filter (He et al.): snaps a soft matte to the edges of the guide image. */
    public static void guidedFilter(float[] guide, float[] src, float[] out, int w, int h, int r, float eps) {
        int n = w * h;
        float[] tmp = new float[n];
        float[] meanI = new float[n];
        float[] meanP = new float[n];
        float[] prod = new float[n];
        float[] a = new float[n];
        float[] b = new float[n];

        boxFilter(guide, meanI, tmp, w, h, r);
        boxFilter(src, meanP, tmp, w, h, r);
        for (int i = 0; i < n; i++) prod[i] = guide[i] * guide[i];
        boxFilter(prod, a, tmp, w, h, r);
        for (int i = 0; i < n; i++) prod[i] = guide[i] * src[i];
        boxFilter(prod, b, tmp, w, h, r);

        for (int i = 0; i < n; i++) {
            float var = Math.max(0f, a[i] - meanI[i] * meanI[i]);
            float cov = b[i] - meanI[i] * meanP[i];
            a[i] = cov / (var + eps);
            b[i] = meanP[i] - a[i] * meanI[i];
        }
        boxFilter(a, meanI, tmp, w, h, r);
        boxFilter(b, meanP, tmp, w, h, r);
        for (int i = 0; i < n; i++) out[i] = clamp(meanI[i] * guide[i] + meanP[i], 0f, 1f);
    }

    /** O(N) separable sliding-window box filter. */
    public static void boxFilter(float[] src, float[] dst, float[] tmp, int w, int h, int r) {
        for (int y = 0; y < h; y++) {
            int row = y * w;
            float sum = 0f;
            int cnt = 0;
            for (int x = 0; x <= Math.min(w - 1, r); x++) {
                sum += src[row + x];
                cnt++;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = sum / cnt;
                if (x + r + 1 < w) {
                    sum += src[row + x + r + 1];
                    cnt++;
                }
                if (x - r >= 0) {
                    sum -= src[row + x - r];
                    cnt--;
                }
            }
        }
        for (int x = 0; x < w; x++) {
            float sum = 0f;
            int cnt = 0;
            for (int y = 0; y <= Math.min(h - 1, r); y++) {
                sum += tmp[y * w + x];
                cnt++;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = sum / cnt;
                if (y + r + 1 < h) {
                    sum += tmp[(y + r + 1) * w + x];
                    cnt++;
                }
                if (y - r >= 0) {
                    sum -= tmp[(y - r) * w + x];
                    cnt--;
                }
            }
        }
    }
}
