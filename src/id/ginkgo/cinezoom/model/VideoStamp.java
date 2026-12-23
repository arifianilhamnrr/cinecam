package id.ginkgo.cinezoom.model;

/** Watermark burnt into recorded videos. The ordinal is persisted; append new styles. */
public enum VideoStamp {
    OFF("Off"),
    /** "Shot on <phone>" in the lower left corner. */
    SHOT_ON("Shot On"),
    /** Bold name with an accent bar, in the manner of action cameras. */
    ACTION("Aksi"),
    /** Camera data along the bottom, like a cinema camera. */
    CINE("Cine");

    private final String label;

    VideoStamp(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static VideoStamp fromIndex(int index) {
        return index >= 0 && index < values().length ? values()[index] : OFF;
    }
}
