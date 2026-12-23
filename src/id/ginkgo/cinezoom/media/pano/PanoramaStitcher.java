package id.ginkgo.cinezoom.media.pano;

/**
 * Builds a sweep panorama from the frames of a camera that is turned on the spot.
 *
 * <p>Every frame is first bent onto a cylinder, where turning the camera becomes a plain
 * sideways shift. The shift against the last used frame is measured from the pictures (the
 * gyroscope only narrows the search, or stands in on blank walls and skies), and the new
 * middle part of the frame is feathered onto the canvas. Free of Android types.</p>
 */
public final class PanoramaStitcher {
    public enum Status {
        /** First frame taken, or the direction is not clear yet. */
        WAITING,
        /** The canvas grew, or will with a little more movement. */
        ADDED,
        /** No forward movement. */
        STILL,
        /** Moved too far to connect; go back a little. */
        TOO_FAST,
        /** The frames could not be matched. */
        LOST,
        /** The canvas is full. */
        FULL
    }

    private final int frameW, frameH;
    private final float focal;
    /** Size of a frame after bending. */
    final int w, h;
    private final int[] table;
    private final int[] weights;

    private final int maxWidth, canvasH, margin;
    private final int[] canvas;

    private int[] reference;
    private byte[][] referencePyramid;
    private int referenceX, referenceY;
    private float referenceAngle = Float.NaN;
    private int minY, maxY;
    /** +1 panning right, -1 left (frames are mirrored internally), 0 not yet known. */
    private int direction = 0;
    private float lastShift = 0f;
    /** The gyroscope has agreed with the pictures, so it may stand in for them. */
    private boolean angleTrusted = false;
    private int pasted = 0;

    /**
     * @param focalPx focal length in frame pixels
     * @param maxWidth widest panorama in pixels
     */
    public PanoramaStitcher(int frameW, int frameH, float focalPx, int maxWidth) {
        this.frameW = frameW;
        this.frameH = frameH;
        this.focal = focalPx;
        float halfAngle = (float) Math.atan(frameW / 2f / focalPx);
        w = ((int) (2 * focalPx * halfAngle)) & ~7;
        h = ((int) (frameH * Math.cos(halfAngle))) & ~7;
        table = new int[w * h];
        weights = new int[w * h];
        for (int y = 0; y < h; y++) {
            float v = (y + 0.5f - h / 2f) / focalPx;
            for (int x = 0; x < w; x++) {
                double theta = (x + 0.5f - w / 2f) / focalPx;
                float sx = (float) (focalPx * Math.tan(theta)) + frameW / 2f - 0.5f;
                float sy = (float) (v / Math.cos(theta)) * focalPx + frameH / 2f - 0.5f;
                sx = Math.max(0f, Math.min(frameW - 1.001f, sx));
                sy = Math.max(0f, Math.min(frameH - 1.001f, sy));
                int x0 = (int) sx;
                int y0 = (int) sy;
                table[y * w + x] = y0 * frameW + x0;
                weights[y * w + x] = ((int) ((sx - x0) * 255f) << 8) | (int) ((sy - y0) * 255f);
            }
        }
        this.maxWidth = Math.max(w, maxWidth);
        margin = h / 8;
        canvasH = h + 2 * margin;
        canvas = new int[this.maxWidth * canvasH];
    }

    /** Panorama width so far. */
    public int width() {
        return pasted == 0 ? 0 : referenceX + w;
    }

    public int height() {
        return h;
    }

    public int direction() {
        return direction;
    }

    /** Share of the maximum width that is filled. */
    public float progress() {
        return width() / (float) maxWidth;
    }

    /**
     * @param argb  upright frame of the size given to the constructor
     * @param angle how far the camera has turned to the right since the start, in radians,
     *              or NaN without a gyroscope
     */
    public Status add(int[] argb, float angle) {
        int[] bent = bend(argb);
        if (direction < 0) mirror(bent, w, h);
        byte[][] pyramid = pyramid(bent);
        if (reference == null) {
            take(bent, pyramid, 0, margin, angle);
            return Status.WAITING;
        }

        float sign = direction < 0 ? -1f : 1f;
        float predicted = Float.isNaN(angle) || Float.isNaN(referenceAngle)
                ? Float.NaN : sign * focal * (angle - referenceAngle);
        Match match = match(referencePyramid, pyramid, predicted);
        // Until the gyroscope has proved right, also look everywhere and take what clearly fits better
        if (!Float.isNaN(predicted) && (match == null || !angleTrusted)) {
            Match anywhere = match(referencePyramid, pyramid, Float.NaN);
            if (anywhere != null && (match == null || anywhere.cost < match.cost * 0.8f)) match = anywhere;
        }
        if (match == null) {
            // Blank wall or sky: only a gyroscope that proved right may stand in
            if (Float.isNaN(predicted) || !angleTrusted) return Status.LOST;
            match = new Match(Math.round(predicted), 0, 0f);
        } else if (!Float.isNaN(predicted) && Math.abs(match.dx) > w * 0.02f
                && Math.abs(match.dx - predicted) < Math.abs(match.dx) * 0.25f) {
            angleTrusted = true;
        }
        int dx = match.dx;
        if (Math.abs(dx) > w * 0.55f) return Status.TOO_FAST;

        if (direction == 0) {
            if (Math.abs(dx) < w * 0.03f) return Status.WAITING;
            direction = dx > 0 ? 1 : -1;
            if (direction < 0) {
                // Work mirrored from here on, so that the sweep always runs to the right
                mirror(bent, w, h);
                pyramid = pyramid(bent);
                mirror(reference, w, h);
                referencePyramid = pyramid(reference);
                paste(reference, 0, margin, 0, 0);
                dx = -dx;
            }
        }
        if (dx < w * 0.04f) return dx < -w * 0.01f ? Status.STILL : Status.ADDED;

        int x = referenceX + dx;
        int y = referenceY + match.dy;
        if (x + w > maxWidth) return Status.FULL;
        // Join halfway between the two frame centers, where both are least distorted
        paste(bent, x, y, w / 2 - dx / 2, Math.max(4, w / 32));
        lastShift = dx;
        take(bent, pyramid, x, y, angle);
        return Status.ADDED;
    }

