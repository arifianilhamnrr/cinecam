package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Yellow corners around a scanned code. Glides along while the code or the phone moves. */
final class CodeFrameView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float[] now = new float[8];
    private float[] target;

    CodeFrameView(Context context) {
        super(context);
        paint.setColor(0xFFFFD60A);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(context, 3));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setShadowLayer(Ui.dp(context, 3), 0f, 0f, 0x66000000);
    }

    /** @param corners four x, y pairs, each 0..1 of this view, or null to hide the frame */
    void setCorners(float[] corners) {
        if (corners != null && target == null) System.arraycopy(corners, 0, now, 0, 8);
        target = corners;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (target == null) return;
        boolean moving = false;
        for (int i = 0; i < 8; i++) {
            float step = (target[i] - now[i]) * 0.3f;
            now[i] += step;
            moving |= Math.abs(step) > 0.0005f;
        }
        path.reset();
        for (int i = 0; i < 4; i++) {
            float x = now[i * 2] * getWidth();
            float y = now[i * 2 + 1] * getHeight();
            int before = (i + 3) % 4;
            int after = (i + 1) % 4;
            path.moveTo(x + (now[before * 2] * getWidth() - x) * 0.24f,
                    y + (now[before * 2 + 1] * getHeight() - y) * 0.24f);
            path.lineTo(x, y);
            path.lineTo(x + (now[after * 2] * getWidth() - x) * 0.24f,
                    y + (now[after * 2 + 1] * getHeight() - y) * 0.24f);
        }
        canvas.drawPath(path, paint);
        if (moving) postInvalidateOnAnimation();
    }
}
