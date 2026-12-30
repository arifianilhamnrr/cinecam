package id.ginkgo.cinezoom.scan;

import com.google.zxing.LuminanceSource;

/** A grey picture for ZXing that can also be read sideways, for upright barcodes. */
final class LumaSource extends LuminanceSource {
    private final byte[] luma;

    LumaSource(byte[] luma, int width, int height) {
        super(width, height);
        this.luma = luma;
    }

    @Override
    public byte[] getRow(int y, byte[] row) {
        int w = getWidth();
        byte[] out = row != null && row.length >= w ? row : new byte[w];
        System.arraycopy(luma, y * w, out, 0, w);
        return out;
    }

    @Override
    public byte[] getMatrix() {
        return luma;
    }

    @Override
    public boolean isRotateSupported() {
        return true;
    }

    @Override
    public LuminanceSource rotateCounterClockwise() {
        int w = getWidth();
        int h = getHeight();
        byte[] turned = new byte[w * h];
        for (int y = 0; y < w; y++) {
            int from = w - 1 - y;
            int to = y * h;
            for (int x = 0; x < h; x++, from += w) turned[to + x] = luma[from];
        }
        return new LumaSource(turned, h, w);
    }
}