    private void take(int[] bent, byte[][] pyramid, int x, int y, float angle) {
        if (reference == null) {
            paste(bent, x, y, 0, 0);
            minY = maxY = y;
        }
        reference = bent;
        referencePyramid = pyramid;
        referenceX = x;
        referenceY = y;
        referenceAngle = angle;
        minY = Math.min(minY, y);
        maxY = Math.max(maxY, y);
        pasted++;
    }

    private void paste(int[] frame, int x, int y, int seam, int feather) {
        int from = Math.max(0, seam - feather);
        for (int row = 0; row < h; row++) {
            int cy = y + row;
            if (cy < 0 || cy >= canvasH) continue;
            int target = cy * maxWidth + x;
            int source = row * w;
            for (int col = from; col < w; col++) {
                int pixel = frame[source + col];
                int old = canvas[target + col];
                if (col < seam + feather && old != 0) {
                    int a = (col - (seam - feather)) * 256 / Math.max(1, 2 * feather);
                    pixel = mix(old, pixel, Math.max(0, Math.min(256, a)));
                }
                canvas[target + col] = pixel;
            }
        }
    }

    private static int mix(int a, int b, int weight) {
        int rb = ((a & 0xFF00FF) * (256 - weight) + (b & 0xFF00FF) * weight) >>> 8;
        int g = ((a & 0x00FF00) * (256 - weight) + (b & 0x00FF00) * weight) >>> 8;
        return 0xFF000000 | (rb & 0xFF00FF) | (g & 0x00FF00);
    }

    private int[] bend(int[] frame) {
        int[] out = new int[w * h];
        for (int i = 0; i < out.length; i++) {
            int at = table[i];
            int wx = weights[i] >> 8;
            int wy = weights[i] & 0xFF;
            out[i] = mix(mix(frame[at], frame[at + 1], wx),
                    mix(frame[at + frameW], frame[at + frameW + 1], wx), wy);
        }
        return out;
    }

    private static void mirror(int[] pixels, int width, int height) {
        for (int y = 0; y < height; y++) {
            for (int a = y * width, b = a + width - 1; a < b; a++, b--) {
                int t = pixels[a];
                pixels[a] = pixels[b];
                pixels[b] = t;
            }
        }
    }

    // ==================== Matching ====================

    private static final class Match {
        final int dx, dy;
        /** Remaining difference between the pictures; lower fits better. */
        final float cost;

        Match(int dx, int dy, float cost) {
            this.dx = dx;
            this.dy = dy;
            this.cost = cost;
        }
    }

    /** Gray versions at 1/2, 1/4 and 1/8 size. */
    private byte[][] pyramid(int[] bent) {
        byte[][] levels = new byte[3][];
        int lw = w / 2, lh = h / 2;
        byte[] half = new byte[lw * lh];
        for (int y = 0; y < lh; y++) {
            for (int x = 0; x < lw; x++) {
                int p = bent[y * 2 * w + x * 2];
                int q = bent[(y * 2 + 1) * w + x * 2 + 1];
                half[y * lw + x] = (byte) ((gray(p) + gray(q)) >> 1);
            }
        }
        levels[0] = half;
        for (int level = 1; level < 3; level++) {
            int pw = lw;
            lw /= 2;
            lh /= 2;
            byte[] small = new byte[lw * lh];
            byte[] big = levels[level - 1];
            for (int y = 0; y < lh; y++) {
                for (int x = 0; x < lw; x++) {
                    int i = y * 2 * pw + x * 2;
                    small[y * lw + x] = (byte) (((big[i] & 0xFF) + (big[i + 1] & 0xFF)
                            + (big[i + pw] & 0xFF) + (big[i + pw + 1] & 0xFF)) >> 2);
                }
            }
            levels[level] = small;
        }
        return levels;
    }

