package id.ginkgo.cinezoom.model;

/**
 * Converts between the upright portrait preview and the camera sensor, both normalized
 * to [0,1] with a top-left origin. {@code mirrored} is set when the preview is flipped
 * horizontally, as the front camera usually is.
 */
public final class CoordinateMapper {
    private CoordinateMapper() {}

    public static float[] previewToSensor(float x, float y, int sensorOrientation, boolean mirrored) {
        float nx = mirrored ? 1f - x : x;
        switch (normalize(sensorOrientation)) {
            case 90: return new float[]{y, 1f - nx};
            case 180: return new float[]{1f - nx, 1f - y};
            case 270: return new float[]{1f - y, nx};
            default: return new float[]{nx, y};
        }
    }

    public static float[] sensorToPreview(float sx, float sy, int sensorOrientation, boolean mirrored) {
        float nx;
        float ny;
        switch (normalize(sensorOrientation)) {
            case 90: nx = 1f - sy; ny = sx; break;
            case 180: nx = 1f - sx; ny = 1f - sy; break;
            case 270: nx = sy; ny = 1f - sx; break;
            default: nx = sx; ny = sy; break;
        }
        return new float[]{mirrored ? 1f - nx : nx, ny};
    }

    /** True when the sensor's width runs along the preview's height. */
    public static boolean swapsAxes(int sensorOrientation) {
        int o = normalize(sensorOrientation);
        return o == 90 || o == 270;
    }

    /**
     * A point in a center crop, expressed in the full image. Both images are upright; the
     * aspects are width / height.
     */
    public static float[] cropToFull(float x, float y, float cropAspect, float fullAspect) {
        float sx = Math.min(1f, cropAspect / fullAspect);
        float sy = Math.min(1f, fullAspect / cropAspect);
        return new float[]{0.5f + (x - 0.5f) * sx, 0.5f + (y - 0.5f) * sy};
    }

    /** Inverse of {@link #cropToFull}. */
    public static float[] fullToCrop(float x, float y, float cropAspect, float fullAspect) {
        float sx = Math.min(1f, cropAspect / fullAspect);
        float sy = Math.min(1f, fullAspect / cropAspect);
        return new float[]{0.5f + (x - 0.5f) / sx, 0.5f + (y - 0.5f) / sy};
    }

    private static int normalize(int degrees) {
        return ((degrees % 360) + 360) % 360;
    }
}
