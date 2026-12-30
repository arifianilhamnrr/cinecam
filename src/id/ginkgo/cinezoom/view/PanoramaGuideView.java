package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * The panorama strip: the picture as it grows, a yellow arrow that shows which way to keep
 * going, a center line to stay level with, and a short instruction.
 */
public final class PanoramaGuideView extends View {
    public static final int STRIP_WIDTH = 480;
    public static final int STRIP_HEIGHT = 72;

    private static final String IDLE_HINT = "Tekan shutter, lalu geser pelan ke kanan atau kiri";

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Bitmap strip = Bitmap.createBitmap(STRIP_WIDTH, STRIP_HEIGHT, Bitmap.Config.ARGB_8888);
    private final RectF box = new RectF();
    private final Path head = new Path();

    private String hint = IDLE_HINT;
    private boolean sweeping = false;
    private float progress = 0f;
    private int direction = 0;

    public PanoramaGuideView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        fill.setColor(0x8014141A);
        rim.setColor(0x55FFFFFF);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(d);
        line.setColor(0xAAFFD60A);
        line.setStrokeWidth(1.5f * d);
        arrow.setColor(0xFFFFD60A);
        text.setColor(0xF2FFFFFF);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(12.5f * d);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        text.setShadowLayer(3f * d, 0f, d, 0xCC000000);
    }

    public void reset() {
        strip.eraseColor(0);
        hint = IDLE_HINT;
        sweeping = false;
        progress = 0f;
        direction = 0;
        invalidate();
    }

    /**
     * @param pixels    {@code STRIP_WIDTH * STRIP_HEIGHT} picture of the whole canvas, or null
     * @param progress  filled share of the maximum width
     * @param direction +1 right, -1 left, 0 not yet known
     */
    public void show(int[] pixels, float progress, int direction, String hint) {
        if (pixels != null) strip.setPixels(pixels, 0, STRIP_WIDTH, 0, 0, STRIP_WIDTH, STRIP_HEIGHT);
        this.progress = progress;
        this.direction = direction;
        this.hint = hint;
        sweeping = true;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float margin = 16f * d;
        float stripW = getWidth() - 2f * margin;
        float stripH = stripW * STRIP_HEIGHT / STRIP_WIDTH;
        float top = (getHeight() - stripH) / 2f;
        box.set(margin, top, margin + stripW, top + stripH);
        canvas.drawRoundRect(box, 8f * d, 8f * d, fill);
        if (sweeping) canvas.drawBitmap(strip, (Rect) null, box, picture);
        canvas.drawRoundRect(box, 8f * d, 8f * d, rim);
        float middle = box.centerY();
        canvas.drawLine(box.left, middle, box.right, middle, line);

        // The arrow sits at the leading edge of what has been captured
        boolean left = direction < 0;
        float travelled = Math.max(0f, Math.min(1f, progress)) * stripW;
        float x = left ? box.right - travelled : box.left + travelled;
        x = Math.max(box.left + 12f * d, Math.min(box.right - 12f * d, x));
        float size = 11f * d;
        float tip = left ? -size : size;
        head.reset();
        head.moveTo(x + tip, middle);
        head.lineTo(x - tip * 0.4f, middle - size);
        head.lineTo(x - tip * 0.4f, middle + size);
        head.close();
        canvas.drawPath(head, arrow);

        canvas.drawText(hint, getWidth() / 2f, box.bottom + 22f * d, text);
    }
}
