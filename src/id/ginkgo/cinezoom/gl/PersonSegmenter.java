package id.ginkgo.cinezoom.gl;

import android.graphics.Bitmap;
import android.graphics.PointF;
import android.media.FaceDetector;

import java.util.Arrays;

/**
 * Pure-Java Real-Time Edge-Preserving Person & Subject Segmenter (Zero External Dependencies):
 * 1. Never applies a fake default round blur on empty scenes: returns false (zero blur) unless
 *    a person/face is detected OR the user explicitly tapped a subject.
 * 2. Uses adaptive per-frame Foreground vs. Background color modeling + Fast GeoS (Geodesic
 *    Connected-Component Distance Transform) seeded from the detected face/torso or tapped point,
 *    so the focus matte follows the REAL irregular person/object contour instead of a circle/oval.
 * 3. Refines the matte with an O(N) Guided Image Filter (He et al.) to snap cleanly to hair,
 *    head, shoulders, arms, and foreground edges.
 * 4. Includes a lightweight android.media.FaceDetector fallback for ROMs/modes where Camera2 HAL
 *    does not populate STATISTICS_FACES.
 */
public final class PersonSegmenter {

    private PersonSegmenter() {}

    /**
     * Fallback CPU face detector on a small upright ARGB buffer (e.g. 96x128 or 192x256).
     * Writes normalized [centerX, centerY, width, height] (top-left origin) into outRect4.
     */
    public static boolean detectFace(int[] argbPx, int w, int h, float[] outRect4) {
        if (argbPx == null || outRect4 == null || outRect4.length < 4 || w < 32 || h < 32) {
            return false;
        }
        int evenW = w & ~1;
        if (evenW < 32) return false;
        Bitmap bmp565 = null;
        try {
            bmp565 = Bitmap.createBitmap(evenW, h, Bitmap.Config.RGB_565);
            bmp565.setPixels(argbPx, 0, w, 0, 0, evenW, h);
            FaceDetector detector = new FaceDetector(evenW, h, 2);
            FaceDetector.Face[] faces = new FaceDetector.Face[2];
            int count = detector.findFaces(bmp565, faces);
            FaceDetector.Face best = null;
            float bestScore = 0f;
            for (int i = 0; i < count; i++) {
                FaceDetector.Face f = faces[i];
                if (f == null) continue;
                float conf = f.confidence();
                float eyeD = f.eyesDistance();
                if (conf >= 0.36f && eyeD >= evenW * 0.045f) {
                    float score = eyeD * (0.5f + conf);
                    if (score > bestScore) {
                        bestScore = score;
                        best = f;
                    }
                }
            }
            if (best == null) return false;
            PointF mid = new PointF();
            best.getMidPoint(mid);
            float eyeD = best.eyesDistance();
            float nx = clamp(mid.x / (float) evenW, 0.08f, 0.92f);
            float ny = clamp((mid.y + eyeD * 0.18f) / (float) h, 0.08f, 0.90f);
            float nw = clamp((eyeD * 2.35f) / (float) evenW, 0.14f, 0.62f);
            float nh = clamp((eyeD * 2.75f) / (float) h, 0.14f, 0.56f);
            outRect4[0] = nx;
            outRect4[1] = ny;
            outRect4[2] = nw;
            outRect4[3] = nh;
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (bmp565 != null && !bmp565.isRecycled()) {
                bmp565.recycle();
            }
        }
    }

