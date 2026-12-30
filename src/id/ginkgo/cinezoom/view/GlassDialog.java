package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The one dialog of the camera screen: a liquid glass card like the settings sheet. Get one from
 * {@link CameraScreenView#dialog}, fill it and call {@link #show()}.
 */
public final class GlassDialog extends FrameLayout {
    public enum Style { PRIMARY, PLAIN, DANGER }

    /** Where the dialog lives. */
    interface Host {
        void attach(GlassDialog dialog);
        void detach(GlassDialog dialog);
        void onMoved();
    }

    private final Host host;
    private final float tint;
    private final float density;
    private final LinearLayout card;
    private final LinearLayout content;
    private final LinearLayout wideButtons;
    private final LinearLayout smallButtons;
    private boolean closing = false;

    GlassDialog(Context context, String title, float tint, Host host) {
        super(context);
        this.host = host;
        this.tint = tint;
        this.density = getResources().getDisplayMetrics().density;
        setClickable(true);
        setOnClickListener(v -> dismiss());

        // Transparent on purpose: the GL engine draws the real glass behind this card
        card = column();
        card.setPadding(dp(16), dp(10), dp(16), dp(16));
        card.setClickable(true);

        View grabber = new View(context);
        GradientDrawable grab = new GradientDrawable();
        grab.setColor(0x5AFFFFFF);
        grab.setCornerRadius(dp(3));
        grabber.setBackground(grab);
        LinearLayout.LayoutParams grabLp = new LinearLayout.LayoutParams(dp(40), dp(4));
        grabLp.gravity = Gravity.CENTER_HORIZONTAL;
        grabLp.bottomMargin = dp(10);
        card.addView(grabber, grabLp);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text(title, 17f, Color.WHITE, true), new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView close = text("✕", 14f, Color.WHITE, true);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("Tutup");
        close.setBackground(LiquidGlassDrawable.pill(density, false, false, tint));
        close.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        closeLp.leftMargin = dp(10);
        header.addView(close, closeLp);
        card.addView(header);

        content = column();
        content.setPadding(dp(14), dp(8), dp(14), dp(8));
        ScrollView scroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int most = Math.round(GlassDialog.this.getHeight() * 0.5f);
                if (most <= 0) most = Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f);
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackground(LiquidGlassDrawable.sheetGroup(density, 18f, tint));
        scroll.addView(content);
        card.addView(scroll, below(12));

        wideButtons = column();
        card.addView(wideButtons);
        smallButtons = new LinearLayout(context);
        card.addView(smallButtons);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cardLp.leftMargin = cardLp.rightMargin = dp(12);
        cardLp.bottomMargin = dp(16);
        addView(card, cardLp);
        // The GL glass has to follow every change of the card
        card.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> host.onMoved());
    }

    /** A line with a name on the left and its value on the right. */
    public GlassDialog row(String name, String value) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        row.addView(text(name, 12.5f, 0xAAFFFFFF, false));
        TextView right = text(value, 13.5f, Color.WHITE, true);
        right.setGravity(Gravity.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(16);
        row.addView(right, lp);
        content.addView(row);
        View divider = new View(getContext());
        divider.setBackgroundColor(0x1EFFFFFF);
        content.addView(divider, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return this;
    }

    public GlassDialog message(String message) {
        TextView body = text(message, 13f, 0xE0FFFFFF, false);
        body.setLineSpacing(0f, 1.12f);
        body.setPadding(0, dp(7), 0, dp(7));
        content.addView(body);
        return this;
    }

    /** @param action runs after the dialog starts to close; null only closes it */
    public GlassDialog button(String label, Style style, Runnable action) {
        boolean small = style == Style.PLAIN;
        TextView button = text(label, 14f, style == Style.PRIMARY ? 0xFFFFD60A
                : style == Style.DANGER ? 0xFFFF453A : Color.WHITE, true);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setPadding(dp(6), dp(12), dp(6), dp(12));
        button.setBackground(LiquidGlassDrawable.pill(density, false, style == Style.PRIMARY, tint));
        button.setOnClickListener(v -> {
            if (closing) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            dismiss();
            if (action != null) action.run();
        });
        if (small) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            lp.topMargin = dp(10);
            if (smallButtons.getChildCount() > 0) lp.leftMargin = dp(10);
            smallButtons.addView(button, lp);
        } else {
            wideButtons.addView(button, below(wideButtons.getChildCount() == 0 ? 14 : 10));
        }
        return this;
    }

    public void show() {
        host.attach(this);
        WindowInsets insets = getRootWindowInsets();
        if (insets != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
            lp.bottomMargin = dp(16) + insets.getInsets(WindowInsets.Type.systemBars()).bottom;
        }
        setAlpha(0f);
        card.setTranslationY(dp(28));
        animate().alpha(1f).setDuration(190).start();
        card.animate().translationY(0f).setDuration(220)
                .setUpdateListener(a -> host.onMoved())
                .withEndAction(host::onMoved).start();
    }

    public void dismiss() {
        if (closing) return;
        closing = true;
        animate().alpha(0f).setDuration(150).withEndAction(() -> host.detach(this)).start();
        card.animate().translationY(dp(24)).setDuration(150).start();
    }

    View card() {
        return card;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout.LayoutParams below(int marginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(marginDp);
        return lp;
    }

    private TextView text(String value, float size, int color, boolean bold) {
        TextView tv = new TextView(getContext());
        tv.setText(value);
        tv.setTextSize(size);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        return tv;
    }

    private int dp(float v) {
        return Ui.dp(getContext(), v);
    }
}
