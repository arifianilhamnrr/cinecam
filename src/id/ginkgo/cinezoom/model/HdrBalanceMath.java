package id.ginkgo.cinezoom.model;

/**
 * Pure math for CineZoom's real-time Highlight-Protected Auto-EV loop, filmic HDR shadow/highlight
 * tone curve, and bidirectional Ultrawide <-> Main midtone white-balance & brightness matching.
 */
public final class HdrBalanceMath {
    private HdrBalanceMath() {}

    public static final float MAIN_BASE_EV = 0.0f;
    public static final float MAIN_MIN_EV = -1.00f;
    public static final float UW_BASE_EV = -0.33f;
    public static final float UW_MIN_EV = -1.50f;

    /** Neutral starting RGB gain for Redmi Note 8's slightly warm 8MP Ultrawide sensor. */
    public static final float DEFAULT_UW_R = 0.96f;
    public static final float DEFAULT_UW_G = 0.99f;
    public static final float DEFAULT_UW_B = 1.05f;

    public static final class MeterStats {
        public final float clipFrac;
        public final float brightFrac;
        public final float meanLuma;

        public MeterStats(float clipFrac, float brightFrac, float meanLuma) {
            this.clipFrac = clipFrac;
            this.brightFrac = brightFrac;
            this.meanLuma = meanLuma;
        }
    }

    /** Computes highlight clipping and mean luma from an RGBA8888 pixel buffer. */
    public static MeterStats analyzeRgba(byte[] rgba) {
        if (rgba == null || rgba.length < 4) return new MeterStats(0f, 0f, 0.5f);
        int n = rgba.length / 4;
        int clipped = 0;
        int bright = 0;
        double lSum = 0.0;
        for (int i = 0; i < n; i++) {
            int o = i * 4;
            int r = rgba[o] & 0xFF;
            int g = rgba[o + 1] & 0xFF;
            int b = rgba[o + 2] & 0xFF;
            int maxC = Math.max(r, Math.max(g, b));
            float l = (0.299f * r + 0.587f * g + 0.114f * b) / 255.0f;
            lSum += l;
            if (maxC >= 240) clipped++;
            if (l >= 0.84f) bright++;
        }
        return new MeterStats(clipped / (float) n, bright / (float) n, (float) (lSum / n));
    }

    /**
     * Closed-loop highlight-protect EV integrator with deadband (zero AE hunting/pumping).
     * Pulls exposure down gently when bright windows/skies clip while dark interiors stay low,
     * holds completely steady inside the healthy deadband, and relaxes back to baseline when clear.
     */
    public static float stepAutoHdrEv(float currentEvStops, MeterStats stats, boolean isUltrawide) {
        float baseEv = isUltrawide ? UW_BASE_EV : MAIN_BASE_EV;
        float minEv = isUltrawide ? UW_MIN_EV : MAIN_MIN_EV;
        if (stats == null) return clamp(currentEvStops, minEv, baseEv);

        boolean highlightsBlown = stats.clipFrac > 0.024f
                || (stats.brightFrac > 0.10f && stats.meanLuma < 0.64f);
        boolean highlightsCalm = stats.clipFrac < 0.005f
                && stats.brightFrac < 0.038f
                && stats.meanLuma < 0.54f;

        float next = currentEvStops;
        if (highlightsBlown) {
            float step = (stats.clipFrac > 0.07f) ? 0.22f : 0.14f;
            next -= step;
        } else if (highlightsCalm) {
            next += 0.09f;
        }
        return clamp(next, minEv, baseEv);
    }

    /** Converts sensor EV trim (<= 0) into matching GPU shadow recovery strength [0..0.78]. */
    public static float shadowLiftForEv(float evStops, boolean isUltrawide) {
        float trim = Math.max(0f, -evStops);
        float raw = trim * (isUltrawide ? 0.58f : 0.54f);
        return clamp(raw, 0f, 0.78f);
    }

