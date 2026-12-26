package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small styling helpers shared by the camera screen views. */
final class Ui {
    private Ui() {}

    static int dp(Context context, float v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    static TextView chip(Context context, String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(10.5f);
        tv.setSingleLine(true);
        tv.setTextColor(Color.WHITE);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(context, 4), dp(context, 8), dp(context, 4), dp(context, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(context, 34), 1f);
        lp.setMargins(dp(context, 2.5f), 0, dp(context, 2.5f), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    static void styleChip(TextView tv, boolean active, float glassTint) {
        float density = tv.getResources().getDisplayMetrics().density;
        tv.setTextColor(active ? 0xFFFFD60A : 0xDDFFFFFF);
        tv.setBackground(LiquidGlassDrawable.pill(density, active, active, glassTint));
    }
}
