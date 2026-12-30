package id.ginkgo.cinezoom.view;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;

/** Resolution, frame rate, stabilization and zoom speed chips under the format pill. */
public final class QuickSettingsPopover extends LinearLayout {
    private final TextView res1080, res4K, fps24, fps30, fps60;
    private final TextView stabOff, stabGyro, stabEis, speedNorm, speedCine;

    public QuickSettingsPopover(Context context, ScreenActions actions) {
        super(context);
        setOrientation(LinearLayout.VERTICAL);
        setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10));
        setBackgroundColor(Color.TRANSPARENT);

        LinearLayout row1 = new LinearLayout(context);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        res1080 = Ui.chip(context, "1080p");
        res4K = Ui.chip(context, "4K");
        fps24 = Ui.chip(context, "24 fps");
        fps30 = Ui.chip(context, "30 fps");
        fps60 = Ui.chip(context, "60 fps");
        row1.addView(res1080);
        row1.addView(res4K);
        row1.addView(fps24);
        row1.addView(fps30);
        row1.addView(fps60);
        addView(row1);

        LinearLayout row2 = new LinearLayout(context);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = Ui.dp(context, 8);
        row2.setLayoutParams(r2Lp);

        stabOff = Ui.chip(context, "Stab Off");
        stabGyro = Ui.chip(context, "Gyro EIS");
        stabEis = Ui.chip(context, "HW EIS");
        speedNorm = Ui.chip(context, "Zoom Norm");
        speedCine = Ui.chip(context, "Zoom Cine");
        row2.addView(stabOff);
        row2.addView(stabGyro);
        row2.addView(stabEis);
        row2.addView(speedNorm);
        row2.addView(speedCine);
        addView(row2);

        res1080.setOnClickListener(v -> actions.onResolutionSelected(AppSettings.RES_1080P));
        res4K.setOnClickListener(v -> actions.onResolutionSelected(AppSettings.RES_4K));
        fps24.setOnClickListener(v -> actions.onFpsSelected(AppSettings.FPS_24));
        fps30.setOnClickListener(v -> actions.onFpsSelected(AppSettings.FPS_30));
        fps60.setOnClickListener(v -> actions.onFpsSelected(AppSettings.FPS_60));
        stabOff.setOnClickListener(v -> actions.onStabilizationSelected(AppSettings.STAB_OFF));
        stabGyro.setOnClickListener(v -> actions.onStabilizationSelected(AppSettings.STAB_GYRO_EIS));
        stabEis.setOnClickListener(v -> actions.onStabilizationSelected(AppSettings.STAB_HW_EIS));
        speedNorm.setOnClickListener(v -> actions.onZoomSpeedSelected(AppSettings.ZOOM_SPEED_NORMAL));
        speedCine.setOnClickListener(v -> actions.onZoomSpeedSelected(AppSettings.ZOOM_SPEED_CINEMATIC));
    }

    public void render(CameraState state, AppSettings settings) {
        float tint = settings.getLiquidGlassTint();
        boolean eff4K = state.isEffective4K();
        int effFps = state.effectiveVideoFps();

        res4K.setVisibility(state.supports4K() ? View.VISIBLE : View.GONE);
        fps60.setVisibility(state.supports60Fps() ? View.VISIBLE : View.GONE);

        Ui.styleChip(res1080, !eff4K, tint);
        Ui.styleChip(res4K, eff4K, tint);
        Ui.styleChip(fps24, effFps == AppSettings.FPS_24, tint);
        Ui.styleChip(fps30, effFps == AppSettings.FPS_30, tint);
        Ui.styleChip(fps60, effFps == AppSettings.FPS_60, tint);
        Ui.styleChip(stabOff, settings.getStabilizationMode() == AppSettings.STAB_OFF, tint);
        Ui.styleChip(stabGyro, settings.getStabilizationMode() == AppSettings.STAB_GYRO_EIS, tint);
        Ui.styleChip(stabEis, settings.getStabilizationMode() == AppSettings.STAB_HW_EIS, tint);
        Ui.styleChip(speedNorm, settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_NORMAL, tint);
        Ui.styleChip(speedCine, settings.getZoomSpeed() == AppSettings.ZOOM_SPEED_CINEMATIC, tint);
    }
}
