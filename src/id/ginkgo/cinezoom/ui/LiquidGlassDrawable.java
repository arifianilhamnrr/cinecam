package id.ginkgo.cinezoom.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Custom Apple iOS 26/27 Liquid Glass surface drawable:
 * Layered translucent smoked glass body + subtle inner top sheen + specular directional rim gradient.
 */
public class LiquidGlassDrawable extends Drawable {
    private final float cornerRadiusPx;
    private final boolean isPill;
    private final int topFillColor;
    private final int bottomFillColor;
    private final int topRimColor;
    private final int bottomRimColor;
    private final float strokeWidthPx;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boundsF = new RectF();

    public LiquidGlassDrawable(float cornerRadiusPx, float strokeWidthPx, boolean highlighted, boolean warmAccent) {
        this.cornerRadiusPx = cornerRadiusPx;
        this.isPill = cornerRadiusPx < 0f;
        this.strokeWidthPx = strokeWidthPx;

        if (warmAccent) {
            this.topFillColor = 0x55FFD60A;
            this.bottomFillColor = 0x30FFD60A;
            this.topRimColor = 0xCCFFD60A;
            this.bottomRimColor = 0x44FFD60A;
        } else if (highlighted) {
            this.topFillColor = 0x42FFFFFF;
            this.bottomFillColor = 0x22FFFFFF;
            this.topRimColor = 0x99FFFFFF;
            this.bottomRimColor = 0x33FFFFFF;
        } else {
            this.topFillColor = 0x7A1C1C22;
            this.bottomFillColor = 0x64101015;
            this.topRimColor = 0x5EFFFFFF;
            this.bottomRimColor = 0x18FFFFFF;
        }

        fillPaint.setStyle(Paint.Style.FILL);
        sheenPaint.setStyle(Paint.Style.FILL);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(strokeWidthPx);
    }

    public static LiquidGlassDrawable pill(float density, boolean highlighted, boolean warmAccent) {
        return new LiquidGlassDrawable(-1f, 1.0f * density, highlighted, warmAccent);
    }

    public static LiquidGlassDrawable card(float density, float radiusDp) {
        return new LiquidGlassDrawable(radiusDp * density, 1.0f * density, false, false);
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

        float h = Math.max(1f, boundsF.height());
        fillPaint.setShader(new LinearGradient(
                0f, boundsF.top, 0f, boundsF.bottom,
                topFillColor, bottomFillColor, Shader.TileMode.CLAMP));

        // Soft upper specular reflection sheen inside the glass
        sheenPaint.setShader(new LinearGradient(
                0f, boundsF.top, 0f, boundsF.top + h * 0.48f,
                0x24FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));

        rimPaint.setShader(new LinearGradient(
                0f, boundsF.top, 0f, boundsF.bottom,
                topRimColor, bottomRimColor, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        float r = isPill ? (boundsF.height() * 0.5f) : cornerRadiusPx;
        canvas.drawRoundRect(boundsF, r, r, fillPaint);
        canvas.drawRoundRect(boundsF, r, r, sheenPaint);
        canvas.drawRoundRect(boundsF, r, r, rimPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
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
