package id.ginkgo.cinezoom.model;

/** What a physical camera is used for. */
public enum LensRole {
    MAIN("Utama"),
    ULTRAWIDE("Ultrawide"),
    TELEPHOTO("Tele"),
    MACRO("Macro"),
    FRONT("Depan"),
    /** Depth sensors, duplicates and other cameras the app does not shoot with. */
    AUXILIARY("Tambahan");

    private final String label;

    LensRole(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
