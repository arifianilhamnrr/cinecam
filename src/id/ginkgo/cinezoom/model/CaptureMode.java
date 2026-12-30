package id.ginkgo.cinezoom.model;

/**
 * Shooting modes in the order they appear on the mode rail. The ordinal is what gets
 * persisted in {@link AppSettings}, so new modes must be appended, not inserted.
 */
public enum CaptureMode {
    TIMELAPSE("TIME-LAPSE"),
    SLOMO("SLO-MO"),
    CINEMATIC("CINEMATIC"),
    VIDEO("VIDEO"),
    PHOTO("PHOTO"),
    PORTRAIT("PORTRAIT"),
    MACRO("MACRO"),
    PANORAMA("PANO"),
    DOUBLE_EXPOSURE("DOUBLE");

    private final String label;

    CaptureMode(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Modes where the shutter takes a still photo. */
    public boolean isStill() {
        return this == PHOTO || this == PORTRAIT || this == MACRO || this == DOUBLE_EXPOSURE;
    }

    /** Still modes that can also record a Live Photo clip. */
    public boolean allowsLivePhoto() {
        return isStill() && this != DOUBLE_EXPOSURE;
    }

    /** Modes that blur the background behind a subject. */
    public boolean usesBokeh() {
        return this == CINEMATIC || this == PORTRAIT;
    }

    public static boolean isValidIndex(int index) {
        return index >= 0 && index < values().length;
    }

    public static CaptureMode fromIndex(int index) {
        return isValidIndex(index) ? values()[index] : VIDEO;
    }
}
