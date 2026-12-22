package id.ginkgo.cinezoom.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * iOS 27 Liquid Glass Zoom Control:
 * - Collapsed: translucent frosted glass capsule with specular rim + circular preset pills (0.6, 1x, 2x, 5x).
 * - Expanded (hold or horizontal drag): Liquid Glass curved rotary arc dial with glowing gold needle & haptic ticks.
 */
public class ZoomWheelView extends View {

    public interface Listener {
        void onPresetTapped(float zoom);
        void onWheelDraggedToZoom(float zoom);
        void onExpandedChanged(boolean expanded);
    }

    private final Paint capsuleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capsuleSheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capsuleRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnIdlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnActiveFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnActiveRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dialBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dialRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint majorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint readoutBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint readoutRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint readoutPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Listener listener;
    private float[] presets = new float[]{0.6f, 1.0f, 2.0f, 5.0f};
    private float minZoom = 0.6f;
    private float maxZoom = 8.0f;
    private float currentZoom = 1.0f;
    private float iconRotationDeg = 0f;

    private boolean expanded = false;
    private float downX = 0f;
    private float startProgress = 0f;
    private boolean draggingWheel = false;
    private int lastHapticBucket = -1;

    private final RectF capsuleRect = new RectF();
    private final RectF readoutRect = new RectF();
    private final Runnable collapseRunnable = () -> {
        expanded = false;
        draggingWheel = false;
        if (listener != null) listener.onExpandedChanged(false);
        invalidate();
    };
    private final Runnable longPressExpandRunnable = () -> {
        if (!expanded) {
            expanded = true;
            draggingWheel = true;
            startProgress = zoomToProgress(currentZoom);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (listener != null) listener.onExpandedChanged(true);
            invalidate();
        }
    };

    public boolean isWheelExpanded() {
        return expanded;
    }

    public RectF getCapsuleLocalRect() {
        return new RectF(capsuleRect);
    }

