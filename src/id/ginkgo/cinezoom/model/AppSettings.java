package id.ginkgo.cinezoom.model;

import android.content.Context;
import android.content.SharedPreferences;

import id.ginkgo.cinezoom.lut.LutManager;

public class AppSettings implements VideoPreferences {
    private static final String PREF_NAME = "cinezoom_prefs";

    public static final int RES_1080P = 0;
    public static final int RES_4K = 1;

    public static final int FPS_24 = 24;
    public static final int FPS_30 = 30;
    public static final int FPS_60 = 60;

    public static final int STAB_OFF = 0;
    public static final int STAB_HW_EIS = 1;
    public static final int STAB_GYRO_EIS = 2;

    public static final int ZOOM_SPEED_NORMAL = 0;
    public static final int ZOOM_SPEED_CINEMATIC = 1;

    public static final int CODEC_H264 = 0;
    public static final int CODEC_HEVC = 1;

    public static final int FLASH_OFF = 0;
    public static final int FLASH_ON = 1;
    public static final int FLASH_AUTO = 2;

    public static final int LEICA_OFF = 0;
    public static final int LEICA_VIBRANT = 1;
    public static final int LEICA_AUTHENTIC = 2;
    public static final int LEICA_BW_NAT = 3;
    public static final int LEICA_BW_HC = 4;

    public static final int ASPECT_4_3 = 0;
    public static final int ASPECT_16_9 = 1;
    public static final int ASPECT_1_1 = 2;

    public static final int DUAL_CAM_PIP = 0;
    public static final int DUAL_CAM_SPLIT = 1;

    private final SharedPreferences prefs;

