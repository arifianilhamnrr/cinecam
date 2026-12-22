package id.ginkgo.cinezoom.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

public class GridOverlayView extends View {
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint levelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint levelGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean showGrid = true;
    private boolean showLeveler = true;
    private float horizonDegrees = 0f;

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
    }

    public void setShowGrid(boolean show) {
        this.showGrid = show;
        invalidate();
    }

    public void setShowLeveler(boolean show) {
        this.showLeveler = show;
        invalidate();
    }

    public void setHorizonDegrees(float deg) {
        if (Math.abs(this.horizonDegrees - deg) > 0.15f) {
            this.horizonDegrees = deg;
            if (showLeveler) invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (showGrid) {
            float x1 = w / 3f;
            float x2 = 2f * w / 3f;
            float y1 = h / 3f;
            float y2 = 2f * h / 3f;
            canvas.drawLine(x1, 0, x1, h, gridPaint);
            canvas.drawLine(x2, 0, x2, h, gridPaint);
            canvas.drawLine(0, y1, w, y1, gridPaint);
            canvas.drawLine(0, y2, w, y2, gridPaint);
        }

        if (showLeveler) {
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float barHalf = dp(34f);
            float gap = dp(12f);

            // Outer reference ticks
            canvas.drawLine(cx - barHalf - gap - dp(10f), cy, cx - barHalf - gap, cy, levelGuidePaint);
            canvas.drawLine(cx + barHalf + gap, cy, cx + barHalf + gap + dp(10f), cy, levelGuidePaint);

            boolean isLevel = Math.abs(horizonDegrees) <= 1.2f;
            levelPaint.setColor(isLevel ? 0xFFFFCC00 : 0xCCFFFFFF);

            canvas.save();
            canvas.rotate(isLevel ? 0f : -horizonDegrees, cx, cy);
            canvas.drawLine(cx - barHalf, cy, cx + barHalf, cy, levelPaint);
            canvas.restore();
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
