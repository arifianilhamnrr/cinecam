package id.ginkgo.cinezoom.model;

/** The person or object that bokeh keeps sharp, in normalized preview coordinates. */
public final class SubjectState {
    private float x = 0.5f;
    private float y = 0.45f;
    private float width = 0.28f;
    private float height = 0.24f;
    private boolean face;
    private boolean manual;
    private boolean visible;

    public float x() { return x; }
    public float y() { return y; }
    public float width() { return width; }
    public float height() { return height; }
    public boolean isFace() { return face; }
    public boolean isManual() { return manual; }
    public boolean hasSubject() { return face || manual || visible; }
    /** Set by segmentation, which also finds people facing away. */
    public void setVisible(boolean visible) { this.visible = visible; }

    /** Automatic face tracking; ignored while the user has tapped a subject. */
    public boolean updateFace(boolean found, float nx, float ny, float nw, float nh) {
        if (manual) return false;
        face = found;
        if (found) {
            x = nx;
            y = ny;
            width = nw;
            height = nh;
        }
        return true;
    }

    public void selectByTap(float nx, float ny) {
        manual = true;
        face = false;
        x = nx;
        y = ny;
        width = 0.28f;
        height = 0.24f;
    }

    public void releaseTap() {
        manual = false;
    }

    public void reset() {
        visible = false;
        manual = false;
        face = false;
    }
}
