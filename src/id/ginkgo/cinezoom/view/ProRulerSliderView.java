package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Professional cinema-camera horizontal tick-grid ruler slider (inspired by Leica / iOS 27 Pro Camera dial):
 * - Dense vertical tick grid (tall major ticks + fine sub-ticks) with smooth edge alpha fade
 * - Fixed glowing gold center needle
 * - Direct horizontal finger drag + tap-to-nudge with crisp CLOCK_TICK haptic detents
 * - Displays crisp value labels right below major ticks (e.g. 100 · 200 · 400 · 800 · 1600)
 */
public class ProRulerSliderView extends View {

    public interface Listener {
        void onValueChanged(int index, boolean fromUser);
        void onInteractionChanged(boolean dragging);
    }

    private final Paint minorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint majorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Listener listener;
    private String[] stepLabels = new String[]{"0", "1"};
    private int majorStride = 2;
    private int subTicksPerStep = 4;

    private float scrollIndex = 0f; // continuous position in [0 .. stepLabels.length - 1]
    private int currentIndex = 0;
    private boolean dragging = false;
    private float downX = 0f;
    private float dragStartScroll = 0f;

    public ProRulerSliderView(Context context) {
        super(context);
        minorTickPaint.setStrokeWidth(dp(1.0f));
        minorTickPaint.setStrokeCap(Paint.Cap.ROUND);

        majorTickPaint.setStrokeWidth(dp(1.65f));
        majorTickPaint.setStrokeCap(Paint.Cap.ROUND);

        needlePaint.setColor(0xFFFFD60A);
        needlePaint.setStrokeWidth(dp(2.4f));
        needlePaint.setStrokeCap(Paint.Cap.ROUND);

        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(sp(10.0f));
        labelPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void configure(String[] labels, int majorStride, int subTicksPerStep, int initialIndex) {
        this.stepLabels = (labels != null && labels.length >= 2) ? labels : new String[]{"0", "1"};
        this.majorStride = Math.max(1, majorStride);
        this.subTicksPerStep = Math.max(1, subTicksPerStep);
        setSelectedIndex(initialIndex, false);
    }

    public void setSelectedIndex(int idx, boolean notify) {
        int clamped = Math.max(0, Math.min(stepLabels.length - 1, idx));
        this.currentIndex = clamped;
        this.scrollIndex = clamped;
        invalidate();
        if (notify && listener != null) {
            listener.onValueChanged(clamped, false);
        }
    }

    public int getSelectedIndex() {
        return currentIndex;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, (int) dp(52f));
    }

    private float getStepPx() {
        // Comfortable spacing so major labels never crowd each other
        return (majorStride == 1) ? dp(44f) : dp(28f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || stepLabels == null || stepLabels.length < 2) return;

        float cx = w * 0.5f;
        float stepPx = getStepPx();
        float tickBaseY = dp(24f);
        float labelY = dp(43f);
        int count = stepLabels.length;
        int totalSub = (count - 1) * subTicksPerStep;
        float subPx = stepPx / (float) subTicksPerStep;
        float maxVis = w * 0.48f;

        // Draw dense ruler grid ticks with smooth edge alpha fade
        for (int s = 0; s <= totalSub; s++) {
            float posStep = s / (float) subTicksPerStep;
            float x = cx + (posStep - scrollIndex) * stepPx;
            if (x < dp(6f) || x > w - dp(6f)) continue;

            float dist = Math.abs(x - cx);
            float fade = 1f - Math.max(0f, Math.min(1f, (dist - maxVis * 0.45f) / Math.max(1f, maxVis * 0.55f)));
            if (fade <= 0.02f) continue;

            boolean isStep = (s % subTicksPerStep == 0);
            int stepIdx = s / subTicksPerStep;
            boolean isMajor = isStep && (stepIdx % majorStride == 0 || stepIdx == 0 || stepIdx == count - 1);

            float tickH = isMajor ? dp(15f) : (isStep ? dp(10.5f) : dp(6.5f));
            int alpha = Math.round((isMajor ? 225 : (isStep ? 150 : 95)) * fade);
            Paint p = isMajor ? majorTickPaint : minorTickPaint;
            p.setColor((alpha << 24) | 0x00FFFFFF);
            canvas.drawLine(x, tickBaseY - tickH, x, tickBaseY, p);

            if (isMajor && stepIdx < count) {
                boolean isActive = (stepIdx == currentIndex);
                int txtAlpha = Math.round((isActive ? 255 : 195) * fade);
                int rgb = isActive ? 0x00FFD60A : 0x00FFFFFF;
                labelPaint.setColor((txtAlpha << 24) | rgb);
                canvas.drawText(stepLabels[stepIdx], x, labelY, labelPaint);
            }
        }

        // Fixed glowing gold center indicator needle
        canvas.drawLine(cx, tickBaseY - dp(19f), cx, tickBaseY + dp(2f), needlePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (stepLabels == null || stepLabels.length < 2) return false;
        float stepPx = getStepPx();
        int maxIdx = stepLabels.length - 1;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                dragStartScroll = scrollIndex;
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (listener != null) listener.onInteractionChanged(true);
                return true;

            case MotionEvent.ACTION_MOVE:
                if (dragging) {
                    float dx = event.getX() - downX;
                    // Pulling finger left increases value (natural camera wheel / ruler physics)
                    float nextScroll = dragStartScroll - (dx / stepPx);
                    scrollIndex = Math.max(0f, Math.min(maxIdx, nextScroll));
                    int snapped = Math.max(0, Math.min(maxIdx, Math.round(scrollIndex)));
                    if (snapped != currentIndex) {
                        currentIndex = snapped;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        if (listener != null) listener.onValueChanged(currentIndex, true);
                    }
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    // Snap cleanly onto exact tick mark
                    scrollIndex = currentIndex;
                    invalidate();
                    if (listener != null) listener.onInteractionChanged(false);
                }
                return true;
        }
        return super.onTouchEvent(event);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
}
