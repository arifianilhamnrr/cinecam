package id.ginkgo.cinezoom.segmentation;

/**
 * A square window on a frame, in frame pixels. Models get square input, so the frame is
 * covered with squares instead of being squeezed into one. It may reach past the frame.
 */
public final class Region {
    public final float left, top, side;

    public Region(float left, float top, float side) {
        this.left = left;
        this.top = top;
        this.side = side;
    }

    /** Square of {@code side} centered on a point, kept inside the frame where it fits. */
    public static Region around(float cx, float cy, float side, int frameW, int frameH) {
        return new Region(place(cx - side / 2, side, frameW), place(cy - side / 2, side, frameH), side);
    }

    static float place(float start, float side, int frame) {
        if (side >= frame) return (frame - side) / 2f;
        return MaskOps.clamp(start, 0f, frame - side);
    }

    public int[] sample(int[] frame, int w, int h, int size) {
        int[] out = new int[size * size];
        float step = side / size;
        for (int y = 0; y < size; y++) {
            float sy = top + (y + 0.5f) * step - 0.5f;
            if (sy < -0.5f || sy > h - 0.5f) continue;
            sy = MaskOps.clamp(sy, 0f, h - 1);
            int y0 = (int) sy;
            int y1 = Math.min(h - 1, y0 + 1);
            int wy = (int) ((sy - y0) * 256f);
            for (int x = 0; x < size; x++) {
                float sx = left + (x + 0.5f) * step - 0.5f;
                if (sx < -0.5f || sx > w - 0.5f) continue;
                sx = MaskOps.clamp(sx, 0f, w - 1);
                int x0 = (int) sx;
                int x1 = Math.min(w - 1, x0 + 1);
                int wx = (int) ((sx - x0) * 256f);
                out[y * size + x] = mix(mix(frame[y0 * w + x0], frame[y0 * w + x1], wx),
                        mix(frame[y1 * w + x0], frame[y1 * w + x1], wx), wy);
            }
        }
        return out;
    }

    private static int mix(int a, int b, int weight) {
        int rb = ((a & 0xFF00FF) * (256 - weight) + (b & 0xFF00FF) * weight) >>> 8;
        int g = ((a & 0x00FF00) * (256 - weight) + (b & 0x00FF00) * weight) >>> 8;
        return 0xFF000000 | (rb & 0xFF00FF) | (g & 0x00FF00);
    }

    /** Merges a model result for this window into a plane that covers the whole frame. */
    public void paste(float[] prob, int size, float[] plane, int planeW, int planeH, int frameW, int frameH) {
        for (int y = 0; y < planeH; y++) {
            float v = ((y + 0.5f) * frameH / planeH - top) / side * size - 0.5f;
            if (v < -0.5f || v > size - 0.5f) continue;
            v = MaskOps.clamp(v, 0f, size - 1);
            int v0 = (int) v;
            int v1 = Math.min(size - 1, v0 + 1);
            float wv = v - v0;
            for (int x = 0; x < planeW; x++) {
                float u = ((x + 0.5f) * frameW / planeW - left) / side * size - 0.5f;
                if (u < -0.5f || u > size - 0.5f) continue;
                u = MaskOps.clamp(u, 0f, size - 1);
                int u0 = (int) u;
                int u1 = Math.min(size - 1, u0 + 1);
                float wu = u - u0;
                float value = (prob[v0 * size + u0] * (1 - wu) + prob[v0 * size + u1] * wu) * (1 - wv)
                        + (prob[v1 * size + u0] * (1 - wu) + prob[v1 * size + u1] * wu) * wv;
                int i = y * planeW + x;
                if (value > plane[i]) plane[i] = value;
            }
        }
    }
}
