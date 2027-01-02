package id.ginkgo.cinezoom.view;

import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;

/** Text shown in the format pill and popovers. */
public final class Labels {
    private Labels() {}

    public static String aspect(int aspect) {
        if (aspect == AppSettings.ASPECT_16_9) return "16:9";
        if (aspect == AppSettings.ASPECT_1_1) return "1:1";
        return "4:3";
    }

    /**
     * @param captureFps sensor rate of the running session, or 0 before the camera started
     */
    public static String format(CameraState state, AppSettings settings, int captureFps) {
        CameraProfile profile = state.selectedProfile();
        String timer = settings.getPhotoTimerSeconds() > 0 ? (" · " + settings.getPhotoTimerSeconds() + "s") : "";
        String aspect = aspect(settings.getPhotoAspectRatio());
        switch (state.mode()) {
            case TIMELAPSE:
                return "LAPSE · " + settings.getTimeLapseSpeed() + "x";
            case SLOMO: {
                int fps = captureFps > 0 ? captureFps : (profile != null ? profile.slowMoCaptureFps : 30);
                if (fps < 60) return "SLO-MO · " + settings.getSlowMoFactor() + "x";
                String res = (profile != null && profile.bestSlowMoSize != null
                        && profile.bestSlowMoSize.getWidth() <= 1300) ? "720p" : "1080p";
                return "SLO-MO · " + res + " " + fps;
            }
            case MACRO: {
                String lens = state.usesMacroLens() ? profile.photoMegapixels(false) + "MP" : "2x";
                return "MACRO · " + lens + " · " + aspect + timer;
            }
            case DOUBLE_EXPOSURE:
                return "DOUBLE · " + settings.getExposureBlend().label() + timer;
            case PANORAMA:
                return "PANORAMA";
            case PORTRAIT:
                return "PORTRAIT · " + aspect + timer;
            case PHOTO: {
                int mp = profile != null ? profile.photoMegapixels(settings.isHighRes48MpEnabled()) : 12;
                String raw = settings.isRawPhotoEnabled() ? " · RAW" : "";
                return mp + "MP · " + aspect + raw + timer;
            }
            default: {
                String res = state.isEffective4K() ? "4K" : "1080p";
                String text = res + " · " + state.effectiveVideoFps();
                if (state.isDualCamActive()) return "DUAL · " + text;
                return state.isBokehMode() ? "CINE · " + text : text;
            }
        }
    }
}
