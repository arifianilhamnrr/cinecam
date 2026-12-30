package id.ginkgo.cinezoom.media.burst;

import java.util.Arrays;

/**
 * Where every part of the reference picture is found in another frame of the burst. The
 * picture is cut into tiles that move on their own, which covers hand shake, turning and
 * depth alike.
 */
final class Alignment {
    /** Tile size in pixels of the full picture. */
    static final int TILE = 128;

    final int columns;
    final int rows;
    /** Movement of each tile's center in full pixels. */
    final float[] dx;
    final float[] dy;

    private Alignment(int columns, int rows) {
        this.columns = columns;
        this.rows = rows;
        dx = new float[columns * rows];
        dy = new float[columns * rows];
    }

    /** @param reference and other: the pictures at 1/2, 1/4, 1/8 and 1/16 of their size */
    static Alignment find(Grey[] reference, Grey[] other, Workers workers) {
        // The whole picture first, from coarse to fine
        int[] move = {0, 0};
        search(reference[3], other[3], 4, 4, reference[3].width - 8, reference[3].height - 8, move, 12, 1);
        move[0] *= 2;
        move[1] *= 2;
        search(reference[2], other[2], 8, 8, reference[2].width - 16, reference[2].height - 16, move, 2, 2);

        Grey half = reference[0];
        Alignment result = new Alignment((half.width * 2 + TILE - 1) / TILE, (half.height * 2 + TILE - 1) / TILE);
        int[] tileX = new int[result.dx.length];
        int[] tileY = new int[result.dx.length];
        int quarterTile = TILE / 4;
        workers.strips(result.rows, 1, (from, to) -> {
            for (int row = from; row < to; row++) {
                for (int col = 0; col < result.columns; col++) {
                    int[] m = {move[0] * 2, move[1] * 2};
                    // Looking a little around the tile makes plain areas less ambiguous
                    search(reference[1], other[1], col * quarterTile - 8, row * quarterTile - 8,
                            quarterTile + 16, quarterTile + 16, m, 4, 2);
                    tileX[row * result.columns + col] = m[0];
                    tileY[row * result.columns + col] = m[1];
                }
            }
        });
        int[] calmX = median(tileX, result.columns, result.rows);
        int[] calmY = median(tileY, result.columns, result.rows);
        int halfTile = TILE / 2;
        workers.strips(result.rows, 1, (from, to) -> {
            for (int row = from; row < to; row++) {
                for (int col = 0; col < result.columns; col++) {
                    int i = row * result.columns + col;
                    int[] m = {calmX[i] * 2, calmY[i] * 2};
                    float[] fine = search(reference[0], other[0], col * halfTile, row * halfTile,
                            halfTile, halfTile, m, 2, 2);
                    result.dx[i] = fine[0] * 2f;
                    result.dy[i] = fine[1] * 2f;
                }
            }
        });
        smooth(result.dx, result.columns, result.rows);
        smooth(result.dy, result.columns, result.rows);
        return result;
    }

    /**
     * Improves a movement by trying everything within {@code reach}.
     *
     * @return the movement with the part between two pixels
     */
    private static float[] search(Grey a, Grey b, int left, int top, int w, int h, int[] move, int reach, int skip) {
        left = Math.max(0, left);
        top = Math.max(0, top);
        int right = Math.min(a.width, left + w);
        int bottom = Math.min(a.height, top + h);
        int size = 2 * reach + 1;
        long[] cost = new long[size * size];
        int best = -1;
        for (int j = -reach; j <= reach; j++) {
            for (int i = -reach; i <= reach; i++) {
                long c = difference(a, b, left, top, right, bottom, move[0] + i, move[1] + j, skip);
                // Without a clear winner stay near the start
                c += c * (Math.abs(i) + Math.abs(j)) / 256 + Math.abs(i) + Math.abs(j);
                int at = (j + reach) * size + i + reach;
                cost[at] = c;
                if (best < 0 || c < cost[best]) best = at;
            }
        }
        int bi = best % size, bj = best / size;
        float x = move[0] + bi - reach, y = move[1] + bj - reach;
        float px = bi > 0 && bi < size - 1 ? between(cost[best - 1], cost[best], cost[best + 1]) : 0f;
        float py = bj > 0 && bj < size - 1 ? between(cost[best - size], cost[best], cost[best + size]) : 0f;
        move[0] = Math.round(x);
        move[1] = Math.round(y);
        return new float[]{x + px, y + py};
    }

