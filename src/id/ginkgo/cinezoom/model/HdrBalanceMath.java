package id.ginkgo.cinezoom.model;

/**
 * Pure math for CineZoom's real-time Highlight-Protected Auto-EV loop, filmic HDR shadow/highlight
 * tone curve, and bidirectional Ultrawide <-> Main midtone white-balance & brightness matching.
 */
public final class HdrBalanceMath {
    private HdrBalanceMath() {}

    public static final float MAIN_BASE_EV = 0.0f;
    public static final float MAIN_MIN_EV = -1.00f;
    public static final float UW_BASE_EV = 0.0f;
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

    /** Real-time optical alignment between concurrent Main and Ultrawide streams. */
    public static final class AlignmentEstimate {
        /** Full-frame UV shift to align Main onto UW (negative shifts rendered image right/up). */
        public final float uvShiftX;
        public final float uvShiftY;
        /** Scale multiplier on UW so 1.0x UW FOV matches 1.0x Main FOV seamlessly. */
        public final float uwScaleMul;
        public final boolean confident;

        public AlignmentEstimate(float uvShiftX, float uvShiftY, float uwScaleMul, boolean confident) {
            this.uvShiftX = uvShiftX;
            this.uvShiftY = uvShiftY;
            this.uwScaleMul = uwScaleMul;
            this.confident = confident;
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
        float base = isUltrawide ? 0.34f : 0.20f;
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
        int minUsed = Math.max(20, n / 12);
        if (used < minUsed) return null;
        mR /= used; mG /= used; mB /= used;
        uR /= used; uG /= used; uB /= used;

        double mLuma = 0.299 * mR + 0.587 * mG + 0.114 * mB;
        double uLuma = 0.299 * uR + 0.587 * uG + 0.114 * uB;
        if (mLuma < 0.07 || uLuma < 0.07) return null;

        // Bidirectional luma match: can BOTH dim over-bright UW and lift darker UW to match Main!
        double lumaGain = clampD(mLuma / uLuma, 0.72, 1.28);
        double wbR = clampD((mR / mLuma) / (uR / uLuma), 0.78, 1.28);
        double wbG = clampD((mG / mLuma) / (uG / uLuma), 0.84, 1.20);
        double wbB = clampD((mB / mLuma) / (uB / uLuma), 0.78, 1.28);

        return new float[]{
                (float) clampD(wbR * lumaGain, 0.68, 1.32),
                (float) clampD(wbG * lumaGain, 0.68, 1.32),
                (float) clampD(wbB * lumaGain, 0.68, 1.32)
        };
    }

