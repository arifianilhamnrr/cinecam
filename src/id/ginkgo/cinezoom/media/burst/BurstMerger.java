package id.ginkgo.cinezoom.media.burst;

import java.util.Arrays;

/**
 * Merges a burst of the same scene into one picture with less noise and more detail, the way
 * phone cameras do after the shutter. One frame stays the reference; the others only add to it
 * where they really show the same thing, so moving subjects do not double.
 *
 * <p>Frames are handed in one after the other and can be freed in between.
 */
public final class BurstMerger implements AutoCloseable {
    /** Weight of one frame in full agreement. */
    private static final int FULL = 8;
    private static final int MOST_FRAMES = 12;
    private static final int LEVELS = 16;

    private final int width;
    private final int height;
    private final Workers workers;
    private final short[] red, green, blue;
    private final byte[] weight;
    private final Grey[] reference;
    private final Grey referenceColor;
    /** Usual difference between two frames by brightness: the noise. */
    private final float[] noise = new float[LEVELS];
    /** Noise left in a pixel by its weight; averaging removes the rest. */
    private final float[] remaining = new float[FULL * MOST_FRAMES + 1];
    private int frames = 1;

    public BurstMerger(Picture first, int threads) {
        width = first.width();
        height = first.height();
        workers = new Workers(threads);
        int size = width * height;
        red = new short[size];
        green = new short[size];
        blue = new short[size];
        weight = new byte[size];
        workers.strips(height, 32, (from, to) -> {
            int[] row = new int[width * (to - from)];
            first.read(row, from, to - from);
            int at = from * width;
            for (int p : row) {
                red[at] = (short) ((p >> 16 & 0xFF) * FULL);
                green[at] = (short) ((p >> 8 & 0xFF) * FULL);
                blue[at] = (short) ((p & 0xFF) * FULL);
                weight[at++] = FULL;
            }
        });
        Grey[] color = new Grey[1];
        reference = pyramid(first, color);
        referenceColor = color[0];
        Arrays.fill(noise, 2f);
        for (int w = 1; w < remaining.length; w++) remaining[w] = (float) Math.sqrt(FULL / (float) w);
    }

    private Grey[] pyramid(Picture picture, Grey[] color) {
        Grey half = Grey.halfOf(picture, workers, color);
        Grey quarter = half.half();
        Grey eighth = quarter.half();
        return new Grey[]{half, quarter, eighth, eighth.half()};
    }

    public int frames() {
        return frames;
    }

    /** Adds another frame of the same size. */
    public void add(Picture frame) {
        if (frame.width() != width || frame.height() != height || frames >= MOST_FRAMES) return;
        Grey[] color = new Grey[1];
        Grey[] other = pyramid(frame, color);
        Alignment moved = Alignment.find(reference, other, workers);
        byte[] trust = compare(other[0], color[0], moved);
        workers.strips(height, 32, (from, to) -> blend(frame, moved, trust, from, to));
        frames++;
    }

    /**
     * How far each spot can be trusted to show the same thing, 0..FULL, at half size. Compares
     * against the usual noise, and is more tolerant along edges, where a tiny shift shows most.
     */
    private byte[] compare(Grey other, Grey otherColor, Alignment moved) {
        Grey mine = reference[0];
        int w = mine.width;
        int h = mine.height;
        short[] difference = new short[w * h];
        short[] colorDifference = new short[w * h];
        workers.strips(h, 32, (from, to) -> {
            int[] mx = new int[width];
            int[] my = new int[width];
            for (int y = from; y < to; y++) {
                moved.row(y * 2, width, mx, my);
                for (int x = 0, i = y * w; x < w; x++, i++) {
                    // Movement in 1/16 full pixels is 1/32 half pixels
                    int sx = x * 32 + mx[x * 2], sy = y * 32 + my[x * 2];
                    int ix = sx >> 5, iy = sy >> 5;
                    if (ix < 0 || iy < 0 || ix >= w - 1 || iy >= h - 1) {
                        difference[i] = Short.MAX_VALUE; // outside the other frame
                        continue;
                    }
                    int fx = sx & 31, fy = sy & 31;
                    int p = iy * w + ix;
                    int wa = (32 - fx) * (32 - fy), wb = fx * (32 - fy), wc = (32 - fx) * fy, wd = fx * fy;
                    difference[i] = (short) (((sample(other.light, p, w, wa, wb, wc, wd) + 32) >> 6)
                            - (mine.light[i] & 0xFF) * 16);
                    colorDifference[i] = (short) (((sample(otherColor.light, p, w, wa, wb, wc, wd) + 32) >> 6)
                            - (referenceColor.light[i] & 0xFF) * 16);
                }
            }
        });
        measureNoise(difference, mine);
        float usualColor = Math.max(0.5f, spread(colorDifference));
        byte[] trust = new byte[w * h];
        workers.strips(h, 32, (from, to) -> {
            for (int y = from; y < to; y++) {
                int up = Math.max(0, y - 1) * w, mid = y * w, down = Math.min(h - 1, y + 1) * w;
                for (int x = 0; x < w; x++) {
                    int own = difference[mid + x];
                    if (own == Short.MAX_VALUE) continue;
                    int l = Math.max(0, x - 1), r = Math.min(w - 1, x + 1);
                    float off = Math.abs(around(difference, up, mid, down, l, x, r)) * (1f / 144f);
                    float color = Math.abs(around(colorDifference, up, mid, down, l, x, r)) * (1f / 144f);
                    int here = mine.light[mid + x] & 0xFF;
                    int edge = Math.abs((mine.light[mid + r] & 0xFF) - (mine.light[mid + l] & 0xFF))
                            + Math.abs((mine.light[down + x] & 0xFF) - (mine.light[up + x] & 0xFF));
                    float usual = noise[here * LEVELS >> 8];
                    float a = off / (1.5f * usual + 0.10f * edge + 0.6f);
                    float b = Math.abs(own) * (1f / 16f) / (4f * usual + 0.25f * edge + 1f);
                    float c = color / (1.8f * usualColor + 0.05f * edge + 1f);
                    float worst = Math.max(a, Math.max(b, c));
                    float t = worst <= 0.6f ? 1f : worst >= 1.4f ? 0f : (1.4f - worst) * 1.25f;
                    trust[mid + x] = (byte) (t * FULL + 0.5f);
                }
            }
        });
        return trust;
    }