    /** Converts sensor EV trim + scene brightness into gentle highlight shoulder compression [0.20..0.85]. */
    public static float highlightCompressForEv(float evStops, boolean isUltrawide) {
        float trim = Math.max(0f, -evStops);
        float base = isUltrawide ? 0.38f : 0.22f;
        return clamp(base + trim * 0.38f, 0.20f, 0.85f);
    }

    /**
     * Bidirectional midtone-only White Balance & Brightness gain matching Ultrawide to Main.
     * Ignores blown highlights (> 0.84) and crushed shadows (< 0.07) so bright windows never skew WB.
     * Returns null when not enough clean overlapping midtone pixels exist.
     */
    public static float[] computeAuxColorTarget(byte[] mainRgba, byte[] uwRgba) {
        if (mainRgba == null || uwRgba == null) return null;
        int n = Math.min(mainRgba.length, uwRgba.length) / 4;
        double mR = 0, mG = 0, mB = 0;
        double uR = 0, uG = 0, uB = 0;
        int used = 0;
        for (int i = 0; i < n; i++) {
            int o = i * 4;
            double mr = (mainRgba[o] & 0xFF) / 255.0;
            double mg = (mainRgba[o + 1] & 0xFF) / 255.0;
            double mb = (mainRgba[o + 2] & 0xFF) / 255.0;
            double ur = (uwRgba[o] & 0xFF) / 255.0;
            double ug = (uwRgba[o + 1] & 0xFF) / 255.0;
            double ub = (uwRgba[o + 2] & 0xFF) / 255.0;
            double ml = 0.299 * mr + 0.587 * mg + 0.114 * mb;
            double ul = 0.299 * ur + 0.587 * ug + 0.114 * ub;
            if (ml < 0.07 || ml > 0.84 || ul < 0.07 || ul > 0.84) continue;
            if (ur < 0.03 || ug < 0.03 || ub < 0.03) continue;
            mR += mr; mG += mg; mB += mb;
            uR += ur; uG += ug; uB += ub;
            used++;
        }
        if (used < 20) return null;
        mR /= used; mG /= used; mB /= used;
        uR /= used; uG /= used; uB /= used;

        double mLuma = 0.299 * mR + 0.587 * mG + 0.114 * mB;
        double uLuma = 0.299 * uR + 0.587 * uG + 0.114 * uB;
        if (mLuma < 0.07 || uLuma < 0.07) return null;

        // Bidirectional luma match: can BOTH dim over-bright UW and lift darker UW to match Main!
        double lumaGain = clampD(mLuma / uLuma, 0.72, 1.28);
        double wbR = clampD((mR / mLuma) / (uR / uLuma), 0.80, 1.25);
        double wbG = clampD((mG / mLuma) / (uG / uLuma), 0.85, 1.18);
        double wbB = clampD((mB / mLuma) / (uB / uLuma), 0.80, 1.25);

        return new float[]{
                (float) clampD(wbR * lumaGain, 0.68, 1.32),
                (float) clampD(wbG * lumaGain, 0.68, 1.32),
                (float) clampD(wbB * lumaGain, 0.68, 1.32)
        };
    }

    /** Highlight-safe filmic tone curve (mirrors GlVideoEngine.applyHdrBalance for still photos). */
    public static float filmicLuma(float lIn, float shadowLift, float hiCompress) {
        if (lIn <= 0.0001f) return 0f;
        float lOut = lIn;
        if (shadowLift > 0.005f) {
            float t = clamp((lIn - 0.04f) / 0.64f, 0f, 1f);
            float smooth = t * t * (3f - 2f * t);
            float wShadow = 1f - smooth;
            lOut = lIn * (1f + shadowLift * 1.15f * wShadow);
        }
        if (hiCompress > 0.005f && lOut > 0.62f) {
            float hi = lOut - 0.62f;
            lOut = 0.62f + hi / (1f + hi * (1.35f * hiCompress));
        }
        return clamp(lOut, 0f, 1f);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double clampD(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
