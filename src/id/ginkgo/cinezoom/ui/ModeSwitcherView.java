package id.ginkgo.cinezoom.ui;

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
 * iOS 27 Liquid Glass floating 4-mode capsule switcher:
 * CINEMATIC | VIDEO | PHOTO | PORTRAIT
 * Supports BOTH tapping AND smooth finger dragging (thumb glides live under finger & snaps!).
 */
public class ModeSwitcherView extends View {
    public static final int MODE_CINEMATIC = 0;
    public static final int MODE_VIDEO = 1;
    public static final int MODE_PHOTO = 2;
    public static final int MODE_PORTRAIT = 3;
    public static final int MODE_COUNT = 4;

    public interface Listener {
        void onModeSelected(int mode);
    }

    private static final String[] LABELS = {"CINEMATIC", "VIDEO", "PHOTO", "PORTRAIT"};

    private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF thumbRect = new RectF();

    private Listener listener;
    private int activeMode = MODE_VIDEO;
    private float thumbPos = 1f;
    private ValueAnimator animator;

    private boolean dragging = false;
    private float downX = 0f;
    private int lastDragSnap = -1;

    public ModeSwitcherView(Context context) {
        super(context);
        thumbRimPaint.setStyle(Paint.Style.STROKE);
        thumbRimPaint.setStrokeWidth(dp(0.9f));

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
            animator = ValueAnimator.ofFloat(thumbPos, target);
            animator.setDuration(230);
            animator.setInterpolator(new DecelerateInterpolator(2.2f));
            animator.addUpdateListener(a -> {
                thumbPos = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        } else {
            thumbPos = target;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int availW = MeasureSpec.getSize(widthMeasureSpec);
        int desired = (int) dp(328f);
        setMeasuredDimension(availW > 0 ? Math.min(desired, availW) : desired, (int) dp(38f));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        thumbFillPaint.setShader(new LinearGradient(0, 0, 0, h, 0x45FFFFFF, 0x22FFFFFF, Shader.TileMode.CLAMP));
        thumbRimPaint.setShader(new LinearGradient(0, 0, 0, h, 0x8EFFFFFF, 0x28FFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Outer capsule is rendered by live QWEA0 Liquid Glass refraction behind this view!
        float pad = dp(3.5f);
        float segW = (w - pad * 2f) / (float) MODE_COUNT;
        float thumbLeft = pad + thumbPos * segW;
        thumbRect.set(thumbLeft, pad, thumbLeft + segW, h - pad);
        float tr = thumbRect.height() * 0.5f;
        canvas.drawRoundRect(thumbRect, tr, tr, thumbFillPaint);
        canvas.drawRoundRect(thumbRect, tr, tr, thumbRimPaint);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;

        int nearest = Math.max(0, Math.min(MODE_COUNT - 1, Math.round(thumbPos)));
        for (int i = 0; i < MODE_COUNT; i++) {
            textPaint.setColor(i == nearest ? 0xFFFFD60A : 0xEBFFFFFF);
            canvas.drawText(LABELS[i], pad + segW * (i + 0.5f), textY, textPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float pad = dp(3.5f);
        float usableW = Math.max(1f, getWidth() - pad * 2f);
        float segW = usableW / (float) MODE_COUNT;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (animator != null) animator.cancel();
                downX = event.getX();
                dragging = false;
                lastDragSnap = activeMode;
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (Math.abs(event.getX() - downX) > dp(6f)) {
                    dragging = true;
                }
                if (dragging) {
                    float rawPos = ((event.getX() - pad) / segW) - 0.5f;
                    thumbPos = Math.max(0f, Math.min(MODE_COUNT - 1f, rawPos));
                    int snap = Math.round(thumbPos);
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
                int targetMode;
                if (dragging) {
                    targetMode = Math.max(0, Math.min(MODE_COUNT - 1, Math.round(thumbPos)));
                } else {
                    int tapped = (int) ((event.getX() - pad) / segW);
                    targetMode = Math.max(0, Math.min(MODE_COUNT - 1, tapped));
                }
                dragging = false;
                boolean changed = (targetMode != activeMode);
                if (changed) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                setMode(targetMode, true);
                if (changed && listener != null) {
                    listener.onModeSelected(targetMode);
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
