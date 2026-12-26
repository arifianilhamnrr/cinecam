package id.ginkgo.cinezoom.media.watermark;

import id.ginkgo.cinezoom.model.VideoStamp;
import id.ginkgo.cinezoom.model.WatermarkStyle;

/** Returns the renderer for a style. */
public final class Watermarks {
    private Watermarks() {}

    /** The renderer for a video watermark, or null when it is off. */
    public static WatermarkRenderer video(VideoStamp stamp) {
        switch (stamp) {
            case SHOT_ON: return new ShotOnStamp();
            case ACTION: return new ActionStamp();
            case CINE: return new CineStamp();
            default: return null;
        }
    }

    public static WatermarkRenderer of(WatermarkStyle style) {
        switch (style) {
            case MASTER: return new MasterFrame();
            case CINE: return new CineFrame();
            case GALLERY: return new GalleryFrame();
            case MINIMAL: return new MinimalStamp();
            default: return new GinkgoFrame();
        }
    }
}
