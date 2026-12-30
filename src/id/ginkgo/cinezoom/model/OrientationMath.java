package id.ginkgo.cinezoom.model;

/** Rotation arithmetic for saved photos. */
public final class OrientationMath {
    private OrientationMath() {}

    /** Value for CaptureRequest.JPEG_ORIENTATION. */
    public static int jpegOrientation(int sensorOrientation, int deviceRotation, boolean front,
                                      DeviceQuirks quirks) {
        int rotation = (front && !quirks.frontJpegAddsRotation) ? -deviceRotation : deviceRotation;
        return (sensorOrientation + rotation + 360) % 360;
    }

    /** Whether post-processing has to flip a front JPEG to get the user's chosen mirroring. */
    public static boolean needsMirrorFlip(boolean mirrorWanted, DeviceQuirks quirks) {
        return mirrorWanted != quirks.halMirrorsFrontJpeg;
    }
}
