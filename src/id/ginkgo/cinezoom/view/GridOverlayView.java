package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;

import android.graphics.RectF;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.PreviewFrame;

/**
 * Viewfinder Grid 3x3 + Auto-Hiding Horizon Waterpass Leveler (hides 1s after holding straight,
 * reappears immediately on tilt, follows Portrait & Landscape) + Live 16:9 / 4:3 / 1:1 aspect framing.
 */
public class GridOverlayView extends View {
    private static final long LEVEL_HOLD_HIDE_MS = 1000L;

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

    // Auto-hide leveler state (fades out after 1s aligned straight, fades right back in when tilted!)
    private boolean isLevelLocked = false;
    private long levelAlignedSinceMs = 0L;
    private float levelAlpha = 1f;

    private boolean photoFramingActive = true;
    private int photoAspectMode = AppSettings.ASPECT_16_9;
    private float safeTopPx = 0f;
    private float safeBotPx = 0f;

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
        frameLinePaint.setColor(0x28FFFFFF);
        frameLinePaint.setStrokeWidth(dp(0.8f));
    }

    public void setShowGrid(boolean show) {
        this.showGrid = show;
        invalidate();
    }

    public void setShowLeveler(boolean show) {
        this.showLeveler = show;
        if (show) {
            levelAlignedSinceMs = 0L;
            isLevelLocked = false;
            levelAlpha = 1f;
        }
        invalidate();
    }

    public void setPhotoAspectFraming(boolean active, int aspectMode) {
        if (this.photoFramingActive != active || this.photoAspectMode != aspectMode) {
            this.photoFramingActive = active;
            this.photoAspectMode = aspectMode;
            invalidate();
        }
    }

    /** Exact measured vertical bounds between top bar bottom and zoom pill top so 4:3 frame NEVER overlaps zoom buttons! */
    public void setVerticalSafeBounds(float topPx, float botPx) {
        if (Math.abs(this.safeTopPx - topPx) > 1.5f || Math.abs(this.safeBotPx - botPx) > 1.5f) {
            this.safeTopPx = topPx;
            this.safeBotPx = botPx;
            if (photoFramingActive) invalidate();
        }
    }

    /** Exact WYSIWYG camera frame rectangle inside this view (shared by GL viewport, grid, focus, and QR). */
    public RectF getFrameRect() {
        float[] r = PreviewFrame.compute(getWidth(), getHeight(), photoFramingActive, photoAspectMode,
                safeTopPx, safeBotPx, getResources().getDisplayMetrics().density);
        return new RectF(r[0], r[1], r[2], r[3]);
    }

    /** Sets device UI orientation in degrees (0=portrait, 90/-90=landscape, 180=upside-down) so leveler follows landscape! */
    public void setDeviceOrientationDegrees(float uiRotDeg) {
        if (Math.abs(shortestAngleDiff(this.targetBaseOrientDeg, uiRotDeg)) > 1f) {
            this.targetBaseOrientDeg = uiRotDeg;
            // Briefly wake leveler on Portrait <-> Landscape rotation
            this.levelAlignedSinceMs = 0L;
            this.isLevelLocked = false;
            if (showLeveler) invalidate();
        }
    }

    public void setHorizonDegrees(float deg) {
        if (!showLeveler) {
            this.horizonDegrees = deg;
            return;
        }
        long now = SystemClock.uptimeMillis();
        float absDeg = Math.abs(deg);

        // Hysteresis prevents hand micro-jitter from flickering leveler in/out
        boolean nowLevel = isLevelLocked ? (absDeg <= 2.2f) : (absDeg <= 1.3f);
        if (nowLevel && !isLevelLocked) {
            isLevelLocked = true;
            levelAlignedSinceMs = now;
            if (levelAlpha > 0.3f) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        } else if (!nowLevel && isLevelLocked) {
            isLevelLocked = false;
            levelAlignedSinceMs = 0L;
        } else if (nowLevel && levelAlignedSinceMs == 0L) {
            levelAlignedSinceMs = now;
        }

        boolean orientMoving = Math.abs(shortestAngleDiff(curBaseOrientDeg, targetBaseOrientDeg)) > 0.3f;
        boolean shouldHide = isLevelLocked && levelAlignedSinceMs > 0L && (now - levelAlignedSinceMs) >= LEVEL_HOLD_HIDE_MS;
        float targetAlpha = shouldHide ? 0f : 1f;
        boolean alphaAnimating = Math.abs(levelAlpha - targetAlpha) > 0.01f;
        boolean countdownPending = isLevelLocked && !shouldHide;

        if (Math.abs(this.horizonDegrees - deg) > 0.15f || orientMoving || alphaAnimating || countdownPending) {
            this.horizonDegrees = deg;
            invalidate();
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

        float[] rect = PreviewFrame.compute(w, h, photoFramingActive, photoAspectMode,
                safeTopPx, safeBotPx, getResources().getDisplayMetrics().density);
        float frameTop = rect[1];
        float frameBot = rect[3];

        // Subtle hairline borders along the exact edges of the WYSIWYG camera frame (GL draws pure black outside)
        if (frameTop > 1f) {
            canvas.drawLine(0f, frameTop, w, frameTop, frameLinePaint);
        }
        if (frameBot < h - 1f) {
            canvas.drawLine(0f, frameBot, w, frameBot, frameLinePaint);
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
            long now = SystemClock.uptimeMillis();
            boolean shouldHide = isLevelLocked && levelAlignedSinceMs > 0L
                    && (now - levelAlignedSinceMs) >= LEVEL_HOLD_HIDE_MS;
            float targetAlpha = shouldHide ? 0f : 1f;
            if (Math.abs(levelAlpha - targetAlpha) > 0.01f) {
                levelAlpha += (targetAlpha - levelAlpha) * 0.22f;
                if (Math.abs(levelAlpha - targetAlpha) <= 0.01f) levelAlpha = targetAlpha;
                postInvalidateOnAnimation();
            } else {
                levelAlpha = targetAlpha;
            }

            // Smoothly glide base orientation when phone rotates Portrait <-> Landscape
            float dAngle = shortestAngleDiff(curBaseOrientDeg, targetBaseOrientDeg);
            if (Math.abs(dAngle) > 0.25f) {
                curBaseOrientDeg += dAngle * 0.24f;
                postInvalidateOnAnimation();
            } else {
                curBaseOrientDeg = targetBaseOrientDeg;
            }

            if (levelAlpha > 0.01f) {
                float cx = w * 0.5f;
                float cy = (frameTop + frameBot) * 0.5f;
                float barHalf = dp(34f);
                float gap = dp(12f);

                int guideAlpha = Math.round(0x66 * levelAlpha);
                levelGuidePaint.setColor((guideAlpha << 24) | 0x00FFFFFF);

                int barBaseAlpha = isLevelLocked ? 0xFF : 0xCC;
                int barAlpha = Math.round(barBaseAlpha * levelAlpha);
                int barRgb = isLevelLocked ? 0x00FFD60A : 0x00FFFFFF;
                levelPaint.setColor((barAlpha << 24) | barRgb);

                canvas.save();
                // Rotate entire leveler assembly (guide ticks + level bar) to match Portrait / Landscape!
                canvas.rotate(curBaseOrientDeg, cx, cy);

                canvas.drawLine(cx - barHalf - gap - dp(10f), cy, cx - barHalf - gap, cy, levelGuidePaint);
                canvas.drawLine(cx + barHalf + gap, cy, cx + barHalf + gap + dp(10f), cy, levelGuidePaint);

                canvas.save();
                // Positive rotation keeps bar parallel to real-world horizon in both Portrait & Landscape!
                canvas.rotate(isLevelLocked ? 0f : horizonDegrees, cx, cy);
                canvas.drawLine(cx - barHalf, cy, cx + barHalf, cy, levelPaint);
                canvas.restore();

                canvas.restore();
            }
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
