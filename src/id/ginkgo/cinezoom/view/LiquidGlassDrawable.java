package id.ginkgo.cinezoom.view;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Custom Apple iOS 27 Liquid Glass surface drawable:
 * Layered translucent glass body + iOS 27 darkened outer separation edge +
 * upper specular sheen + brighter directional rim gradient.
 */
public class LiquidGlassDrawable extends Drawable {
    private final float cornerRadiusPx;
    private final boolean isPill;
    private final int topFillColor;
    private final int bottomFillColor;
    private final int topRimColor;
    private final int bottomRimColor;
    private final int outerEdgeColor;
    private final float strokeWidthPx;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boundsF = new RectF();
    private final RectF innerF = new RectF();

    public LiquidGlassDrawable(float cornerRadiusPx, float strokeWidthPx, boolean highlighted, boolean warmAccent) {
        this(cornerRadiusPx, strokeWidthPx, highlighted, warmAccent, 0.50f);
    }

    public LiquidGlassDrawable(float cornerRadiusPx, float strokeWidthPx,
                               boolean highlighted, boolean warmAccent, float tintLevel) {
        this.cornerRadiusPx = cornerRadiusPx;
        this.isPill = cornerRadiusPx < 0f;
        this.strokeWidthPx = strokeWidthPx;
        float t = Math.max(0f, Math.min(1f, tintLevel));

        if (warmAccent) {
            this.topFillColor = 0x58FFD60A;
            this.bottomFillColor = 0x32FFD60A;
            this.topRimColor = 0xDEFFD60A;
            this.bottomRimColor = 0x48FFD60A;
            this.outerEdgeColor = 0x38000000;
        } else if (highlighted) {
            this.topFillColor = 0x4AFFFFFF;
            this.bottomFillColor = 0x24FFFFFF;
            this.topRimColor = 0xB8FFFFFF;
            this.bottomRimColor = 0x3AFFFFFF;
            this.outerEdgeColor = 0x32000000;
        } else {
            // Map iOS 27 transparency slider (0=Ultraclear .. 1=Tinted)
            int aTop = Math.round((0x34 + t * 0x8C));    // 0x34 .. 0xC0
            int aBot = Math.round((0x24 + t * 0x86));    // 0x24 .. 0xAA
            this.topFillColor = Color.argb(Math.min(235, aTop), 28, 28, 35);
            this.bottomFillColor = Color.argb(Math.min(225, aBot), 16, 16, 22);
            this.topRimColor = 0x7AFFFFFF;
            this.bottomRimColor = 0x22FFFFFF;
            this.outerEdgeColor = 0x52000000;
        }

        fillPaint.setStyle(Paint.Style.FILL);
        sheenPaint.setStyle(Paint.Style.FILL);
        outerEdgePaint.setStyle(Paint.Style.STROKE);
        outerEdgePaint.setColor(outerEdgeColor);
        outerEdgePaint.setStrokeWidth(strokeWidthPx * 1.15f);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(strokeWidthPx);
    }

    public static LiquidGlassDrawable pill(float density, boolean highlighted, boolean warmAccent) {
        return new LiquidGlassDrawable(-1f, 1.0f * density, highlighted, warmAccent, 0.50f);
    }

    public static LiquidGlassDrawable pill(float density, boolean highlighted, boolean warmAccent, float tintLevel) {
        return new LiquidGlassDrawable(-1f, 1.0f * density, highlighted, warmAccent, tintLevel);
    }

    public static LiquidGlassDrawable card(float density, float radiusDp) {
        return new LiquidGlassDrawable(radiusDp * density, 1.0f * density, false, false, 0.50f);
    }

    public static LiquidGlassDrawable card(float density, float radiusDp, float tintLevel) {
        return new LiquidGlassDrawable(radiusDp * density, 1.0f * density, false, false, tintLevel);
    }

    /** Translucent smoked-glass inner group card inside the iOS 27 Settings & Controls sheets */
    public static LiquidGlassDrawable sheetGroup(float density, float radiusDp, float tintLevel) {
        float t = Math.max(0f, Math.min(1f, tintLevel));
        return new LiquidGlassDrawable(radiusDp * density, 0.85f * density, false, false, Math.min(1f, t * 0.65f + 0.12f));
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        float halfStroke = strokeWidthPx * 0.5f;
        boundsF.set(
                bounds.left + halfStroke,
                bounds.top + halfStroke,
                bounds.right - halfStroke,
                bounds.bottom - halfStroke);
        innerF.set(
                boundsF.left + strokeWidthPx,
                boundsF.top + strokeWidthPx,
                boundsF.right - strokeWidthPx,
                boundsF.bottom - strokeWidthPx);

        float h = Math.max(1f, boundsF.height());
        fillPaint.setShader(new LinearGradient(
                0f, boundsF.top, 0f, boundsF.bottom,
                topFillColor, bottomFillColor, Shader.TileMode.CLAMP));

        // Soft upper specular reflection sheen inside the glass
        sheenPaint.setShader(new LinearGradient(
                0f, boundsF.top, 0f, boundsF.top + h * 0.45f,
                0x2BFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));

        rimPaint.setShader(new LinearGradient(
                0f, innerF.top, 0f, innerF.bottom,
                topRimColor, bottomRimColor, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        float r = isPill ? (boundsF.height() * 0.5f) : cornerRadiusPx;
        canvas.drawRoundRect(boundsF, r, r, fillPaint);
        canvas.drawRoundRect(boundsF, r, r, sheenPaint);
        // iOS 27 darkened outer rim + crisp inner bright specular highlight
        canvas.drawRoundRect(boundsF, r, r, outerEdgePaint);
        float innerR = Math.max(0f, r - strokeWidthPx);
        canvas.drawRoundRect(innerF, innerR, innerR, rimPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
        outerEdgePaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