    private static int gray(int p) {
        return (((p >> 16) & 0xFF) * 77 + ((p >> 8) & 0xFF) * 150 + (p & 0xFF) * 29) >> 8;
    }

    /** @return the shift {@code current(x, y) = reference(x + dx, y + dy)}, or null if unsure. */
    private Match match(byte[][] ref, byte[][] current, float predicted) {
        int lw = w / 8, lh = h / 8;
        int low, high;
        if (!Float.isNaN(predicted)) {
            int radius = Math.max(3, lw / 8);
            low = Math.round(predicted / 8f) - radius;
            high = Math.round(predicted / 8f) + radius;
        } else {
            int last = Math.round(lastShift / 8f);
            low = Math.min(-lw / 4, last - lw / 4);
            high = Math.max(lw / 4, last + lw / 4);
        }
        low = Math.max(low, -lw * 2 / 3);
        high = Math.min(high, lw * 2 / 3);
        int reach = Math.max(2, lh / 24);

        float best = Float.MAX_VALUE;
        int bx = 0, by = 0;
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dx = low; dx <= high; dx++) {
                float cost = cost(ref[2], current[2], lw, lh, dx, dy, 2);
                if (cost < best) {
                    best = cost;
                    bx = dx;
                    by = dy;
                }
            }
        }
        // Unsure when the picture is nearly flat or the best position still fits badly
        float spread = spread(ref[2]);
        if (spread < 4f || best > spread * 0.6f) return null;

        float remaining = best;
        for (int level = 1; level >= 0; level--) {
            int pw = w >> (level + 1), ph = h >> (level + 1);
            int cx = bx * 2, cy = by * 2;
            float refined = Float.MAX_VALUE;
            for (int dy = cy - 2; dy <= cy + 2; dy++) {
                for (int dx = cx - 2; dx <= cx + 2; dx++) {
                    float cost = cost(ref[level], current[level], pw, ph, dx, dy, level == 0 ? 5 : 3);
                    if (cost < refined) {
                        refined = cost;
                        remaining = cost;
                        bx = dx;
                        by = dy;
                    }
                }
            }
        }
        return new Match(bx * 2, by * 2, remaining);
    }

    /** Mean absolute difference over the overlap, ignoring an overall brightness change. */
    private static float cost(byte[] ref, byte[] cur, int width, int height, int dx, int dy, int step) {
        int x0 = Math.max(0, -dx), x1 = Math.min(width, width - dx);
        int y0 = Math.max(0, -dy), y1 = Math.min(height, height - dy);
        if (x1 - x0 < width / 4 || y1 - y0 < height / 2) return Float.MAX_VALUE;
        long sum = 0, offset = 0;
        int n = 0;
        for (int y = y0; y < y1; y += step) {
            for (int x = x0; x < x1; x += step) {
                offset += (cur[y * width + x] & 0xFF) - (ref[(y + dy) * width + x + dx] & 0xFF);
                n++;
            }
        }
        int mean = (int) (offset / n);
        for (int y = y0; y < y1; y += step) {
            for (int x = x0; x < x1; x += step) {
                sum += Math.abs((cur[y * width + x] & 0xFF) - (ref[(y + dy) * width + x + dx] & 0xFF) - mean);
            }
        }
        return sum / (float) n;
    }

    private static float spread(byte[] gray) {
        long sum = 0;
        for (byte b : gray) sum += b & 0xFF;
        int mean = (int) (sum / gray.length);
        long deviation = 0;
        for (byte b : gray) deviation += Math.abs((b & 0xFF) - mean);
        return deviation / (float) gray.length;
    }

    // ==================== Output ====================

    public static final class Image {
        public final int[] pixels;
        public final int width, height;

        Image(int[] pixels, int width, int height) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
        }
    }

    /** @return the panorama cropped to the rows every frame covered, or null if too short. */
    public Image finish() {
        if (direction == 0 || pasted < 2) return null;
        int width = width();
        int top = Math.max(0, maxY);
        int bottom = Math.min(canvasH, minY + h);
        if (bottom - top < h / 2) {
            top = margin;
            bottom = margin + h;
        }
        int height = bottom - top;
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            System.arraycopy(canvas, (top + y) * maxWidth, out, y * width, width);
        }
        if (direction < 0) mirror(out, width, height);
        return new Image(out, width, height);
    }

    /** A small picture of the canvas so far, the whole maximum width mapped to {@code tw}. */
    public int[] thumbnail(int tw, int th) {
        int[] out = new int[tw * th];
        int filled = width();
        for (int y = 0; y < th; y++) {
            int row = (margin + y * h / th) * maxWidth;
            for (int x = 0; x < tw; x++) {
                int cx = x * maxWidth / tw;
                if (cx >= filled) continue;
                int column = direction < 0 ? tw - 1 - x : x;
                out[y * tw + column] = canvas[row + cx];
            }
        }
        return out;
    }
}
