package id.ginkgo.cinezoom.model;

/**
 * Computes the exact preview rectangle (in pixels inside the full-screen viewfinder) so that
 * 16:9 video/photo, 4:3 photo, and 1:1 photo show a true WYSIWYG frame without cropping the
 * left/right edges on tall 19.5:9 / 20:9 displays.
 */
public final class PreviewFrame {
    private PreviewFrame() {}

    /**
     * @param screenW         full viewfinder width in pixels
     * @param screenH         full viewfinder height in pixels
     * @param framed          false for full-screen modes (e.g. Panorama)
     * @param aspectMode      AppSettings.ASPECT_4_3, ASPECT_16_9, or ASPECT_1_1
     * @param safeTopPx       measured bottom edge of the top bar (0 if unknown)
     * @param safeBotPx       measured top edge of the zoom pill / shutter (0 if unknown)
     * @param density         display density (px per dp)
     * @return float[4] = {left, top, right, bottom}
     */
    public static float[] compute(int screenW, int screenH, boolean framed, int aspectMode,
                                  float safeTopPx, float safeBotPx, float density) {
        if (screenW <= 0 || screenH <= 0) return new float[]{0f, 0f, 0f, 0f};
        if (!framed) return new float[]{0f, 0f, screenW, screenH};

        float dp = Math.max(1f, density);
        float desiredH;
        if (aspectMode == AppSettings.ASPECT_1_1) {
            desiredH = screenW;
        } else if (aspectMode == AppSettings.ASPECT_4_3) {
            desiredH = screenW * 4f / 3f;
        } else {
            // 9:16 portrait preview for 16:9 video & 16:9 photo
            desiredH = screenW * 16f / 9f;
        }

        if (desiredH >= screenH - 4f * dp) {
            return new float[]{0f, 0f, screenW, screenH};
        }

        float top;
        float bot;
        if (aspectMode == AppSettings.ASPECT_16_9) {
            // Center 16:9 cleanly vertically so top/bottom letterbox bars sit symmetrically
            // behind the top bar and mode switcher (matching 16:9 gallery playback).
            top = (screenH - desiredH) * 0.5f;
            bot = top + desiredH;
        } else {
            // 4:3 and 1:1 stay strictly clear of the top bar and the zoom pill below.
            float topLimit = (safeTopPx > 0f) ? (safeTopPx + 4f * dp) : (78f * dp);
            float botLimit = (safeBotPx > 100f * dp) ? (safeBotPx - 8f * dp) : (screenH - 224f * dp);
            float availH = botLimit - topLimit;
            if (availH >= desiredH) {
                top = topLimit + (availH - desiredH) * 0.5f;
                bot = top + desiredH;
            } else {
                bot = Math.min(screenH, botLimit);
                top = Math.max(0f, bot - desiredH);
            }
        }
        return new float[]{0f, top, screenW, bot};
    }
}
