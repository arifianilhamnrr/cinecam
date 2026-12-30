package id.ginkgo.cinezoom.model;

/** Measures of a Live Photo clip that has to look exactly like its still. */
public final class ClipLayout {
    private ClipLayout() {}

    /**
     * A video size with the shape of the photo. Encoders want widths in steps of 16 and even
     * heights, so the width whose height comes out closest is taken.
     *
     * @return width and height
     */
    public static int[] sizeLike(int photoW, int photoH) {
        boolean tall = photoH >= photoW;
        double ratio = tall ? photoH / (double) photoW : photoW / (double) photoH;
        int bestShort = 1080 / 16 * 16, bestLong = 0;
        double bestError = Double.MAX_VALUE;
        for (int s = 960; s <= 1088; s += 16) {
            int l = (int) Math.round(s * ratio / 2) * 2;
            if (l > 1920) continue;
            double error = Math.abs(l / (double) s - ratio) / ratio;
            // Prefer larger ones when equally good
            if (error < bestError - 0.0001 || error < bestError + 0.0001 && s > bestShort) {
                bestError = Math.min(bestError, error);
                bestShort = s;
                bestLong = l;
            }
        }
        if (bestLong == 0) { // very long pictures
            bestLong = 1920;
            bestShort = Math.max(16, (int) Math.round(1920 / ratio / 16) * 16);
        }
        return tall ? new int[]{bestShort, bestLong} : new int[]{bestLong, bestShort};
    }

    /**
     * The picture's place in OpenGL's window: from the bottom left, and turned along when the
     * file is stored sideways, to be turned clockwise by the player.
     *
     * @return x, y, width and height
     */
    public static int[] viewport(int left, int top, int width, int height, int frameHeight, boolean sideways) {
        return sideways ? new int[]{top, left, height, width}
                : new int[]{left, frameHeight - top - height, width, height};
    }
}
