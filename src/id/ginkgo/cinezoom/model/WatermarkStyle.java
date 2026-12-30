package id.ginkgo.cinezoom.model;

/** Frame designs for photos. The ordinal is persisted, so append new styles at the end. */
public enum WatermarkStyle {
    /** The original white Ginkgo Optics frame. */
    GINKGO("Ginkgo"),
    /** Centered serif signature on a white mat, in the manner of medium-format phone frames. */
    MASTER("Master"),
    /** Black bar with spaced exposure data and an orange accent, like a cinema camera. */
    CINE("Cine"),
    /** White border all around with a caption underneath. */
    GALLERY("Galeri"),
    /** Text laid over the bottom-left corner, no frame. */
    MINIMAL("Minimal");

    private final String label;

    WatermarkStyle(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static WatermarkStyle fromIndex(int index) {
        return index >= 0 && index < values().length ? values()[index] : GINKGO;
    }
}
