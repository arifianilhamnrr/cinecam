package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;

import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Viewfinder Grid 3x3 + Auto-Hiding Horizon Waterpass Leveler (hides 1s after holding straight,
 * reappears immediately on tilt, follows Portrait & Landscape) + Photo/Portrait live aspect framing.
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

    private boolean photoFramingActive = false;
    private int photoAspectMode = AppSettings.ASPECT_4_3;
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
        frameLinePaint.setColor(0x33FFFFFF);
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

        float frameTop = 0f;
        float frameBot = h;

        // Live aspect ratio framing bars in Photo / Portrait modes (4:3 or 1:1)
        if (photoFramingActive && photoAspectMode != AppSettings.ASPECT_16_9) {
            float desiredH = (photoAspectMode == AppSettings.ASPECT_1_1) ? (float) w : (w * 4f / 3f);
            if (desiredH < h - dp(20f)) {
                float topLimit = (safeTopPx > 0f) ? (safeTopPx + dp(4f)) : dp(78f);
                float botLimit = (safeBotPx > dp(100f)) ? (safeBotPx - dp(8f)) : (h - dp(224f));
                float availH = botLimit - topLimit;
                if (availH >= desiredH) {
                    // Center cleanly inside the exact clear space between top bar and zoom pill!
                    frameTop = topLimit + (availH - desiredH) * 0.5f;
                    frameBot = frameTop + desiredH;
                } else {
                    // Always keep bottom edge cleanly ABOVE the 0.6/1x/2x zoom buttons!
                    frameBot = Math.min(h, botLimit);
                    frameTop = Math.max(0f, frameBot - desiredH);
                }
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
