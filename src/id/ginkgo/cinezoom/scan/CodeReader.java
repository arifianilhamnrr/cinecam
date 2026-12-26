package id.ginkgo.cinezoom.scan;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.ResultPoint;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Finds a QR code or barcode in viewfinder frames. Every frame is searched for QR codes, the
 * rarer kinds take turns so that a slow phone keeps up. Not thread safe.
 */
public final class CodeReader {
    /** A code and where it is. */
    public static final class Detection {
        public final String text;
        public final BarcodeFormat format;
        /** Four corners as x, y pairs, each 0..1 of the frame. */
        public final float[] corners;

        Detection(String text, BarcodeFormat format, float[] corners) {
            this.text = text;
            this.format = format;
            this.corners = corners;
        }
    }

    private enum Search { QR, QR_INVERTED, BARCODE, MATRIX }

    private static final Search[] TURNS = {Search.BARCODE, Search.QR_INVERTED, Search.BARCODE, Search.MATRIX};
    private static final Set<BarcodeFormat> BARCODES = EnumSet.of(
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.CODE_93, BarcodeFormat.ITF);
    private static final Set<BarcodeFormat> MATRICES = EnumSet.of(
            BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417);

    private final QRCodeMultiReader qr = new QRCodeMultiReader();
    private final MultiFormatReader barcodes = reader(BARCODES);
    private final MultiFormatReader matrices = reader(MATRICES);
    private final Map<DecodeHintType, Object> qrHints = hints(EnumSet.of(BarcodeFormat.QR_CODE));
    private int turn = 0;
    /** The search that found something last; tried first to follow the code. */
    private Search following;
    private int misses = 0;
    private String unconfirmed;

    private static Map<DecodeHintType, Object> hints(Set<BarcodeFormat> formats) {
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, formats);
        // Shorter ITF codes turn up by accident in stripes and text
        hints.put(DecodeHintType.ALLOWED_LENGTHS, new int[]{14});
        return hints;
    }

    private static MultiFormatReader reader(Set<BarcodeFormat> formats) {
        MultiFormatReader reader = new MultiFormatReader();
        reader.setHints(hints(formats));
        return reader;
    }

    /** @return the code nearest to the center, or null. */
    public Detection read(byte[] luma, int width, int height) {
        Search rare = TURNS[turn++ % TURNS.length];
        Search first = following != null ? following : Search.QR;
        Search second = first == Search.QR ? rare : Search.QR;
        LumaSource source = new LumaSource(luma, width, height);
        for (Search search : new Search[]{first, second}) {
            Result result = search(search, source);
            if (result == null || result.getText() == null || result.getText().isEmpty()) continue;
            following = search;
            misses = 0;
            // Barcodes have weak checksums: believe them once two frames agree
            if (search == Search.BARCODE && !result.getText().equals(unconfirmed)) {
                unconfirmed = result.getText();
                return null;
            }
            float[] corners = corners(result, width, height);
            if (corners != null) return new Detection(result.getText(), result.getBarcodeFormat(), corners);
        }
        if (following != null && ++misses > 3) {
            following = null;
            unconfirmed = null;
        }
        return null;
    }

    private Result search(Search search, LumaSource source) {
        try {
            switch (search) {
                case BARCODE: return barcodes.decodeWithState(bitmap(source));
                case MATRIX: return matrices.decodeWithState(bitmap(source));
                case QR_INVERTED: return nearestQr(bitmap(source.invert()), source);
                default: return nearestQr(bitmap(source), source);
            }
        } catch (ReaderException | RuntimeException e) {
            return null; // nothing there; ZXing also trips over some damaged codes
        }
    }

    private static BinaryBitmap bitmap(LuminanceSource source) {
        return new BinaryBitmap(new HybridBinarizer(source));
    }

    private Result nearestQr(BinaryBitmap bitmap, LumaSource source) throws ReaderException {
        Result best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Result r : qr.decodeMultiple(bitmap, qrHints)) {
            ResultPoint[] p = r.getResultPoints();
            if (p == null || p.length < 3) continue;
            // Bottom left and top right finder patterns: their middle is the middle of the code
            double distance = Math.hypot((p[0].getX() + p[2].getX() - source.getWidth()) / 2,
                    (p[0].getY() + p[2].getY() - source.getHeight()) / 2);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = r;
            }
        }
        return best;
    }

    private static float[] corners(Result result, int width, int height) {
        ResultPoint[] all = result.getResultPoints();
        if (all == null) return null;
        ResultPoint[] p = Arrays.stream(all).filter(point -> point != null).toArray(ResultPoint[]::new);
        float[] c;
        if (result.getBarcodeFormat() == BarcodeFormat.QR_CODE && p.length >= 3) {
            // The points are the middles of the finder patterns, a little inside the code
            c = new float[]{p[1].getX(), p[1].getY(), p[2].getX(), p[2].getY(),
                    p[2].getX() + p[0].getX() - p[1].getX(), p[2].getY() + p[0].getY() - p[1].getY(),
                    p[0].getX(), p[0].getY()};
            grow(c, 1.35f);
        } else if (BARCODES.contains(result.getBarcodeFormat()) && p.length >= 2) {
            // Only the scanned line is known; show a band around it
            float nx = (p[1].getY() - p[0].getY()) * 0.2f;
            float ny = (p[0].getX() - p[1].getX()) * 0.2f;
            c = new float[]{p[0].getX() + nx, p[0].getY() + ny, p[1].getX() + nx, p[1].getY() + ny,
                    p[1].getX() - nx, p[1].getY() - ny, p[0].getX() - nx, p[0].getY() - ny};
            grow(c, 1.08f);
        } else if (p.length >= 3) {
            float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = 0f, b = 0f;
            for (ResultPoint point : p) {
                l = Math.min(l, point.getX());
                r = Math.max(r, point.getX());
                t = Math.min(t, point.getY());
                b = Math.max(b, point.getY());
            }
            c = new float[]{l, t, r, t, r, b, l, b};
            grow(c, 1.12f);
        } else {
            return null;
        }
        for (int i = 0; i < c.length; i += 2) {
            c[i] /= width;
            c[i + 1] /= height;
        }
        return c;
    }

    private static void grow(float[] c, float factor) {
        float cx = (c[0] + c[2] + c[4] + c[6]) / 4f;
        float cy = (c[1] + c[3] + c[5] + c[7]) / 4f;
        for (int i = 0; i < c.length; i += 2) {
            c[i] = cx + (c[i] - cx) * factor;
            c[i + 1] = cy + (c[i + 1] - cy) * factor;
        }
    }
}
