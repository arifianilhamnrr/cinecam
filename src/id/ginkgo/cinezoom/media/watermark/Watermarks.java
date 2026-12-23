package id.ginkgo.cinezoom.media.watermark;

import id.ginkgo.cinezoom.model.WatermarkStyle;

/** Returns the renderer for a style. */
public final class Watermarks {
    private Watermarks() {}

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