    public ZoomWheelView(Context context) {
        super(context);
        capsuleRimPaint.setStyle(Paint.Style.STROKE);
        capsuleRimPaint.setStrokeWidth(dp(1.0f));

        btnIdlePaint.setColor(0x28FFFFFF);
        btnActiveFillPaint.setColor(0x40FFFFFF);
        btnActiveRimPaint.setStyle(Paint.Style.STROKE);
        btnActiveRimPaint.setColor(0x88FFFFFF);
        btnActiveRimPaint.setStrokeWidth(dp(0.9f));

        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(sp(11.5f));
        textPaint.setFakeBoldText(true);

        dialBgPaint.setColor(0xA6121218);
        dialRimPaint.setStyle(Paint.Style.STROKE);
        dialRimPaint.setColor(0x55FFFFFF);
        dialRimPaint.setStrokeWidth(dp(1.1f));

        tickPaint.setColor(0x66FFFFFF);
        tickPaint.setStrokeWidth(dp(1.2f));
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        majorTickPaint.setColor(0xEEFFFFFF);
        majorTickPaint.setStrokeWidth(dp(2.0f));
        majorTickPaint.setStrokeCap(Paint.Cap.ROUND);

        needlePaint.setColor(0xFFFFD60A);
        needlePaint.setStrokeWidth(dp(2.5f));
        needlePaint.setStrokeCap(Paint.Cap.ROUND);

        readoutBgPaint.setColor(0x9916161E);
        readoutRimPaint.setStyle(Paint.Style.STROKE);
        readoutRimPaint.setColor(0x66FFD60A);
        readoutRimPaint.setStrokeWidth(dp(1.0f));

        readoutPaint.setColor(0xFFFFD60A);
        readoutPaint.setTextAlign(Paint.Align.CENTER);
        readoutPaint.setTextSize(sp(13.5f));
        readoutPaint.setFakeBoldText(true);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void configure(boolean hasUltrawide, float uwBase, float maxZ) {
        this.minZoom = hasUltrawide ? uwBase : 1.0f;
        this.maxZoom = Math.max(2.0f, maxZ);
        if (hasUltrawide) {
            this.presets = new float[]{uwBase, 1.0f, 2.0f};
        } else {
            this.presets = new float[]{1.0f, 2.0f};
        }
        invalidate();
    }

    public void setCurrentZoom(float zoom) {
        this.currentZoom = Math.max(minZoom, Math.min(maxZoom, zoom));
        invalidate();
    }

    public void setIconRotation(float deg) {
        this.iconRotationDeg = deg;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = (int) dp(106f);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (!expanded) {
            drawCollapsedPills(canvas, w, h);
        } else {
            drawExpandedCurvedWheel(canvas, w, h);
        }
    }

    private void drawCollapsedPills(Canvas canvas, int w, int h) {
        int n = presets.length;
        float btnSize = dp(35f);
        float spacing = dp(7f);
        float padH = dp(5f);
        float padV = dp(4f);
        float totalW = n * btnSize + (n - 1) * spacing + padH * 2f;
        float totalH = btnSize + padV * 2f;

        float left = (w - totalW) * 0.5f;
        float bottom = h - dp(8f);
        float top = bottom - totalH;

        capsuleRect.set(left, top, left + totalW, bottom);
        // Outer capsule is rendered live via QWEA0 Liquid Glass GL refraction behind this view!

        int activeIdx = findClosestPresetIndex(currentZoom);

        for (int i = 0; i < n; i++) {
            float cx = left + padH + i * (btnSize + spacing) + btnSize * 0.5f;
            float cy = top + totalH * 0.5f;
            boolean isActive = (i == activeIdx);
            float radius = isActive ? btnSize * 0.5f : btnSize * 0.41f;

            canvas.drawCircle(cx, cy, radius, isActive ? btnActiveFillPaint : btnIdlePaint);
            if (isActive) {
                canvas.drawCircle(cx, cy, radius - dp(0.5f), btnActiveRimPaint);
            }

            String label = isActive ? formatZoomLabel(currentZoom, true) : formatZoomLabel(presets[i], false);
            textPaint.setColor(isActive ? 0xFFFFD60A : 0xEBFFFFFF);
            textPaint.setTextSize(isActive ? sp(11.5f) : sp(10.5f));

            canvas.save();
            canvas.rotate(iconRotationDeg, cx, cy);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textY = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(label, cx, textY, textPaint);
            canvas.restore();
        }
    }

    private void drawExpandedCurvedWheel(Canvas canvas, int w, int h) {
        float cx = w * 0.5f;
        float wheelRadius = w * 0.94f;
        // Sit the arc cleanly in the lower 68dp so the floating readout pill ABOVE NEVER collides with the needle!
        float arcTopY = h - dp(66f);
        float arcCenterY = arcTopY + wheelRadius;

        // Floating glass readout pill cleanly above the curved arc (ALWAYS horizontal so it never overflows vertically!)
        int eqMm = Math.max(13, Math.round(currentZoom * 26f));
        String readout = formatZoomLabel(currentZoom, true) + " · " + eqMm + "mm";
        float pillH = dp(24f);
        float pillW = Math.max(dp(98f), readoutPaint.measureText(readout) + dp(22f));
        float pillBottom = arcTopY - dp(10f);
        float pillTop = Math.max(dp(2f), pillBottom - pillH);
        readoutRect.set(cx - pillW * 0.5f, pillTop, cx + pillW * 0.5f, pillTop + pillH);
        canvas.drawRoundRect(readoutRect, pillH * 0.5f, pillH * 0.5f, readoutBgPaint);
        canvas.drawRoundRect(readoutRect, pillH * 0.5f, pillH * 0.5f, readoutRimPaint);

        Paint.FontMetrics rfm = readoutPaint.getFontMetrics();
        canvas.drawText(readout, cx, readoutRect.centerY() - (rfm.ascent + rfm.descent) * 0.5f, readoutPaint);

        // Liquid Glass curved rotary arc background (clipped cleanly inside view bottom)
        canvas.save();
        canvas.clipRect(0f, arcTopY - dp(8f), w, h);
        canvas.drawCircle(cx, arcCenterY, wheelRadius + dp(4f), dialBgPaint);
        canvas.drawCircle(cx, arcCenterY, wheelRadius + dp(4f), dialRimPaint);

        float curProg = zoomToProgress(currentZoom);
        float maxAngleSpanDeg = 27f;
        int totalTicks = 60;

        for (int i = 0; i <= totalTicks; i++) {
            float p = i / (float) totalTicks;
            float deltaProg = p - curProg;
            float angleDeg = deltaProg * 68f;
            if (Math.abs(angleDeg) > maxAngleSpanDeg) continue;

            double rad = Math.toRadians(angleDeg - 90.0);
            boolean major = (i % 6 == 0);
            float outerR = wheelRadius - dp(1f);
            float innerR = outerR - (major ? dp(14f) : dp(7.5f));

            float x1 = cx + (float) Math.cos(rad) * innerR;
            float y1 = arcCenterY + (float) Math.sin(rad) * innerR;
            float x2 = cx + (float) Math.cos(rad) * outerR;
            float y2 = arcCenterY + (float) Math.sin(rad) * outerR;

            canvas.drawLine(x1, y1, x2, y2, major ? majorTickPaint : tickPaint);
        }

        float[] keyMarks = new float[]{minZoom, 1.0f, 2.0f, 3.0f, 5.0f, maxZoom};
        textPaint.setTextSize(sp(10.0f));
        for (float km : keyMarks) {
            if (km < minZoom - 0.01f || km > maxZoom + 0.01f) continue;
            float p = zoomToProgress(km);
            float angleDeg = (p - curProg) * 68f;
            if (Math.abs(angleDeg) > maxAngleSpanDeg - 3.5f) continue;
            double rad = Math.toRadians(angleDeg - 90.0);
            float labelR = wheelRadius - dp(26f);
            float lx = cx + (float) Math.cos(rad) * labelR;
            float ly = arcCenterY + (float) Math.sin(rad) * labelR;
            textPaint.setColor(Math.abs(km - currentZoom) < 0.08f ? 0xFFFFD60A : 0xCCFFFFFF);
            String markLabel = (km < 0.8f) ? "15mm"
                    : (Math.abs(km - 1.0f) < 0.05f ? "26mm"
                    : (Math.abs(km - 2.0f) < 0.05f ? "52mm" : formatZoomLabel(km, true)));
            canvas.drawText(markLabel, lx, ly + dp(3.5f), textPaint);
        }

        // Glowing gold center indicator needle strictly inside the arc rim
        float needleTopY = arcCenterY - wheelRadius - dp(2f);
        float needleBotY = arcCenterY - wheelRadius + dp(16f);
        canvas.drawLine(cx, needleTopY, cx, needleBotY, needlePaint);
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                removeCallbacks(collapseRunnable);
                downX = event.getX();
                startProgress = zoomToProgress(currentZoom);
                draggingWheel = expanded;
                if (!expanded) {
                    if (!isInsideCapsule(downX, event.getY())) return false;
                    postDelayed(longPressExpandRunnable, 200);
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;

            case MotionEvent.ACTION_MOVE:
                float dx = event.getX() - downX;
                if (!expanded && Math.abs(dx) > dp(10f)) {
                    removeCallbacks(longPressExpandRunnable);
                    expanded = true;
                    draggingWheel = true;
                    startProgress = zoomToProgress(currentZoom);
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    if (listener != null) listener.onExpandedChanged(true);
                }
                if (draggingWheel) {
                    float spanPx = Math.max(dp(220f), getWidth() * 0.72f);
                    float nextProg = Math.max(0f, Math.min(1f, startProgress - (dx / spanPx)));
                    float nextZoom = progressToZoom(nextProg);
                    checkHapticTick(nextProg);
                    if (listener != null) {
                        listener.onWheelDraggedToZoom(nextZoom);
                    } else {
                        currentZoom = nextZoom;
                        invalidate();
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPressExpandRunnable);
                if (!draggingWheel && !expanded && event.getActionMasked() == MotionEvent.ACTION_UP) {
                    int tappedIdx = hitTestPreset(event.getX(), event.getY());
                    if (tappedIdx >= 0 && tappedIdx < presets.length) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        if (listener != null) listener.onPresetTapped(presets[tappedIdx]);
                    }
                } else if (expanded) {
                    draggingWheel = false;
                    postDelayed(collapseRunnable, 1250);
                }
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void checkHapticTick(float prog) {
        int bucket = Math.round(prog * 24f);
        if (bucket != lastHapticBucket) {
            lastHapticBucket = bucket;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    private boolean isInsideCapsule(float x, float y) {
        return x >= capsuleRect.left - dp(12f) && x <= capsuleRect.right + dp(12f)
                && y >= capsuleRect.top - dp(12f) && y <= capsuleRect.bottom + dp(12f);
    }

    private int hitTestPreset(float x, float y) {
        if (!isInsideCapsule(x, y)) return -1;
        int n = presets.length;
        float rel = (x - capsuleRect.left) / Math.max(1f, capsuleRect.width());
        int idx = (int) (rel * n);
        return Math.max(0, Math.min(n - 1, idx));
    }

    private int findClosestPresetIndex(float z) {
        int best = 0;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < presets.length; i++) {
            double d = Math.abs(Math.log(Math.max(0.1f, z) / presets[i]));
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    private float zoomToProgress(float z) {
        float c = Math.max(minZoom, Math.min(maxZoom, z));
        double denom = Math.log(maxZoom / minZoom);
        if (denom <= 1e-6) return 0f;
        return (float) (Math.log(c / minZoom) / denom);
    }

    private float progressToZoom(float p) {
        float c = Math.max(0f, Math.min(1f, p));
        return (float) (minZoom * Math.pow(maxZoom / minZoom, c));
    }

    private static String formatZoomLabel(float z, boolean withX) {
        if (z < 0.995f) {
            String s = String.format(Locale.US, "%.1f", z);
            if (s.startsWith("0.")) s = s.substring(1);
            return withX ? s + "x" : s;
        }
        float rounded = Math.round(z * 10f) / 10f;
        if (Math.abs(rounded - Math.round(rounded)) < 0.05f) {
            return Math.round(rounded) + (withX ? "x" : "");
        }
        return String.format(Locale.US, "%.1f", rounded) + (withX ? "x" : "");
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
}
