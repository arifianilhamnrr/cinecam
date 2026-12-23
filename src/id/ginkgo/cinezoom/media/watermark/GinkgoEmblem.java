package id.ginkgo.cinezoom.media.watermark;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/** The vector emblem used by the watermark frames. */
public final class GinkgoEmblem {
    private GinkgoEmblem() {}

    /**
     * Original Vector Emblem for Ginkgo Optics:
     * A precision crimson optical badge containing a symmetrical twin-lobed Ginkgo biloba leaf
     * fused with a minimalist aperture lens ring at its center.
     */
    public static void draw(Canvas c, float cx, float cy, float r) {
        // 1. Subtle drop shadow for optical depth on white matte frame
        Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowPaint.setColor(0x1F000000);
        c.drawCircle(cx, cy + r * 0.05f, r * 1.02f, shadowPaint);

        // 2. Signature crimson-obsidian radial optical disc
        Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        discPaint.setShader(new LinearGradient(
                cx - r * 0.6f, cy - r,
                cx + r * 0.6f, cy + r,
                new int[]{0xFFE81D27, 0xFFC80C17, 0xFF9F0812},
                new float[]{0f, 0.58f, 1f},
                Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, discPaint);

        // 3. Delicate inner metallic optical ring
        Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(0x52FFFFFF);
        ringPaint.setStrokeWidth(Math.max(1f, r * 0.055f));
        c.drawCircle(cx, cy, r * 0.88f, ringPaint);

        // 4. Stylized symmetrical Ginkgo biloba fan leaf (two lobes + top cleft + slender stem)
        Path leaf = new Path();
        float stemTopY = cy + r * 0.24f;
        float stemBotY = cy + r * 0.60f;
        float topNotchY = cy - r * 0.25f;
        float lobeTopY = cy - r * 0.58f;
        float wingX = r * 0.58f;
        float wingY = cy - r * 0.14f;

        // Start at base of leaf fan
        leaf.moveTo(cx, stemTopY);
        // Left outer sweep up to left lobe crest
        leaf.cubicTo(
                cx - r * 0.30f, cy + r * 0.14f,
                cx - wingX, cy + r * 0.04f,
                cx - wingX * 0.90f, wingY);
        leaf.cubicTo(
                cx - r * 0.50f, cy - r * 0.44f,
                cx - r * 0.26f, lobeTopY,
                cx - r * 0.08f, lobeTopY + r * 0.06f);
        // Signature Ginkgo central V-cleft
        leaf.quadTo(cx - r * 0.02f, cy - r * 0.42f, cx, topNotchY);
        leaf.quadTo(cx + r * 0.02f, cy - r * 0.42f, cx + r * 0.08f, lobeTopY + r * 0.06f);
        // Right lobe crest down to right outer sweep
        leaf.cubicTo(
                cx + r * 0.26f, lobeTopY,
                cx + r * 0.50f, cy - r * 0.44f,
                cx + wingX * 0.90f, wingY);
        leaf.cubicTo(
                cx + wingX, cy + r * 0.04f,
                cx + r * 0.30f, cy + r * 0.14f,
                cx, stemTopY);
        leaf.close();

        Paint leafPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        leafPaint.setColor(Color.WHITE);
        leafPaint.setStyle(Paint.Style.FILL);
        c.drawPath(leaf, leafPaint);

        // Slender tapering petiole stem curving delicately downward
        Paint stemPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        stemPaint.setColor(Color.WHITE);
        stemPaint.setStyle(Paint.Style.STROKE);
        stemPaint.setStrokeWidth(Math.max(1.2f, r * 0.095f));
        stemPaint.setStrokeCap(Paint.Cap.ROUND);
        Path stem = new Path();
        stem.moveTo(cx, stemTopY - r * 0.04f);
        stem.quadTo(cx + r * 0.02f, cy + r * 0.44f, cx - r * 0.07f, stemBotY);
        c.drawPath(stem, stemPaint);

        // 5. Cut-out aperture lens iris ring in the heart of the Ginkgo leaf (crimson core + gold glint)
        float irisCy = cy - r * 0.06f;
        Paint irisCutPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        irisCutPaint.setColor(0xFFC80C17);
        c.drawCircle(cx, irisCy, r * 0.155f, irisCutPaint);

        Paint irisCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        irisCorePaint.setColor(Color.WHITE);
        c.drawCircle(cx, irisCy, r * 0.072f, irisCorePaint);

        // Subtle leaf-vein / shutter-blade accent lines radiating from iris
        Paint veinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        veinPaint.setColor(0x45C80C17);
        veinPaint.setStrokeWidth(Math.max(0.8f, r * 0.032f));
        veinPaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx - r * 0.14f, irisCy - r * 0.10f, cx - r * 0.34f, cy - r * 0.34f, veinPaint);
        c.drawLine(cx + r * 0.14f, irisCy - r * 0.10f, cx + r * 0.34f, cy - r * 0.34f, veinPaint);
    }
}
