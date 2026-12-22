package id.ginkgo.cinezoom.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Viewfinder Grid 3x3 + Horizon Waterpass Leveler (fixed real-world orientation)
 * + Photo/Portrait live aspect ratio framing mask (4:3, 16:9, 1:1).
 */
public class GridOverlayView extends View {
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint levelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint levelGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frameLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean showGrid = true;
    private boolean showLeveler = true;
    private float horizonDegrees = 0f;
    private float targetBaseOrientDeg = 0f;
    private float curBaseOrientDeg = 0f;

    private boolean photoFramingActive = false;
    private int photoAspectMode = AppSettings.ASPECT_4_3;

    public GridOverlayView(Context context) {
        super(context);
        gridPaint.setColor(0x44FFFFFF);
        gridPaint.setStrokeWidth(dp(0.8f));

        levelGuidePaint.setColor(0x66FFFFFF);
        levelGuidePaint.setStrokeWidth(dp(1.2f));
        levelGuidePaint.setStrokeCap(Paint.Cap.ROUND);

        levelPaint.setColor(Color.WHITE);
        levelPaint.setStrokeWidth(dp(2.0f));
        levelPaint.setStrokeCap(Paint.Cap.ROUND);

        maskPaint.setColor(0x88000000);
        frameLinePaint.setColor(0x33FFFFFF);
        frameLinePaint.setStrokeWidth(dp(0.8f));
    }

    public void setShowGrid(boolean show) {
        this.showGrid = show;
        invalidate();
    }

    public void setShowLeveler(boolean show) {
        this.showLeveler = show;
        invalidate();
    }

    public void setPhotoAspectFraming(boolean active, int aspectMode) {
        if (this.photoFramingActive != active || this.photoAspectMode != aspectMode) {
            this.photoFramingActive = active;
            this.photoAspectMode = aspectMode;
            invalidate();
        }
    }

    /** Sets device UI orientation in degrees (0=portrait, 90/-90=landscape, 180=upside-down) so leveler follows landscape! */
    public void setDeviceOrientationDegrees(float uiRotDeg) {
        this.targetBaseOrientDeg = uiRotDeg;
        if (showLeveler) invalidate();
    }

    public void setHorizonDegrees(float deg) {
        boolean orientMoving = Math.abs(shortestAngleDiff(curBaseOrientDeg, targetBaseOrientDeg)) > 0.3f;
        if (Math.abs(this.horizonDegrees - deg) > 0.15f || orientMoving) {
            this.horizonDegrees = deg;
            if (showLeveler) invalidate();
        }
    }

    private static float shortestAngleDiff(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg) % 360f;
        if (diff > 180f) diff -= 360f;
        if (diff < -180f) diff += 360f;
        return diff;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float frameTop = 0f;
        float frameBot = h;

        // Live aspect ratio framing bars in Photo / Portrait modes (4:3 or 1:1)
        if (photoFramingActive && photoAspectMode != AppSettings.ASPECT_16_9) {
            float desiredH = (photoAspectMode == AppSettings.ASPECT_1_1) ? (float) w : (w * 4f / 3f);
            if (desiredH < h - dp(20f)) {
                // Slightly bias upward to sit cleanly between top bar and bottom shutter deck
                float spare = h - desiredH;
                frameTop = Math.max(dp(76f), spare * 0.38f);
                frameBot = Math.min(h, frameTop + desiredH);
                canvas.drawRect(0f, 0f, w, frameTop, maskPaint);
                canvas.drawRect(0f, frameBot, w, h, maskPaint);
                canvas.drawLine(0f, frameTop, w, frameTop, frameLinePaint);
                canvas.drawLine(0f, frameBot, w, frameBot, frameLinePaint);
            }
        }

        if (showGrid) {
            float fh = frameBot - frameTop;
            float x1 = w / 3f;
            float x2 = 2f * w / 3f;
            float y1 = frameTop + fh / 3f;
            float y2 = frameTop + 2f * fh / 3f;
            canvas.drawLine(x1, frameTop, x1, frameBot, gridPaint);
            canvas.drawLine(x2, frameTop, x2, frameBot, gridPaint);
            canvas.drawLine(0, y1, w, y1, gridPaint);
            canvas.drawLine(0, y2, w, y2, gridPaint);
        }

        if (showLeveler) {
            // Smoothly glide base orientation when phone rotates Portrait <-> Landscape
            float dAngle = shortestAngleDiff(curBaseOrientDeg, targetBaseOrientDeg);
            if (Math.abs(dAngle) > 0.25f) {
                curBaseOrientDeg += dAngle * 0.24f;
                postInvalidateOnAnimation();
            } else {
                curBaseOrientDeg = targetBaseOrientDeg;
            }

            float cx = w * 0.5f;
            float cy = (frameTop + frameBot) * 0.5f;
            float barHalf = dp(34f);
            float gap = dp(12f);

            canvas.save();
            // Rotate entire leveler assembly (guide ticks + level bar) to match Portrait / Landscape!
            canvas.rotate(curBaseOrientDeg, cx, cy);

            canvas.drawLine(cx - barHalf - gap - dp(10f), cy, cx - barHalf - gap, cy, levelGuidePaint);
            canvas.drawLine(cx + barHalf + gap, cy, cx + barHalf + gap + dp(10f), cy, levelGuidePaint);

            boolean isLevel = Math.abs(horizonDegrees) <= 1.2f;
            levelPaint.setColor(isLevel ? 0xFFFFD60A : 0xCCFFFFFF);

            canvas.save();
            // Positive rotation keeps bar parallel to real-world horizon in both Portrait & Landscape!
            canvas.rotate(isLevel ? 0f : horizonDegrees, cx, cy);
            canvas.drawLine(cx - barHalf, cy, cx + barHalf, cy, levelPaint);
            canvas.restore();

            canvas.restore();
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
