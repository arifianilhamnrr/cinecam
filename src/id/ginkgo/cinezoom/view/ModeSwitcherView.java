package id.ginkgo.cinezoom.view;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * iOS 27 Liquid Glass floating scrollable 6-mode capsule switcher:
 * TIME-LAPSE | SLO-MO | CINEMATIC | VIDEO | PHOTO | PORTRAIT
 *
 * The active mode always glides smoothly into the centered luminous glass pill,
 * supporting both direct tap-to-jump and smooth finger dragging with haptic detents.
 */
public class ModeSwitcherView extends View {
    public static final int MODE_TIMELAPSE = 0;
    public static final int MODE_SLOMO = 1;
    public static final int MODE_CINEMATIC = 2;
    public static final int MODE_VIDEO = 3;
    public static final int MODE_PHOTO = 4;
    public static final int MODE_PORTRAIT = 5;
    public static final int MODE_MACRO = 6;
    public static final int MODE_PANORAMA = 7;
    public static final int MODE_DOUBLE_EXPOSURE = 8;
    public static final int MODE_COUNT = 9;

    public interface Listener {
        void onModeSelected(int mode);
    }

    private static final String[] LABELS = {
            "TIME-LAPSE", "SLO-MO", "CINEMATIC", "VIDEO", "PHOTO", "PORTRAIT", "MACRO", "PANO", "DOUBLE"
    };

    private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF thumbRect = new RectF();

    private Listener listener;
    private int activeMode = MODE_VIDEO;
    private float scrollPos = MODE_VIDEO; // continuous mode index centered in the capsule
    private ValueAnimator animator;

    private boolean dragging = false;
    private float downX = 0f;
    private float dragStartPos = 0f;
    private int lastDragSnap = -1;

    public ModeSwitcherView(Context context) {
        super(context);
        thumbRimPaint.setStyle(Paint.Style.STROKE);
        thumbRimPaint.setStrokeWidth(dp(0.95f));

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(dp(10.5f));
        textPaint.setFakeBoldText(true);
        textPaint.setLetterSpacing(0.03f);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public int getActiveMode() {
        return activeMode;
    }

    public void setMode(int mode, boolean animate) {
        int clamped = Math.max(0, Math.min(MODE_COUNT - 1, mode));
        this.activeMode = clamped;
        float target = (float) clamped;
        if (animator != null) animator.cancel();
        if (animate) {
            animator = ValueAnimator.ofFloat(scrollPos, target);
            animator.setDuration(240);
            animator.setInterpolator(new DecelerateInterpolator(2.4f));
            animator.addUpdateListener(a -> {
                scrollPos = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        } else {
            scrollPos = target;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int availW = MeasureSpec.getSize(widthMeasureSpec);
        int desired = (int) dp(256f);
        setMeasuredDimension(availW > 0 ? Math.min(desired, availW) : desired, (int) dp(36f));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        thumbFillPaint.setShader(new LinearGradient(0, 0, 0, h, 0x4AFFFFFF, 0x22FFFFFF, Shader.TileMode.CLAMP));
        thumbRimPaint.setShader(new LinearGradient(0, 0, 0, h, 0x9CFFFFFF, 0x2CFFFFFF, Shader.TileMode.CLAMP));
    }

    private float getItemSpacingPx() {
        return dp(68f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w * 0.5f;
        float pad = dp(3.0f);
        float itemStep = getItemSpacingPx();

        // Dynamically size the centered Liquid Glass pill to fit the nearest active label nicely
        int nearest = Math.max(0, Math.min(MODE_COUNT - 1, Math.round(scrollPos)));
        float labelW = textPaint.measureText(LABELS[nearest]);
        float pillW = Math.max(dp(62f), labelW + dp(20f));
        thumbRect.set(cx - pillW * 0.5f, pad, cx + pillW * 0.5f, h - pad);
        float tr = thumbRect.height() * 0.5f;
        canvas.drawRoundRect(thumbRect, tr, tr, thumbFillPaint);
        canvas.drawRoundRect(thumbRect, tr, tr, thumbRimPaint);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;

        // Clip cleanly inside the capsule
        canvas.save();
        canvas.clipRect(dp(8f), 0f, w - dp(8f), h);

        for (int i = 0; i < MODE_COUNT; i++) {
            float offsetIdx = i - scrollPos;
            float itemCx = cx + offsetIdx * itemStep;
            if (itemCx < -itemStep || itemCx > w + itemStep) continue;

            // Smooth edge alpha fade near the left/right edges of the floating glass capsule
            float distFromCenter = Math.abs(itemCx - cx);
            float maxVis = w * 0.48f;
            float edgeFade = 1f - Math.max(0f, Math.min(1f, (distFromCenter - maxVis * 0.62f) / Math.max(1f, maxVis * 0.38f)));

            boolean isSelected = (i == nearest);
            int baseColor = isSelected ? 0xFFFFD60A : 0xD4FFFFFF;
            int alpha = Math.round(((baseColor >>> 24) & 0xFF) * edgeFade);
            textPaint.setColor((alpha << 24) | (baseColor & 0x00FFFFFF));
            canvas.drawText(LABELS[i], itemCx, textY, textPaint);
        }
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int w = getWidth();
        if (w <= 0) return false;
        float itemStep = getItemSpacingPx();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                dragStartPos = scrollPos;
                dragging = false;
                lastDragSnap = activeMode;
                if (animator != null) animator.cancel();
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = event.getX() - downX;
                if (Math.abs(dx) > dp(6f)) {
                    dragging = true;
                }
                if (dragging) {
                    // Dragging finger right pulls earlier modes toward center (natural iOS rail physics)
                    float raw = dragStartPos - (dx / itemStep);
                    scrollPos = Math.max(0f, Math.min(MODE_COUNT - 1f, raw));
                    int snap = Math.max(0, Math.min(MODE_COUNT - 1, Math.round(scrollPos)));
                    if (snap != lastDragSnap) {
                        lastDragSnap = snap;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                int target;
                if (dragging) {
                    target = Math.max(0, Math.min(MODE_COUNT - 1, Math.round(scrollPos)));
                } else {
                    float tapOffset = (event.getX() - w * 0.5f) / itemStep;
                    target = Math.max(0, Math.min(MODE_COUNT - 1, Math.round(scrollPos + tapOffset)));
                }
                dragging = false;
                boolean changed = (target != activeMode);
                if (changed) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                setMode(target, true);
                if (changed && listener != null) {
                    listener.onModeSelected(target);
                }
                return true;
            }
        }
        return super.onTouchEvent(event);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