    /** Lowest point of a V through three absolute differences. */
    private static float between(long before, long middle, long after) {
        long steep = Math.max(before, after) - middle;
        if (steep <= 0) return 0f;
        return Math.max(-0.5f, Math.min(0.5f, (before - after) / (2f * steep)));
    }

    private static long difference(Grey a, Grey b, int left, int top, int right, int bottom, int dx, int dy, int skip) {
        // Compare only where both have pixels, and scale up for what is missing
        int l = Math.max(left, -dx), r = Math.min(right, b.width - dx);
        int t = Math.max(top, -dy), u = Math.min(bottom, b.height - dy);
        long wanted = (long) (right - left) * (bottom - top);
        long there = (long) Math.max(0, r - l) * Math.max(0, u - t);
        if (there * 3 < wanted || there == 0) return Long.MAX_VALUE / 1024;
        long sum = 0;
        for (int y = t; y < u; y += skip) {
            int p = y * a.width + l;
            int q = (y + dy) * b.width + l + dx;
            int line = 0;
            for (int x = l; x < r; x += skip, p += skip, q += skip) {
                int d = (a.light[p] & 0xFF) - (b.light[q] & 0xFF);
                line += d < 0 ? -d : d;
            }
            sum += line;
        }
        return sum * wanted / there;
    }

    private static int[] median(int[] values, int columns, int rows) {
        int[] out = new int[values.length];
        int[] near = new int[9];
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < columns; x++) {
                int n = 0;
                for (int j = Math.max(0, y - 1); j <= Math.min(rows - 1, y + 1); j++) {
                    for (int i = Math.max(0, x - 1); i <= Math.min(columns - 1, x + 1); i++) {
                        near[n++] = values[j * columns + i];
                    }
                }
                Arrays.sort(near, 0, n);
                out[y * columns + x] = near[n / 2];
            }
        }
        return out;
    }

    /** Pulls single tiles that disagree with all around them back in line. */
    private static void smooth(float[] values, int columns, int rows) {
        float[] before = values.clone();
        float[] near = new float[9];
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < columns; x++) {
                int n = 0;
                for (int j = Math.max(0, y - 1); j <= Math.min(rows - 1, y + 1); j++) {
                    for (int i = Math.max(0, x - 1); i <= Math.min(columns - 1, x + 1); i++) {
                        near[n++] = before[j * columns + i];
                    }
                }
                Arrays.sort(near, 0, n);
                float middle = near[n / 2];
                float own = before[y * columns + x];
                values[y * columns + x] = Math.abs(own - middle) > 2.5f ? middle : 0.6f * own + 0.4f * middle;
            }
        }
    }

    /**
     * Movement along one row of the full picture in 1/16 pixels, blended between tile centers.
     */
    void row(int y, int width, int[] outX, int[] outY) {
        float v = (y + 0.5f) / TILE - 0.5f;
        int upper = Math.max(0, Math.min(rows - 1, (int) Math.floor(v)));
        int lower = Math.min(rows - 1, upper + 1);
        float part = Math.max(0f, Math.min(1f, v - upper));
        line(dx, upper * columns, lower * columns, part, width, outX);
        line(dy, upper * columns, lower * columns, part, width, outY);
    }

    private void line(float[] values, int upper, int lower, float part, int width, int[] out) {
        int x = 0;
        // In front of the first center, between centers, and behind the last one
        for (int col = -1; col < columns && x < width; col++) {
            int l = Math.max(0, col), r = Math.min(columns - 1, col + 1);
            float left = values[upper + l] * (1 - part) + values[lower + l] * part;
            float right = values[upper + r] * (1 - part) + values[lower + r] * part;
            int end = Math.min(width, (col + 1) * TILE + TILE / 2);
            int at = Math.round(left * 16f * 65536f) + 32768;
            int step = Math.round((right - left) * 16f * 65536f / TILE);
            for (; x < end; x++, at += step) out[x] = at >> 16;
        }
    }
}