    public AppSettings(Context ctx) {
        this.prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public int getVideoResolution() {
        return prefs.getInt("video_res", RES_1080P);
    }

    public void setVideoResolution(int res) {
        prefs.edit().putInt("video_res", res).apply();
    }

    public int getVideoFps() {
        return prefs.getInt("video_fps", FPS_30);
    }

    public void setVideoFps(int fps) {
        prefs.edit().putInt("video_fps", fps).apply();
    }

    public int getStabilizationMode() {
        return prefs.getInt("stab_mode", STAB_GYRO_EIS);
    }

    public void setStabilizationMode(int mode) {
        prefs.edit().putInt("stab_mode", mode).apply();
    }

    public int getZoomSpeed() {
        return prefs.getInt("zoom_speed", ZOOM_SPEED_NORMAL);
    }

    public void setZoomSpeed(int speed) {
        prefs.edit().putInt("zoom_speed", speed).apply();
    }

    public boolean isAutoSwitchLensWhileRecording() {
        return prefs.getBoolean("auto_switch_lens", true);
    }

    public void setAutoSwitchLensWhileRecording(boolean enabled) {
        prefs.edit().putBoolean("auto_switch_lens", enabled).apply();
    }

    public int getVideoCodec() {
        return prefs.getInt("video_codec", CODEC_H264);
    }

    public void setVideoCodec(int codec) {
        prefs.edit().putInt("video_codec", codec).apply();
    }

    public boolean isGridEnabled() {
        return prefs.getBoolean("grid_enabled", true);
    }

    public void setGridEnabled(boolean enabled) {
        prefs.edit().putBoolean("grid_enabled", enabled).apply();
    }

    public boolean isRawPhotoEnabled() {
        return prefs.getBoolean("raw_photo", false);
    }

    public void setRawPhotoEnabled(boolean enabled) {
        prefs.edit().putBoolean("raw_photo", enabled).apply();
    }

    public boolean isHighRes48MpEnabled() {
        return prefs.getBoolean("high_res_48mp", false);
    }

    public void setHighRes48MpEnabled(boolean enabled) {
        prefs.edit().putBoolean("high_res_48mp", enabled).apply();
    }

    public boolean isFocusPeakingEnabled() {
        return prefs.getBoolean("focus_peaking", true);
    }

    public void setFocusPeakingEnabled(boolean enabled) {
        prefs.edit().putBoolean("focus_peaking", enabled).apply();
    }

    public int getFlashMode() {
        return prefs.getInt("flash_mode", FLASH_OFF);
    }

    public void setFlashMode(int mode) {
        prefs.edit().putInt("flash_mode", mode).apply();
    }

    public boolean isLevelerEnabled() {
        return prefs.getBoolean("leveler_enabled", true);
    }

    public void setLevelerEnabled(boolean enabled) {
        prefs.edit().putBoolean("leveler_enabled", enabled).apply();
    }

    /** Cinematic Mode simulated aperture f-stop (1.4f = strongest blur, 8.0f = lightest blur) */
    public float getCinematicFStop() {
        return prefs.getFloat("cine_fstop", 2.0f);
    }

    public void setCinematicFStop(float fStop) {
        prefs.edit().putFloat("cine_fstop", fStop).apply();
    }

    public int getLeicaFilter() {
        return prefs.getInt("leica_filter", LEICA_OFF);
    }

    public void setLeicaFilter(int filter) {
        prefs.edit().putInt("leica_filter", filter).apply();
    }

    public boolean isLeicaWatermarkEnabled() {
        return prefs.getBoolean("leica_watermark", true);
    }

    public void setLeicaWatermarkEnabled(boolean enabled) {
        prefs.edit().putBoolean("leica_watermark", enabled).apply();
    }

    public WatermarkStyle getWatermarkStyle() {
        return WatermarkStyle.fromIndex(prefs.getInt("watermark_style", 0));
    }

    public void setWatermarkStyle(WatermarkStyle style) {
        prefs.edit().putInt("watermark_style", style.ordinal()).apply();
    }

    public ExposureBlend getExposureBlend() {
        return ExposureBlend.fromIndex(prefs.getInt("exposure_blend", 0));
    }

    public void setExposureBlend(int index) {
        prefs.edit().putInt("exposure_blend", index).apply();
    }

    public VideoStamp getVideoStamp() {
        return VideoStamp.fromIndex(prefs.getInt("video_stamp", 0));
    }

    public void setVideoStamp(VideoStamp stamp) {
        prefs.edit().putInt("video_stamp", stamp.ordinal()).apply();
    }

    /** Reprocess bokeh after the shot, at higher quality than the live preview. */
    public boolean isCodeScanEnabled() {
        return prefs.getBoolean("code_scan", true);
    }

    public void setCodeScanEnabled(boolean enabled) {
        prefs.edit().putBoolean("code_scan", enabled).apply();
    }

    public boolean isMultiFrameEnabled() {
        return prefs.getBoolean("multi_frame", true);
    }

    public void setMultiFrameEnabled(boolean enabled) {
        prefs.edit().putBoolean("multi_frame", enabled).apply();
    }

    public boolean isFinishingEnabled() {
        return prefs.getBoolean("finishing", false);
    }

    public void setFinishingEnabled(boolean enabled) {
        prefs.edit().putBoolean("finishing", enabled).apply();
    }

    /** True when LUT slot 1 or 2 changes the picture. */
    public boolean isLutSlotActive(int slot) {
        String id = slot == 1 ? getLut1Id() : getLut2Id();
        int intensity = slot == 1 ? getLut1Intensity() : getLut2Intensity();
        return !LutManager.ID_OFF.equals(id) && intensity > 0;
    }

    public boolean isAnyLutActive() {
        return isLutSlotActive(1) || isLutSlotActive(2);
    }

    /** iOS 27 Liquid Glass transparency slider: 0.0f = Ultraclear, 0.5f = Default, 1.0f = Tinted */
    public float getLiquidGlassTint() {
        return prefs.getFloat("liquid_glass_tint", 0.50f);
    }

    public void setLiquidGlassTint(float level) {
        float clamped = Math.max(0f, Math.min(1f, level));
        prefs.edit().putFloat("liquid_glass_tint", clamped).apply();
    }

    /** Slow-Motion slowdown factor: 2 (2x slow) or 4 (4x slow) */
    public int getSlowMoFactor() {
        return prefs.getInt("slomo_factor", 2);
    }

    public void setSlowMoFactor(int factor) {
        prefs.edit().putInt("slomo_factor", factor).apply();
    }

    /** Time-Lapse speedup multiplier: 5x, 15x, or 30x */
    public int getTimeLapseSpeed() {
        return prefs.getInt("timelapse_speed", 15);
    }

    public void setTimeLapseSpeed(int speed) {
        prefs.edit().putInt("timelapse_speed", speed).apply();
    }

    /** Photo capture countdown timer in seconds: 0 (Off), 3, 5, or 10 */
    public int getPhotoTimerSeconds() {
        return prefs.getInt("photo_timer_sec", 0);
    }

    public void setPhotoTimerSeconds(int sec) {
        prefs.edit().putInt("photo_timer_sec", sec).apply();
    }

    /** Capture photo / toggle recording with hardware Volume Up/Down keys */
    public boolean isVolumeShutterEnabled() {
        return prefs.getBoolean("volume_shutter", true);
    }

    public void setVolumeShutterEnabled(boolean enabled) {
        prefs.edit().putBoolean("volume_shutter", enabled).apply();
    }

    /** Photo/Portrait aspect ratio: ASPECT_4_3 (0), ASPECT_16_9 (1), or ASPECT_1_1 (2) */
    public int getPhotoAspectRatio() {
        return prefs.getInt("photo_aspect_ratio", ASPECT_4_3);
    }

    public void setPhotoAspectRatio(int aspect) {
        prefs.edit().putInt("photo_aspect_ratio", aspect).apply();
    }

    /** Primary 3D LUT slot ID ("off", "builtin:...", or "custom:file.cube") */
    public String getLut1Id() {
        return prefs.getString("lut1_id", "off");
    }

    public void setLut1Id(String id) {
        prefs.edit().putString("lut1_id", id != null ? id : "off").apply();
    }

    /** Primary 3D LUT intensity [0..100] */
    public int getLut1Intensity() {
        return prefs.getInt("lut1_intensity", 100);
    }

    public void setLut1Intensity(int pct) {
        prefs.edit().putInt("lut1_intensity", Math.max(0, Math.min(100, pct))).apply();
    }

    /** Secondary stacked 3D LUT slot ID for LUT + LUT ("off", "builtin:...", or "custom:file.cube") */
    public String getLut2Id() {
        return prefs.getString("lut2_id", "off");
    }

    public void setLut2Id(String id) {
        prefs.edit().putString("lut2_id", id != null ? id : "off").apply();
    }

    /** Secondary stacked 3D LUT intensity [0..100] */
    public int getLut2Intensity() {
        return prefs.getInt("lut2_intensity", 65);
    }

    public void setLut2Intensity(int pct) {
        prefs.edit().putInt("lut2_intensity", Math.max(0, Math.min(100, pct))).apply();
    }

    /** Apple iPhone-style Live Photo (Android Motion Photo) capture in Photo/Portrait/Macro modes */
    public boolean isMirrorFrontPhotoEnabled() {
        return prefs.getBoolean("mirror_front_photo", false);
    }

    public void setMirrorFrontPhotoEnabled(boolean enabled) {
        prefs.edit().putBoolean("mirror_front_photo", enabled).apply();
    }

    public boolean isRememberLastModeEnabled() {
        return prefs.getBoolean("remember_last_mode", true);
    }

    public void setRememberLastModeEnabled(boolean enabled) {
        prefs.edit().putBoolean("remember_last_mode", enabled).apply();
    }

    public int getLastCameraMode() {
        return prefs.getInt("last_camera_mode", 3);
    }

    public void setLastCameraMode(int mode) {
        prefs.edit().putInt("last_camera_mode", mode).apply();
    }

    public boolean isLivePhotoEnabled() {
        return prefs.getBoolean("live_photo_enabled", false);
    }

    public void setLivePhotoEnabled(boolean enabled) {
        prefs.edit().putBoolean("live_photo_enabled", enabled).apply();
    }

    /** Keep Main + Ultrawide streaming concurrently for zero-delay 0.6x <-> 1x switch (auto-fallback if HAL rejects). */
    public boolean isDualLensSmoothEnabled() {
        return prefs.getBoolean("dual_lens_smooth", true);
    }

    public void setDualLensSmoothEnabled(boolean enabled) {
        prefs.edit().putBoolean("dual_lens_smooth", enabled).apply();
    }

    /** Allow flipping Rear <-> Front during Video recording inside one continuous MP4 file. */
    public boolean isFlipCameraWhileRecordingEnabled() {
        return prefs.getBoolean("flip_while_recording", true);
    }

    public void setFlipCameraWhileRecordingEnabled(boolean enabled) {
        prefs.edit().putBoolean("flip_while_recording", enabled).apply();
    }

    /** Simultaneous Rear + Front camera recording in Video mode only (never enabled in Photo modes). */
    @Override
    public boolean isDualCamEnabled() {
        return prefs.getBoolean("dual_cam_video", false);
    }

    public void setDualCamEnabled(boolean enabled) {
        prefs.edit().putBoolean("dual_cam_video", enabled).apply();
    }

    /** Dual Cam composition layout: DUAL_CAM_PIP (0 = Bubble) or DUAL_CAM_SPLIT (1 = Top/Bottom). */
    public int getDualCamLayout() {
        return prefs.getInt("dual_cam_layout", DUAL_CAM_PIP);
    }

    public void setDualCamLayout(int layout) {
        prefs.edit().putInt("dual_cam_layout", layout == DUAL_CAM_SPLIT ? DUAL_CAM_SPLIT : DUAL_CAM_PIP).apply();
    }

    /** Highlight-protected Auto-EV + filmic shadow lift + bidirectional 0.6x <-> 1x WB/brightness match. */
    public boolean isHdrBalanceEnabled() {
        return prefs.getBoolean("hdr_balance", true);
    }

    public void setHdrBalanceEnabled(boolean enabled) {
        prefs.edit().putBoolean("hdr_balance", enabled).apply();
    }
}
