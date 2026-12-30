package id.ginkgo.cinezoom.gl;

import java.util.ArrayList;
import java.util.List;

/**
 * Compares how the camera picture moves with what the gyroscope says, and finds out how far
 * their clocks are apart and whether the lens data is right. Both differ from phone to phone.
 */
public final class GyroCalibrator {
    public static final int WIDTH = 160;
    public static final int HEIGHT = 284;
    private static final int PAIRS = 80;
    private static final long SEARCH_NS = 45_000_000L;
    private static final long STEP_NS = 1_000_000L;

    /** What has to be applied to make picture and gyroscope agree. */
    public static final class Result {
        public final long offsetNs;
        public final float scaleX;
        public final float scaleY;

        Result(long offsetNs, float scaleX, float scaleY) {
            this.offsetNs = offsetNs;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
        }
    }

    private static final class Pair {
        long from, to;
        double x, y;
    }

    private final List<Pair> pairs = new ArrayList<>();
    private float[] lastColumns, lastRows;
    private long lastNs;

    /** Adds one small frame; rows start at the bottom, as read from OpenGL. */
    public void add(byte[] rgba, long middleNs) {
        float[] columns = new float[WIDTH];
        float[] rows = new float[HEIGHT];
        for (int y = 0, i = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++, i += 4) {
                int light = (rgba[i] & 0xFF) + 2 * (rgba[i + 1] & 0xFF) + (rgba[i + 2] & 0xFF);
                columns[x] += light;
                rows[y] += light;
            }
        }
        flatten(columns);
        flatten(rows);
        if (lastColumns != null && middleNs - lastNs > 5_000_000L && middleNs - lastNs < 80_000_000L) {
            double x = moved(lastColumns, columns);
            double y = moved(lastRows, rows);
            if (!Double.isNaN(x) && !Double.isNaN(y)) {
                Pair pair = new Pair();
                pair.from = lastNs;
                pair.to = middleNs;
                pair.x = x;
                pair.y = y;
                pairs.add(pair);
            }
        }
        // The gyroscope readings of older frames are gone
        pairs.removeIf(old -> middleNs - old.from > 4_300_000_000L);
        lastColumns = columns;
        lastRows = rows;
        lastNs = middleNs;
    }

    public boolean isReady() {
        return pairs.size() >= PAIRS;
    }

    /** @return null when the picture did not follow the phone clearly, for example with a moving subject */
    public Result solve(VideoStabilizer.History history, VideoStabilizer.Optics optics) {
        double best = 0;
        Result result = null;
        int steps = (int) (SEARCH_NS / STEP_NS);
        double[] scores = new double[2 * steps + 1];
        double[][] fits = new double[scores.length][];
        for (int s = -steps; s <= steps; s++) {
            double[] fit = compare(history, optics, s * STEP_NS);
            fits[s + steps] = fit;
            scores[s + steps] = fit == null ? 0 : fit[0];
        }
        int at = 0;
        for (int i = 1; i < scores.length; i++) if (scores[i] > scores[at]) at = i;
        best = scores[at];
        // At the end of the range there may be a better match beyond
        if (best < 0.85 || at == 0 || at == scores.length - 1) return null;
        double bend = scores[at - 1] - 2 * best + scores[at + 1];
        double part = bend < 0 ? 0.5 * (scores[at - 1] - scores[at + 1]) / bend : 0;
        long offset = (long) ((at - steps + part) * STEP_NS);
        result = new Result(offset, limit(fits[at][1]), limit(fits[at][2]));
        return result;
    }

    private static float limit(double scale) {
        double size = Math.max(0.7, Math.min(1.4, Math.abs(scale)));
        return (float) (scale < 0 ? -size : size);
    }

    /** @return how well both agree (0..1) and the scale for x and y, or null without enough movement */
    private double[] compare(VideoStabilizer.History history, VideoStabilizer.Optics optics, long offset) {
        double xx = 0, yy = 0, px = 0, py = 0, mx = 0, my = 0;
        for (Pair pair : pairs) {
            double[] from = history.at(pair.from + offset);
            double[] to = history.at(pair.to + offset);
            if (from == null || to == null) return null;
            float[] expected = VideoStabilizer.shift(VideoStabilizer.toVector(
                    VideoStabilizer.multiply(VideoStabilizer.conjugate(from), to)), optics);
            px += expected[0] * expected[0];
            py += expected[1] * expected[1];
            mx += pair.x * pair.x;
            my += pair.y * pair.y;
            xx += expected[0] * pair.x;
            yy += expected[1] * pair.y;
        }
        double floor = pairs.size() * 1e-6; // a thousandth of the picture per frame
        boolean useX = px > floor, useY = py > floor;
        if (!useX || !useY || mx <= 0 || my <= 0) return null;
        // Each direction is judged by itself, so that a reversed one is noticed as well
        double agreeX = Math.abs(xx) / Math.sqrt(px * mx);
        double agreeY = Math.abs(yy) / Math.sqrt(py * my);
        return new double[]{(agreeX + agreeY) / 2, xx / px, yy / py};
    }

    /** Removes slow changes of brightness, which would hide the movement. */
    private static void flatten(float[] line) {
        int reach = 8;
        float[] sum = new float[line.length + 1];
        for (int i = 0; i < line.length; i++) sum[i + 1] = sum[i] + line[i];
        for (int i = 0; i < line.length; i++) {
            int from = Math.max(0, i - reach);
            int to = Math.min(line.length, i + reach + 1);
            line[i] -= (sum[to] - sum[from]) / (to - from);
        }
    }

    /** How far a line of brightness moved, as a part of its length; NaN when unclear. */
    static double moved(float[] before, float[] after) {
        int n = before.length;
        int reach = n / 10;
        double[] cost = new double[2 * reach + 1];
        double sum = 0;
        int best = 0;
        for (int s = -reach; s <= reach; s++) {
            double c = 0;
            int from = Math.max(0, s) + 4;
            int to = Math.min(n, n + s) - 4;
            for (int i = from; i < to; i++) {
                double d = after[i] - before[i - s];
                c += d * d;
            }
            cost[s + reach] = c / (to - from);
            sum += cost[s + reach];
            if (cost[s + reach] < cost[best]) best = s + reach;
        }
        if (best == 0 || best == cost.length - 1 || cost[best] > 0.35 * sum / cost.length) return Double.NaN;
        double bend = cost[best - 1] - 2 * cost[best] + cost[best + 1];
        double part = bend > 0 ? 0.5 * (cost[best - 1] - cost[best + 1]) / bend : 0;
        return (best - reach + part) / n;
    }
}