    private static int sample(byte[] from, int p, int w, int wa, int wb, int wc, int wd) {
        return (from[p] & 0xFF) * wa + (from[p + 1] & 0xFF) * wb + (from[p + w] & 0xFF) * wc
                + (from[p + w + 1] & 0xFF) * wd;
    }

    private static int around(short[] v, int up, int mid, int down, int l, int x, int r) {
        return v[up + l] + v[up + x] + v[up + r] + v[mid + l] + v[mid + x] + v[mid + r]
                + v[down + l] + v[down + x] + v[down + r];
    }

    /** Usual size of a difference, ignoring the part of the picture that moved. */
    private static float spread(short[] difference) {
        int[] counts = new int[513];
        int total = 0;
        for (int i = 0; i < difference.length; i += 7, total++) counts[Math.min(512, Math.abs(difference[i]))]++;
        int sum = 0, at = 0;
        while (sum < total * 0.4f) sum += counts[at++];
        return at / 16f / 0.524f;
    }

    private void measureNoise(short[] difference, Grey mine) {
        int[][] counts = new int[LEVELS][513];
        int[] totals = new int[LEVELS];
        for (int i = 0; i < difference.length; i += 7) {
            int level = (mine.light[i] & 0xFF) * LEVELS / 256;
            counts[level][Math.min(512, Math.abs(difference[i]))]++;
            totals[level]++;
        }
        for (int level = 0; level < LEVELS; level++) {
            if (totals[level] < 200) continue;
            int half = 0, at = 0;
            // The lower part is untouched by things that move
            while (half < totals[level] * 0.4f) half += counts[level][at++];
            float spread = at / 16f / 0.524f;
            noise[level] = Math.max(0.5f, Math.min(14f, frames == 1 ? spread : Math.min(noise[level] * 1.2f, spread)));
        }
    }