    /**
     * Fast (<0.1ms) coarse-to-fine normalized-luma block matcher between overlapping center patches
     * (size x size spanning {@code patchSpanUv} of the full frame, typically 0.50f) of Main & Ultrawide.
     * Recovers both close-range physical parallax (dx, dy) and residual FOV scale mismatch so
     * 0.6x <-> 1x lens swaps align cleanly without double-image ghosting or size pop.
     */
    public static AlignmentEstimate estimateParallaxAndScale(byte[] mainRgba, byte[] uwRgba,
                                                             int size, float patchSpanUv) {
        if (mainRgba == null || uwRgba == null || size < 16
                || mainRgba.length < size * size * 4 || uwRgba.length < size * size * 4) {
            return new AlignmentEstimate(0f, 0f, 1f, false);
        }
        int n = size * size;
        float[] mL = new float[n];
        float[] uL = new float[n];
        float mMean = 0f, uMean = 0f;
        for (int i = 0; i < n; i++) {
            int o = i * 4;
            float ml = (0.299f * (mainRgba[o] & 0xFF) + 0.587f * (mainRgba[o + 1] & 0xFF)
                    + 0.114f * (mainRgba[o + 2] & 0xFF)) / 255f;
            float ul = (0.299f * (uwRgba[o] & 0xFF) + 0.587f * (uwRgba[o + 1] & 0xFF)
                    + 0.114f * (uwRgba[o + 2] & 0xFF)) / 255f;
            mL[i] = ml;
            uL[i] = ul;
            mMean += ml;
            uMean += ul;
        }
        mMean /= n;
        uMean /= n;
        float mVar = 0f, uVar = 0f;
        for (int i = 0; i < n; i++) {
            float dm = mL[i] - mMean;
            float du = uL[i] - uMean;
            mVar += dm * dm;
            uVar += du * du;
        }
        float mStd = (float) Math.sqrt(mVar / n);
        float uStd = (float) Math.sqrt(uVar / n);
        if (mStd < 0.032f || uStd < 0.032f) {
            return new AlignmentEstimate(0f, 0f, 1f, false);
        }
        float invM = 1f / mStd;
        float invU = 1f / uStd;
        for (int i = 0; i < n; i++) {
            mL[i] = (mL[i] - mMean) * invM;
            uL[i] = (uL[i] - uMean) * invU;
        }

        int margin = Math.max(4, size / 5);
        int maxShift = Math.min(margin - 1, Math.max(3, size / 6));

        // 1. Coarse XY search (stride 2)
        float bestDx = 0f, bestDy = 0f;
        float bestSad = Float.MAX_VALUE;
        for (int dy = -maxShift; dy <= maxShift; dy += 2) {
            for (int dx = -maxShift; dx <= maxShift; dx += 2) {
                float sad = patchSad(mL, uL, size, margin, dx, dy, 1.0f, 2);
                if (sad < bestSad) {
                    bestSad = sad;
                    bestDx = dx;
                    bestDy = dy;
                }
            }
        }

        // 2. Fine 1px XY refinement around coarse winner
        int coarseDx = Math.round(bestDx), coarseDy = Math.round(bestDy);
        bestSad = Float.MAX_VALUE;
        for (int dy = Math.max(-maxShift, coarseDy - 1); dy <= Math.min(maxShift, coarseDy + 1); dy++) {
            for (int dx = Math.max(-maxShift, coarseDx - 1); dx <= Math.min(maxShift, coarseDx + 1); dx++) {
                float sad = patchSad(mL, uL, size, margin, dx, dy, 1.0f, 1);
                if (sad < bestSad) {
                    bestSad = sad;
                    bestDx = dx;
                    bestDy = dy;
                }
            }
        }

        // 3. Residual FOV scale check around the aligned XY position (bilinear resolves 3-9% cleanly!)
        float bestScale = 1.0f;
        float[] scales = {0.94f, 0.97f, 1.00f, 1.03f, 1.06f, 1.09f};
        for (float sc : scales) {
            float sad = patchSad(mL, uL, size, margin, bestDx, bestDy, sc, 1);
            if (sad < bestSad * 0.992f) {
                bestSad = sad;
                bestScale = sc;
            }
        }

        // 4. Sub-pixel 0.5px XY polish at winning scale
        float baseDx = bestDx, baseDy = bestDy;
        for (float ody = -0.5f; ody <= 0.5f; ody += 0.5f) {
            for (float odx = -0.5f; odx <= 0.5f; odx += 0.5f) {
                if (odx == 0f && ody == 0f) continue;
                float sad = patchSad(mL, uL, size, margin, baseDx + odx, baseDy + ody, bestScale, 1);
                if (sad < bestSad * 0.995f) {
                    bestSad = sad;
                    bestDx = baseDx + odx;
                    bestDy = baseDy + ody;
                }
            }
        }

        float zeroSad = patchSad(mL, uL, size, margin, 0f, 0f, 1.0f, 1);
        boolean confident = bestSad < 0.62f && (bestSad <= zeroSad * 0.94f || bestSad < 0.42f);
        if (!confident) {
            return new AlignmentEstimate(0f, 0f, 1f, false);
        }

        float pxToUv = patchSpanUv / (float) size;
        float uvX = clamp(bestDx * pxToUv, -0.045f, 0.045f);
        float uvY = clamp(bestDy * pxToUv, -0.045f, 0.045f);
        return new AlignmentEstimate(uvX, uvY, clamp(bestScale, 0.93f, 1.09f), true);
    }

    private static float patchSad(float[] mL, float[] uL, int size, int margin,
                                  float dx, float dy, float uwScale, int step) {
        float half = (size - 1) * 0.5f;
        float invScale = 1f / uwScale;
        float sum = 0f;
        int cnt = 0;
        int maxIdx = size - 2;
        for (int y = margin; y < size - margin; y += step) {
            float fy = (y - half) * invScale + half + dy;
            int y0 = (int) Math.floor(fy);
            if (y0 < 0 || y0 > maxIdx) continue;
            float wy = fy - y0;
            int mRow = y * size;
            int uRow0 = y0 * size;
            int uRow1 = uRow0 + size;
            for (int x = margin; x < size - margin; x += step) {
                float fx = (x - half) * invScale + half + dx;
                int x0 = (int) Math.floor(fx);
                if (x0 < 0 || x0 > maxIdx) continue;
                float wx = fx - x0;
                float top = uL[uRow0 + x0] + (uL[uRow0 + x0 + 1] - uL[uRow0 + x0]) * wx;
                float bot = uL[uRow1 + x0] + (uL[uRow1 + x0 + 1] - uL[uRow1 + x0]) * wx;
                float uVal = top + (bot - top) * wy;
                sum += Math.abs(mL[mRow + x] - uVal);
                cnt++;
            }
        }
        return cnt > 16 ? (sum / cnt) : Float.MAX_VALUE;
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
