package id.ginkgo.cinezoom.segmentation;

/** A detected face, normalized to the image it was found in (center and size). */
public final class FaceBox {
    public final float x, y, width, height, score;

    public FaceBox(float x, float y, float width, float height, float score) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.score = score;
    }

    float overlap(FaceBox other) {
        float w = Math.min(x + width / 2, other.x + other.width / 2) - Math.max(x - width / 2, other.x - other.width / 2);
        float h = Math.min(y + height / 2, other.y + other.height / 2) - Math.max(y - height / 2, other.y - other.height / 2);
        if (w <= 0 || h <= 0) return 0f;
        float shared = w * h;
        return shared / (width * height + other.width * other.height - shared);
    }
}