    private void blend(Picture frame, Alignment moved, byte[] trust, int from, int to) {
        int[][] mx = new int[to - from][width];
        int[][] my = new int[to - from][width];
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int y = from; y < to; y++) {
            int[] line = my[y - from];
            moved.row(y, width, mx[y - from], line);
            for (int x = 0; x < width; x += 16) {
                low = Math.min(low, line[x]);
                high = Math.max(high, line[x]);
            }
        }
        int first = Math.max(0, Math.min(height - 1, from + (low >> 4) - 2));
        int last = Math.max(first, Math.min(height - 1, to + (high >> 4) + 3));
        int[] rows = new int[width * (last - first + 1)];
        frame.read(rows, first, last - first + 1);
        int halfW = reference[0].width, halfH = reference[0].height;
        for (int y = from; y < to; y++) {
            int at = y * width;
            int trustRow = Math.min(halfH - 1, y >> 1) * halfW;
            int[] rowX = mx[y - from], rowY = my[y - from];
            for (int x = 0; x < width; x++, at++) {
                int w = trust[trustRow + Math.min(halfW - 1, x >> 1)];
                if (w == 0) continue;
                int sx = x * 16 + rowX[x], sy = y * 16 + rowY[x];
                int ix = sx >> 4, iy = sy >> 4;
                if (ix < 0 || iy < first || ix + 1 >= width || iy + 1 > last) continue;
                int fx = sx & 15, fy = sy & 15;
                int p = (iy - first) * width + ix;
                int a = rows[p], b = rows[p + 1], c = rows[p + width], d = rows[p + width + 1];
                int wa = (16 - fx) * (16 - fy), wb = fx * (16 - fy), wc = (16 - fx) * fy, wd = fx * fy;
                // Red and blue together; every sum stays within its 16 bits
                int both = (a & 0xFF00FF) * wa + (b & 0xFF00FF) * wb + (c & 0xFF00FF) * wc + (d & 0xFF00FF) * wd
                        + 0x800080;
                int g = (a >> 8 & 0xFF) * wa + (b >> 8 & 0xFF) * wb + (c >> 8 & 0xFF) * wc + (d >> 8 & 0xFF) * wd;
                red[at] += (short) ((both >>> 24) * w);
                blue[at] += (short) ((both >> 8 & 0xFF) * w);
                green[at] += (short) ((g + 128 >> 8) * w);
                weight[at] += (byte) w;
            }
        }
    }

    /** Brings out shadows and detail and writes the merged picture. */
    public void finish(Picture out) {
        ToneMap tones = new ToneMap(reference[2]);
        workers.strips(height, 32, (from, to) -> develop(out, tones, from, to));
    }

    private void develop(Picture out, ToneMap tones, int from, int to) {
        int reach = 2;
        int first = Math.max(0, from - reach);
        int last = Math.min(height, to + reach);
        int rows = last - first;
        float[] light = new float[width * rows];
        for (int y = 0, i = 0, at = first * width; y < rows; y++) {
            for (int x = 0; x < width; x++, i++, at++) {
                light[i] = (red[at] + 2 * green[at] + blue[at]) / (4f * weight[at]);
            }
        }
        float[] soft = blur(light, rows, 1);
        float[] softer = blur(light, rows, 2);
        float[] gains = new float[width];
        int[] pixels = new int[width * (to - from)];
        for (int y = from; y < to; y++) {
            int i = (y - first) * width;
            int at = y * width;
            int target = (y - from) * width;
            tones.row(y, width, height, gains);
            for (int x = 0; x < width; x++, i++, at++, target++) {
                float l = light[i];
                int w = weight[at];
                float usual = noise[Math.max(0, Math.min(LEVELS - 1, (int) (l * LEVELS / 256f)))];
                // Averaging has already removed part of the noise; the rest must not be sharpened
                float left = usual * remaining[w];
                float fine = beyond(l - soft[i], left * 0.75f);
                float broad = beyond(soft[i] - softer[i], left * 0.35f);
                float sharp = soft[i] + fine * 1.9f + broad * 0.25f;
                // Only little beyond what is already there, or bright lines would frame every edge
                int up = i >= width ? i - width : i, down = i + width < light.length ? i + width : i;
                int before = x > 0 ? i - 1 : i, after = x < width - 1 ? i + 1 : i;
                float min = Math.min(l, Math.min(Math.min(light[up], light[down]), Math.min(light[before], light[after])));
                float max = Math.max(l, Math.max(Math.max(light[up], light[down]), Math.max(light[before], light[after])));
                float slack = 3f + 0.12f * (max - min);
                sharp = Math.max(min - slack, Math.min(max + slack, sharp));
                float change = sharp - l;
                float scale = gains[x] / w;
                int r = clamp((red[at] * scale) + change * gains[x]);
                int g = clamp((green[at] * scale) + change * gains[x]);
                int b = clamp((blue[at] * scale) + change * gains[x]);
                pixels[target] = 0xFF000000 | r << 16 | g << 8 | b;
            }
        }
        out.write(pixels, from, to - from);
    }

    /** The part of a difference that is larger than the noise. */
    private static float beyond(float value, float noise) {
        float size = Math.abs(value);
        if (size <= noise * 0.3f) return 0f;
        // Grows smoothly into the full value
        float keep = size >= noise * 2.5f ? 1f : (size - noise * 0.3f) / (noise * 2.2f);
        return value * keep;
    }

    /** Weighted average with {@code reach} neighbors on each side, nearer ones counting more. */
    private float[] blur(float[] in, int rows, int reach) {
        float inner = reach == 1 ? 0.5f : 3f / 9f, next = reach == 1 ? 0.25f : 2f / 9f, outer = reach == 1 ? 0f : 1f / 9f;
        float[] wide = new float[in.length];
        for (int y = 0; y < rows; y++) {
            int row = y * width, end = row + width - 1;
            for (int i = row; i <= end; i++) {
                if (i - 2 < row || i + 2 > end) {
                    wide[i] = in[i] * inner + (in[Math.max(row, i - 1)] + in[Math.min(end, i + 1)]) * next
                            + (in[Math.max(row, i - 2)] + in[Math.min(end, i + 2)]) * outer;
                } else {
                    wide[i] = in[i] * inner + (in[i - 1] + in[i + 1]) * next + (in[i - 2] + in[i + 2]) * outer;
                }
            }
        }
        float[] out = new float[in.length];
        for (int y = 0; y < rows; y++) {
            int c = y * width, u = Math.max(0, y - 1) * width, d = Math.min(rows - 1, y + 1) * width;
            int uu = Math.max(0, y - 2) * width, dd = Math.min(rows - 1, y + 2) * width;
            for (int x = 0; x < width; x++) {
                out[c + x] = wide[c + x] * inner + (wide[u + x] + wide[d + x]) * next
                        + (wide[uu + x] + wide[dd + x]) * outer;
            }
        }
        return out;
    }

    private static int clamp(float v) {
        return v <= 0f ? 0 : v >= 255f ? 255 : (int) (v + 0.5f);
    }

    @Override
    public void close() {
        workers.close();
    }
}
