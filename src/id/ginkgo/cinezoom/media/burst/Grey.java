package id.ginkgo.cinezoom.media.burst;

/** A small brightness-only picture. */
final class Grey {
    final int width;
    final int height;
    final byte[] light;

    Grey(int width, int height) {
        this.width = width;
        this.height = height;
        this.light = new byte[width * height];
    }

    int at(int x, int y) {
        x = x < 0 ? 0 : x >= width ? width - 1 : x;
        y = y < 0 ? 0 : y >= height ? height - 1 : y;
        return light[y * width + x] & 0xFF;
    }

    /**
     * The picture at half its size.
     *
     * @param color receives red minus blue around 128, to notice changes of color alone
     */
    static Grey halfOf(Picture picture, Workers workers, Grey[] color) {
        int w = picture.width() / 2;
        int h = picture.height() / 2;
        Grey half = new Grey(w, h);
        Grey tint = new Grey(w, h);
        color[0] = tint;
        int full = picture.width();
        workers.strips(h, 32, (from, to) -> {
            int[] rows = new int[full * (to - from) * 2];
            picture.read(rows, from * 2, (to - from) * 2);
            for (int y = from; y < to; y++) {
                int upper = (y - from) * 2 * full;
                int lower = upper + full;
                int out = y * w;
                for (int x = 0; x < w; x++, upper += 2, lower += 2) {
                    int a = rows[upper], b = rows[upper + 1], c = rows[lower], d = rows[lower + 1];
                    // Red and blue travel in one number
                    int both = (a & 0xFF00FF) + (b & 0xFF00FF) + (c & 0xFF00FF) + (d & 0xFF00FF);
                    int green = (a >> 8 & 0xFF) + (b >> 8 & 0xFF) + (c >> 8 & 0xFF) + (d >> 8 & 0xFF);
                    int red = both >> 16;
                    int blue = both & 0xFFFF;
                    tint.light[out + x] = (byte) (((red - blue) >> 3) + 128);
                    half.light[out + x] = (byte) ((red + 2 * green + blue + 8) >> 4);
                }
            }
        });
        return half;
    }

    Grey half() {
        Grey half = new Grey(width / 2, height / 2);
        for (int y = 0; y < half.height; y++) {
            int upper = y * 2 * width;
            int lower = upper + width;
            for (int x = 0; x < half.width; x++, upper += 2, lower += 2) {
                half.light[y * half.width + x] = (byte) (((light[upper] & 0xFF) + (light[upper + 1] & 0xFF)
                        + (light[lower] & 0xFF) + (light[lower + 1] & 0xFF) + 2) >> 2);
            }
        }
        return half;
    }
}
