package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen review overlay for third-party IMAGE_CAPTURE / VIDEO_CAPTURE intents (WhatsApp,
 * Telegram, etc.), letting the user either Retake or Confirm sending the captured photo/video.
 */
public final class CaptureConfirmView extends FrameLayout {
    public interface Listener {
        void onRetake();
        void onConfirm();
    }

    private final ImageView previewImage;
    private final TextView subtitle;
    private final TextView retakeBtn;
    private final TextView confirmBtn;
    private Listener listener;

    public CaptureConfirmView(Context context) {
        super(context);
        setBackgroundColor(0xFF000000);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);

        float d = context.getResources().getDisplayMetrics().density;

        previewImage = new ImageView(context);
        previewImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        addView(previewImage, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout bottomBar = new LinearLayout(context);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setGravity(Gravity.CENTER_HORIZONTAL);
        int padH = Math.round(24 * d);
        int padTop = Math.round(24 * d);
        int padBot = Math.round(42 * d);
        bottomBar.setPadding(padH, padTop, padH, padBot);
        GradientDrawable grad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0xCC000000});
        bottomBar.setBackground(grad);

        subtitle = new TextView(context);
        subtitle.setTextColor(0xCCFFFFFF);
        subtitle.setTextSize(12.5f);
        subtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.bottomMargin = Math.round(14 * d);
        bottomBar.addView(subtitle, subLp);

        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);

        retakeBtn = makeButton(context, "Ulangi", false, d);
        retakeBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (listener != null) listener.onRetake();
        });
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, Math.round(48 * d), 1f);
        rLp.rightMargin = Math.round(12 * d);
        btnRow.addView(retakeBtn, rLp);

        confirmBtn = makeButton(context, "Pakai", true, d);
        confirmBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            if (listener != null) listener.onConfirm();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, Math.round(48 * d), 1f);
        btnRow.addView(confirmBtn, cLp);

        bottomBar.addView(btnRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LayoutParams barLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.BOTTOM;
        addView(bottomBar, barLp);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void show(Bitmap preview, String caption) {
        previewImage.setImageBitmap(preview);
        subtitle.setText(caption != null ? caption : "");
        confirmBtn.setEnabled(true);
        retakeBtn.setEnabled(true);
        confirmBtn.setText("Pakai");
        setVisibility(VISIBLE);
    }

    public void setSending() {
        confirmBtn.setEnabled(false);
        retakeBtn.setEnabled(false);
        confirmBtn.setText("Mengirim…");
    }

    public void hide() {
        setVisibility(GONE);
        previewImage.setImageBitmap(null);
    }

    public boolean isShowing() {
        return getVisibility() == VISIBLE;
    }

    private static TextView makeButton(Context ctx, String label, boolean primary, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setTextColor(primary ? 0xFF101014 : Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(24 * d);
        bg.setColor(primary ? 0xFFFFD60A : 0x44FFFFFF);
        bg.setStroke(Math.max(1, Math.round(d)), primary ? 0x00000000 : 0x66FFFFFF);
        tv.setBackground(bg);
        return tv;
    }
}