    /**
     * Computes a real edge-preserving background blur mask in outMask:
     *   0.0f = sharp foreground subject (person or tapped object)
     *   1.0f = background to blur
     *
     * @param argbPx       Upright top-left-origin ARGB_8888 pixels (length >= w * h)
     * @param w            Buffer width
     * @param h            Buffer height
     * @param hasFace      True if a face/person was detected
     * @param hasManualTap True if user explicitly tapped an object
     * @param subjX        Subject center X in [0..1] (top-left origin)
     * @param subjY        Subject center Y in [0..1] (top-left origin)
     * @param subjW        Subject width in [0..1]
     * @param subjH        Subject height in [0..1]
     * @param outMask      Output float array of length >= w * h
     * @return true if a valid subject mask was produced, false if scene has no subject (outMask filled with 0)
     */
    public static boolean computeMask(
            int[] argbPx, int w, int h,
            boolean hasFace, boolean hasManualTap,
            float subjX, float subjY, float subjW, float subjH,
            float[] outMask) {
        final int n = w * h;
        if (argbPx == null || outMask == null || argbPx.length < n || outMask.length < n || w < 16 || h < 16) {
            return false;
        }
        if (!hasFace && !hasManualTap) {
            Arrays.fill(outMask, 0, n, 0f);
            return false;
        }

        // Pre-unpack normalized RGB & perceptual luma [0..1]
        float[] rArr = new float[n];
        float[] gArr = new float[n];
        float[] bArr = new float[n];
        float[] luma = new float[n];
        for (int i = 0; i < n; i++) {
            int p = argbPx[i];
            float r = ((p >> 16) & 0xFF) * (1f / 255f);
            float g = ((p >> 8) & 0xFF) * (1f / 255f);
            float b = (p & 0xFF) * (1f / 255f);
            rArr[i] = r;
            gArr[i] = g;
            bArr[i] = b;
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b;
        }

        float cx = clamp(subjX, 0.08f, 0.92f) * w;
        float cy = clamp(subjY, 0.08f, 0.92f) * h;
        float fw = clamp(subjW, 0.14f, 0.65f) * w;
        float fh = clamp(subjH, 0.14f, 0.55f) * h;

        // 1. Sample Background Color Prototypes along outer frame perimeter away from subject
        float[] bgR = new float[16];
        float[] bgG = new float[16];
        float[] bgB = new float[16];
        int bgCount = 0;

        // Top margin (left, mid-left, mid-right, right)
        float[] topXs = {0.06f, 0.22f, 0.78f, 0.94f};
        for (float tx : topXs) {
            float px = tx * w;
            float py = 0.05f * h;
            if (Math.abs(px - cx) > fw * 0.75f || py < cy - fh * 0.95f) {
                bgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(px), Math.round(py), bgR, bgG, bgB, bgCount);
            }
        }
        // Left & right upper/mid borders (above lower shoulders so wide shoulders aren't mistaken for background)
        float[] sideYs = hasFace ? new float[]{0.16f, 0.34f, 0.52f} : new float[]{0.14f, 0.50f, 0.86f};
        for (float sy : sideYs) {
            float py = sy * h;
            if (!hasFace || Math.abs(0.04f * w - cx) > fw * 1.15f || py < cy + fh * 0.5f) {
                bgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(0.04f * w), Math.round(py), bgR, bgG, bgB, bgCount);
            }
            if (!hasFace || Math.abs(0.96f * w - cx) > fw * 1.15f || py < cy + fh * 0.5f) {
                bgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(0.96f * w), Math.round(py), bgR, bgG, bgB, bgCount);
            }
        }
        // For tapped objects (non-face), also sample bottom corners as background
        if (!hasFace) {
            if (Math.hypot(0.06f * w - cx, 0.94f * h - cy) > Math.max(fw, fh) * 0.9f) {
                bgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(0.06f * w), Math.round(0.94f * h), bgR, bgG, bgB, bgCount);
            }
            if (Math.hypot(0.94f * w - cx, 0.94f * h - cy) > Math.max(fw, fh) * 0.9f) {
                bgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(0.94f * w), Math.round(0.94f * h), bgR, bgG, bgB, bgCount);
            }
        }

        // 2. Sample Foreground Color Prototypes (Face/Hair/Torso OR Tapped Object Core)
        float[] fgR = new float[12];
        float[] fgG = new float[12];
        float[] fgB = new float[12];
        int fgCount = 0;

        if (hasFace) {
            // Face skin (center + cheeks)
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(cy), fgR, fgG, fgB, fgCount);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx - fw * 0.22f), Math.round(cy + fh * 0.08f), fgR, fgG, fgB, fgCount);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx + fw * 0.22f), Math.round(cy + fh * 0.08f), fgR, fgG, fgB, fgCount);
            // Hair / crown right above forehead
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(cy - fh * 0.62f), fgR, fgG, fgB, fgCount);
            // Neck & upper torso / clothing
            float chestY = cy + fh * 1.45f;
            if (chestY < h - 2) {
                fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(chestY), fgR, fgG, fgB, fgCount);
                fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx - fw * 0.45f), Math.round(chestY + fh * 0.35f), fgR, fgG, fgB, fgCount);
                fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx + fw * 0.45f), Math.round(chestY + fh * 0.35f), fgR, fgG, fgB, fgCount);
            }
            float lowerTorsoY = cy + fh * 2.40f;
            if (lowerTorsoY < h - 2) {
                fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(lowerTorsoY), fgR, fgG, fgB, fgCount);
            }
        } else {
            // Manual tapped object cluster
            float off = Math.max(2f, Math.min(w, h) * 0.035f);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(cy), fgR, fgG, fgB, fgCount);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx - off), Math.round(cy), fgR, fgG, fgB, fgCount);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx + off), Math.round(cy), fgR, fgG, fgB, fgCount);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(cy - off), fgR, fgG, fgB, fgCount);
            fgCount = addPatchSample(rArr, gArr, bArr, w, h, Math.round(cx), Math.round(cy + off), fgR, fgG, fgB, fgCount);
        }

        // 3. Per-pixel Color Background-Affinity Penalty [0 = clearly FG, 1 = clearly BG]
        float[] bgAffinity = new float[n];
        for (int i = 0; i < n; i++) {
            float r = rArr[i], g = gArr[i], b = bArr[i];
            float dFg = minWeightedDist(r, g, b, fgR, fgG, fgB, fgCount);
            float dBg = (bgCount > 0) ? minWeightedDist(r, g, b, bgR, bgG, bgB, bgCount) : 0.45f;
            // Higher bgAffinity when pixel matches background border better than foreground
            float pBg = dFg / Math.max(0.02f, dFg + dBg);
            bgAffinity[i] = clamp((pBg - 0.36f) * 1.85f, 0f, 1f);
        }

        // 4. Initialize Geodesic Distance Field from Foreground Seed(s)
        float[] geo = new float[n];
        Arrays.fill(geo, 100f);

        float diag = (float) Math.hypot(w, h);
        float baseSpatial = 1.0f / Math.max(24f, diag * 0.28f); // normalized spatial cost per pixel

        if (hasFace) {
            // Seed 1: Face core ellipse (guaranteed sharp!)
            float rxSeed = Math.max(3f, fw * 0.42f);
            float rySeed = Math.max(3f, fh * 0.48f);
            // Seed 2: Central body spine below face (connects shirt/torso across collar edge!)
            float spineHalfW = Math.max(3f, fw * 0.42f);
            float shoulderStartY = cy + fh * 0.72f;
            float spineEndY = Math.min(h - 1f, cy + fh * 3.8f);

            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    float dx = (x - cx) / rxSeed;
                    float dy = (y - cy) / rySeed;
                    if (dx * dx + dy * dy <= 1.0f) {
                        geo[row + x] = 0f;
                    } else if (y >= shoulderStartY && y <= spineEndY) {
                        // Gentle widening down central torso spine, only seed if not strongly matching border background
                        float prog = clamp((y - shoulderStartY) / Math.max(8f, h - shoulderStartY), 0f, 1f);
                        float halfW = spineHalfW * (1.0f + 0.75f * prog);
                        if (Math.abs(x - cx) <= halfW && bgAffinity[row + x] < 0.62f) {
                            geo[row + x] = 0.08f;
                        }
                    }
                }
            }
        } else {
            // Manual tap object seed
            float seedR = Math.max(3f, Math.min(w, h) * 0.045f);
            float seedR2 = seedR * seedR;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                float dy = y - cy;
                for (int x = 0; x < w; x++) {
                    float dx = x - cx;
                    if (dx * dx + dy * dy <= seedR2) {
                        geo[row + x] = 0f;
                    }
                }
            }
        }

        // 5. Fast GeoS Multi-Pass Geodesic Distance Sweeps (3 Forward + 3 Backward passes, 8-connected!)
        //    Propagates effortlessly inside continuous hair/skin/clothing and stops sharply at real edges.
        final float edgeWeight = hasFace ? 6.8f : 7.6f;
        final float bgStepWeight = hasFace ? (baseSpatial * 2.8f) : (baseSpatial * 3.2f);
        final float diagMul = 1.4142f;

        for (int pass = 0; pass < 3; pass++) {
            // Forward pass (top-left -> bottom-right)
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int idx = row + x;
                    float best = geo[idx];
                    if (best <= 0f) continue;
                    float r0 = rArr[idx], g0 = gArr[idx], b0 = bArr[idx];
                    float bgPen = bgAffinity[idx] * bgStepWeight;

                    if (x > 0) {
                        int nIdx = idx - 1;
                        float gN = geo[nIdx];
                        if (gN < best) {
                            float c = gN + baseSpatial + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[nIdx], gArr[nIdx], bArr[nIdx]);
                            if (c < best) best = c;
                        }
                    }
                    if (y > 0) {
                        int up = idx - w;
                        float gU = geo[up];
                        if (gU < best) {
                            float c = gU + baseSpatial + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[up], gArr[up], bArr[up]);
                            if (c < best) best = c;
                        }
                        if (x > 0) {
                            int ul = up - 1;
                            float gUL = geo[ul];
                            if (gUL < best) {
                                float c = gUL + baseSpatial * diagMul + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[ul], gArr[ul], bArr[ul]);
                                if (c < best) best = c;
                            }
                        }
                        if (x + 1 < w) {
                            int ur = up + 1;
                            float gUR = geo[ur];
                            if (gUR < best) {
                                float c = gUR + baseSpatial * diagMul + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[ur], gArr[ur], bArr[ur]);
                                if (c < best) best = c;
                            }
                        }
                    }
                    geo[idx] = best;
                }
            }

            // Backward pass (bottom-right -> top-left)
            for (int y = h - 1; y >= 0; y--) {
                int row = y * w;
                for (int x = w - 1; x >= 0; x--) {
                    int idx = row + x;
                    float best = geo[idx];
                    if (best <= 0f) continue;
                    float r0 = rArr[idx], g0 = gArr[idx], b0 = bArr[idx];
                    float bgPen = bgAffinity[idx] * bgStepWeight;

                    if (x + 1 < w) {
                        int nIdx = idx + 1;
                        float gN = geo[nIdx];
                        if (gN < best) {
                            float c = gN + baseSpatial + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[nIdx], gArr[nIdx], bArr[nIdx]);
                            if (c < best) best = c;
                        }
                    }
                    if (y + 1 < h) {
                        int dn = idx + w;
                        float gD = geo[dn];
                        if (gD < best) {
                            float c = gD + baseSpatial + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[dn], gArr[dn], bArr[dn]);
                            if (c < best) best = c;
                        }
                        if (x + 1 < w) {
                            int dr = dn + 1;
                            float gDR = geo[dr];
                            if (gDR < best) {
                                float c = gDR + baseSpatial * diagMul + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[dr], gArr[dr], bArr[dr]);
                                if (c < best) best = c;
                            }
                        }
                        if (x > 0) {
                            int dl = dn - 1;
                            float gDL = geo[dl];
                            if (gDL < best) {
                                float c = gDL + baseSpatial * diagMul + bgPen + edgeWeight * rgbDist(r0, g0, b0, rArr[dl], gArr[dl], bArr[dl]);
                                if (c < best) best = c;
                            }
                        }
                    }
                    geo[idx] = best;
                }
            }
        }

        // 6. Convert Geodesic Distance -> Soft Initial Background Blur Mask [0=FG, 1=BG]
        //    Add a very gentle far-away spatial ceiling so flat walls behind a subject still blur cleanly.
        float[] rawMask = new float[n];
        float fgCut = hasFace ? 0.92f : 0.78f;
        float bgCut = hasFace ? 2.15f : 1.95f;

        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int idx = row + x;
                float gVal = geo[idx];
                // Subtle soft outer spatial pressure only FAR outside subject region (never forces a circle!)
                if (hasFace) {
                    float aboveHead = (cy - fh * 1.05f) - y;
                    if (aboveHead > 0f) {
                        gVal += (aboveHead / Math.max(8f, fh)) * 1.15f;
                    }
                    float maxHalfSpan = (y > cy + fh * 0.6f) ? (fw * 2.65f) : (fw * 1.25f);
                    float sideExcess = Math.abs(x - cx) - maxHalfSpan;
                    if (sideExcess > 0f) {
                        gVal += (sideExcess / Math.max(8f, fw)) * 1.10f;
                    }
                } else {
                    float distObj = (float) Math.hypot((x - cx) / Math.max(10f, fw * 1.35f), (y - cy) / Math.max(10f, fh * 1.35f));
                    if (distObj > 1.15f) {
                        gVal += (distObj - 1.15f) * 1.05f;
                    }
                }
                rawMask[idx] = smoothstep(fgCut, bgCut, gVal);
            }
        }

        // 7. Fast O(N) Guided Image Filter (snaps matte pixel-tight to hair, shoulders, and foreground edges!)
        int guideRadius = (w >= 160) ? 5 : 3;
        guidedFilter(luma, rawMask, outMask, w, h, guideRadius, 0.008f);

        // 8. Final S-curve clean contrast + guarantee inner face core stays 100% crisp
        float coreRx = Math.max(3f, fw * 0.38f);
        float coreRy = Math.max(3f, fh * 0.44f);
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int idx = row + x;
                float m = smoothstep(0.10f, 0.88f, outMask[idx]);
                if (hasFace) {
                    float dx = (x - cx) / coreRx;
                    float dy = (y - cy) / coreRy;
                    float d2 = dx * dx + dy * dy;
                    if (d2 < 1.0f) {
                        m *= smoothstep(0.55f, 1.0f, (float) Math.sqrt(d2));
                    }
                }
                outMask[idx] = clamp(m, 0f, 1f);
            }
        }

        return true;
    }

    private static int addPatchSample(
            float[] rArr, float[] gArr, float[] bArr, int w, int h,
            int cx, int cy, float[] outR, float[] outG, float[] outB, int count) {
        if (count >= outR.length) return count;
        float rs = 0f, gs = 0f, bs = 0f;
        int n = 0;
        for (int dy = -2; dy <= 2; dy++) {
            int y = Math.max(0, Math.min(h - 1, cy + dy));
            int row = y * w;
            for (int dx = -2; dx <= 2; dx++) {
                int x = Math.max(0, Math.min(w - 1, cx + dx));
                int idx = row + x;
                rs += rArr[idx];
                gs += gArr[idx];
                bs += bArr[idx];
                n++;
            }
        }
        if (n > 0) {
            outR[count] = rs / n;
            outG[count] = gs / n;
            outB[count] = bs / n;
            return count + 1;
        }
        return count;
    }

    private static float minWeightedDist(
            float r, float g, float b, float[] pR, float[] pG, float[] pB, int count) {
        float best = 9.9f;
        for (int i = 0; i < count; i++) {
            float d = rgbDist(r, g, b, pR[i], pG[i], pB[i]);
            if (d < best) best = d;
        }
        return best;
    }

    private static float rgbDist(float r1, float g1, float b1, float r2, float g2, float b2) {
        float dr = r1 - r2;
        float dg = g1 - g2;
        float db = b1 - b2;
        return (float) Math.sqrt(0.30f * dr * dr + 0.59f * dg * dg + 0.11f * db * db);
    }

    /** Fast O(N) Guided Image Filter using separable sliding box averages */
    private static void guidedFilter(
            float[] guideI, float[] srcP, float[] outQ, int w, int h, int r, float eps) {
        int n = w * h;
        float[] tmp = new float[n];
        float[] meanI = new float[n];
        float[] meanP = new float[n];
        float[] prod = new float[n];
        float[] corrI = new float[n];
        float[] corrIP = new float[n];

        boxFilter(guideI, meanI, tmp, w, h, r);
        boxFilter(srcP, meanP, tmp, w, h, r);

        for (int i = 0; i < n; i++) prod[i] = guideI[i] * guideI[i];
        boxFilter(prod, corrI, tmp, w, h, r);

        for (int i = 0; i < n; i++) prod[i] = guideI[i] * srcP[i];
        boxFilter(prod, corrIP, tmp, w, h, r);

        float[] a = corrI;  // reuse buffer
        float[] b = corrIP; // reuse buffer
        for (int i = 0; i < n; i++) {
            float varI = Math.max(0f, corrI[i] - meanI[i] * meanI[i]);
            float covIP = corrIP[i] - meanI[i] * meanP[i];
            float ai = covIP / (varI + eps);
            float bi = meanP[i] - ai * meanI[i];
            a[i] = ai;
            b[i] = bi;
        }

        float[] meanA = meanI; // reuse buffer
        float[] meanB = meanP; // reuse buffer
        boxFilter(a, meanA, tmp, w, h, r);
        boxFilter(b, meanB, tmp, w, h, r);

        for (int i = 0; i < n; i++) {
            outQ[i] = clamp(meanA[i] * guideI[i] + meanB[i], 0f, 1f);
        }
    }

    /** O(N) separable sliding-window box filter */
    private static void boxFilter(float[] src, float[] dst, float[] tmp, int w, int h, int r) {
        // Horizontal pass
        for (int y = 0; y < h; y++) {
            int row = y * w;
            float sum = 0f;
            int cnt = 0;
            for (int x = 0; x <= Math.min(w - 1, r); x++) {
                sum += src[row + x];
                cnt++;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = sum / Math.max(1, cnt);
                int addX = x + r + 1;
                if (addX < w) {
                    sum += src[row + addX];
                    cnt++;
                }
                int remX = x - r;
                if (remX >= 0) {
                    sum -= src[row + remX];
                    cnt--;
                }
            }
        }
        // Vertical pass
        for (int x = 0; x < w; x++) {
            float sum = 0f;
            int cnt = 0;
            for (int y = 0; y <= Math.min(h - 1, r); y++) {
                sum += tmp[y * w + x];
                cnt++;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = sum / Math.max(1, cnt);
                int addY = y + r + 1;
                if (addY < h) {
                    sum += tmp[addY * w + x];
                    cnt++;
                }
                int remY = y - r;
                if (remY >= 0) {
                    sum -= tmp[remY * w + x];
                    cnt--;
                }
            }
        }
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = clamp((x - edge0) / Math.max(1e-5f, edge1 - edge0), 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
