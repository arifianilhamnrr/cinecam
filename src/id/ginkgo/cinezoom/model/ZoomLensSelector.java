package id.ginkgo.cinezoom.model;

/** Picks the physical camera for a zoom value, with hysteresis so it never flickers. */
public final class ZoomLensSelector {
    private ZoomLensSelector() {}

    /**
     * @param plan   current zoom range
     * @param active lens in use now
     * @param zoom   zoom currently displayed
     * @param target zoom the animation is heading to
     */
    public static LensRole select(ZoomPlan plan, LensRole active, float zoom, float target) {
        if (plan.teleZoom > 0f) {
            if (active == LensRole.TELEPHOTO) {
                if (zoom >= plan.teleZoom * 0.93f) return LensRole.TELEPHOTO;
            } else if (zoom >= plan.teleZoom && target >= plan.teleZoom) {
                return LensRole.TELEPHOTO;
            }
        }
        if (plan.ultrawideZoom <= 0f) return LensRole.MAIN;
        boolean wide;
        if (active == LensRole.ULTRAWIDE) {
            // Stay on ultrawide through 0.7x-0.9x and hand off to main at about 0.975x.
            wide = !(target >= 1.0f && zoom >= 0.975f) && zoom < 0.99f;
        } else {
            // Switch at about 0.95x, before the 1x frame would have to shrink.
            wide = (target < 0.95f && zoom <= 0.985f) || zoom < 0.94f;
        }
        return wide ? LensRole.ULTRAWIDE : LensRole.MAIN;
    }
}
