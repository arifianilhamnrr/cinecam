package id.ginkgo.cinezoom.model;

/**
 * Plain description of one camera, free of Android types so that classification can be
 * unit tested on a desktop JVM.
 */
public final class LensSpec {
    public final String id;
    public final boolean front;
    public final float focalLengthMm;
    public final float sensorWidthMm;
    public final float sensorHeightMm;
    public final float megapixels;
    public final float minFocusDiopters;
    /** False for depth / monochrome helpers that cannot drive a normal preview. */
    public final boolean backwardCompatible;

    public LensSpec(String id, boolean front, float focalLengthMm, float sensorWidthMm,
                    float sensorHeightMm, float megapixels, float minFocusDiopters,
                    boolean backwardCompatible) {
        this.id = id;
        this.front = front;
        this.focalLengthMm = focalLengthMm;
        this.sensorWidthMm = sensorWidthMm;
        this.sensorHeightMm = sensorHeightMm;
        this.megapixels = megapixels;
        this.minFocusDiopters = minFocusDiopters;
        this.backwardCompatible = backwardCompatible;
    }

    /**
     * 35mm-equivalent focal length, which is comparable across sensor sizes.
     * Returns 0 when the camera does not report enough to compute it.
     */
    public float equivalentFocalMm() {
        double diagonal = Math.hypot(sensorWidthMm, sensorHeightMm);
        if (diagonal <= 0.1 || focalLengthMm <= 0f) return 0f;
        return (float) (focalLengthMm * 43.27 / diagonal);
    }
}
