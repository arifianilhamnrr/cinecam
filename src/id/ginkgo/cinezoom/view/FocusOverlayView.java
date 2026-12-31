package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * iPhone-style yellow tap-to-focus reticle + vertical Exposure (EV) sun slider + AE/AF Lock indicator.
 */
public class FocusOverlayView extends View {
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sunPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint faceTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private boolean visible = false;
    private boolean locked = false;
    private float focusX = 0f;
    private float focusY = 0f;
    private float evNorm = 0f; // [-1.0 .. +1.0]
    private float animScale = 1.0f;

    // Cinematic Mode live face tracking corner brackets (iOS style)
    private boolean showFaceBracket = false;
    private float faceNormX = 0.5f;
    private float faceNormY = 0.45f;
    private float faceNormW = 0.24f;
    private float faceNormH = 0.20f;

    private final Runnable hideRunnable = () -> {
        if (!locked) {
            visible = false;
            invalidate();
        }
    };

    public FocusOverlayView(Context context) {
        super(context);
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setColor(0xFFFFCC00);
        boxPaint.setStrokeWidth(dp(1.8f));

        linePaint.setColor(0xBBFFCC00);
        linePaint.setStrokeWidth(dp(1.2f));

        sunPaint.setStyle(Paint.Style.FILL);
        sunPaint.setColor(0xFFFFD60A);

        faceTrackPaint.setStyle(Paint.Style.STROKE);
        faceTrackPaint.setColor(0xDDFFD60A);
        faceTrackPaint.setStrokeWidth(dp(2.0f));
        faceTrackPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void updateCinematicFaceBracket(boolean show, float normX, float normY, float normW, float normH) {
        this.showFaceBracket = show;
        if (show) {
            this.faceNormX = this.faceNormX * 0.72f + normX * 0.28f;
            this.faceNormY = this.faceNormY * 0.72f + normY * 0.28f;
            this.faceNormW = this.faceNormW * 0.72f + normW * 0.28f;
            this.faceNormH = this.faceNormH * 0.72f + normH * 0.28f;
        }
        invalidate();
    }

    public void showFocus(float x, float y, boolean isLocked, float evNormalized) {
        removeCallbacks(hideRunnable);
        this.focusX = x;
        this.focusY = y;
        this.locked = isLocked;
        this.evNorm = Math.max(-1f, Math.min(1f, evNormalized));
        this.visible = true;
        this.animScale = 1.32f;
        invalidate();
        postDelayed(() -> {
            animScale = 1.0f;
            invalidate();
        }, 70);
        if (!locked) {
            postDelayed(hideRunnable, 2800);
        }
    }

    public void updateEvNormalized(float evNormalized) {
        removeCallbacks(hideRunnable);
        this.evNorm = Math.max(-1f, Math.min(1f, evNormalized));
        this.visible = true;
        invalidate();
        if (!locked) {
            postDelayed(hideRunnable, 2800);
        }
    }

    public boolean isReticleVisible() {
        return visible;
    }

    public void hide() {
        removeCallbacks(hideRunnable);
        visible = false;
        locked = false;
        invalidate();
    }

    private float uiRotDeg = 0f;
    private final android.graphics.RectF frameRect = new android.graphics.RectF();

    /** Device orientation (same value used for rotated icons) so the EV slider follows landscape. */
    public void setUiRotationDegrees(float deg) {
        uiRotDeg = deg;
        invalidate();
    }

    /** Active WYSIWYG preview frame inside this view so face brackets align 1:1 with the picture. */
    public void setPreviewFrameRect(android.graphics.RectF rect) {
        if (rect != null && rect.width() > 0f && rect.height() > 0f) {
            frameRect.set(rect);
            if (showFaceBracket) invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (showFaceBracket && getWidth() > 0 && getHeight() > 0) {
            float fl = frameRect.width() > 0f ? frameRect.left : 0f;
            float ft = frameRect.height() > 0f ? frameRect.top : 0f;
            float fw = frameRect.width() > 0f ? frameRect.width() : getWidth();
            float fh = frameRect.height() > 0f ? frameRect.height() : getHeight();
            float cx = fl + faceNormX * fw;
            float cy = ft + faceNormY * fh;
            float hw = Math.max(dp(30f), faceNormW * fw * 0.55f);
            float hh = Math.max(dp(36f), faceNormH * fh * 0.55f);
            float c = dp(12f);
            float l = cx - hw, r = cx + hw, t = cy - hh, b = cy + hh;
            // Clean iOS Cinematic corner brackets
            canvas.drawLine(l, t, l + c, t, faceTrackPaint);
            canvas.drawLine(l, t, l, t + c, faceTrackPaint);
            canvas.drawLine(r, t, r - c, t, faceTrackPaint);
            canvas.drawLine(r, t, r, t + c, faceTrackPaint);
            canvas.drawLine(l, b, l + c, b, faceTrackPaint);
            canvas.drawLine(l, b, l, b - c, faceTrackPaint);
            canvas.drawLine(r, b, r - c, b, faceTrackPaint);
            canvas.drawLine(r, b, r, b - c, faceTrackPaint);
        }

        if (!visible) return;

        float half = dp(34f) * animScale;
        float tick = dp(6f);

        // Main yellow square
        canvas.drawRect(focusX - half, focusY - half, focusX + half, focusY + half, boxPaint);
        // Inner edge ticks (iPhone style)
        canvas.drawLine(focusX, focusY - half, focusX, focusY - half + tick, boxPaint);
        canvas.drawLine(focusX, focusY + half, focusX, focusY + half - tick, boxPaint);
        canvas.drawLine(focusX - half, focusY, focusX - half + tick, focusY, boxPaint);
        canvas.drawLine(focusX + half, focusY, focusX + half - tick, focusY, boxPaint);

        // Vertical EV slider beside the box (left if box near right edge)
        float sliderHalfH = dp(48f);
        double th = Math.toRadians(uiRotDeg);
        float cs = (float) Math.cos(th);
        float sn = (float) Math.sin(th);
        float off = half + dp(18f);
        float margin = dp(14f);
        // Pick the side (in the user's rotated frame) where the whole slider stays on screen.
        float side = 1f;
        for (int pass = 0; pass < 2; pass++) {
            float lx = side * off;
            // slider centre in screen coords after rotating about the focus point
            float cx = focusX + lx * cs;
            float cy = focusY + lx * sn;
            float ext = Math.abs(sliderHalfH * sn) + dp(8f);
            float extY = Math.abs(sliderHalfH * cs) + dp(8f);
            if (cx - ext >= margin && cx + ext <= getWidth() - margin
                    && cy - extY >= margin && cy + extY <= getHeight() - margin) break;
            side = -side;
        }
        canvas.save();
        canvas.rotate(uiRotDeg, focusX, focusY);
        float sliderX = focusX + side * off;
        float sunY = focusY - evNorm * sliderHalfH;

        canvas.drawLine(sliderX, focusY - sliderHalfH, sliderX, sunY - dp(10f), linePaint);
        canvas.drawLine(sliderX, sunY + dp(10f), sliderX, focusY + sliderHalfH, linePaint);

        // Sun icon
        float sunR = dp(4.5f);
        canvas.drawCircle(sliderX, sunY, sunR, sunPaint);
        for (int i = 0; i < 8; i++) {
            double rad = i * Math.PI / 4.0;
            float r1 = sunR + dp(2.0f);
            float r2 = sunR + dp(4.2f);
            canvas.drawLine(
                    sliderX + (float) Math.cos(rad) * r1,
                    sunY + (float) Math.sin(rad) * r1,
                    sliderX + (float) Math.cos(rad) * r2,
                    sunY + (float) Math.sin(rad) * r2,
                    linePaint);
        }
        canvas.restore();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
