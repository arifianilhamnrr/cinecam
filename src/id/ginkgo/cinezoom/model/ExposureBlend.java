package id.ginkgo.cinezoom.model;

/**
 * How two exposures are combined, named as on mirrorless cameras. The viewfinder shader uses
 * the same formulas (see GlVideoEngine), so keep both in step. The ordinal is persisted.
 */
public enum ExposureBlend {
    /** Both pictures at half strength; overall brightness stays the same. */
    AVERAGE("Average"),
    /** Light adds up without clipping, so dark areas of one show the other. */
    ADDITIVE("Additive"),
    /** The brighter of the two wins in every spot. */
    BRIGHT("Bright"),
    /** The darker of the two wins in every spot. */
    DARK("Dark");

    private final String label;

    ExposureBlend(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static ExposureBlend fromIndex(int index) {
        return index >= 0 && index < values().length ? values()[index] : AVERAGE;
    }

    /** Combines two opaque ARGB pixels. */
    public int mix(int a, int b) {
        return 0xFF000000
                | channel((a >> 16) & 0xFF, (b >> 16) & 0xFF) << 16
                | channel((a >> 8) & 0xFF, (b >> 8) & 0xFF) << 8
                | channel(a & 0xFF, b & 0xFF);
    }

    private int channel(int a, int b) {
        switch (this) {
            case ADDITIVE: return 255 - (255 - a) * (255 - b) / 255;
            case BRIGHT: return Math.max(a, b);
            case DARK: return Math.min(a, b);
            default: return (a + b + 1) / 2;
        }
    }
}
