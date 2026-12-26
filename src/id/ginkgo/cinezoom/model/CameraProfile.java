package id.ginkgo.cinezoom.model;

import android.util.Range;
import android.util.Size;

/** Capabilities of one camera, read once from its CameraCharacteristics. Immutable. */
public final class CameraProfile {
    public final String cameraId;
    public final int lensFacing;
    public final float focalLength;
    /** 35mm equivalent, 0 when unknown. */
    public final float equivalentFocalMm;
    public final float maxDigitalZoom;
    public final float minZoomRatio;
    public final float maxZoomRatio;
    /** False on HALs without CONTROL_ZOOM_RATIO, which zoom through the crop region. */
    public final boolean supportsZoomRatio;
    /** One ID backed by several physical lenses that the HAL switches between itself. */
    public final boolean logicalMultiCamera;
    /** Zoom of an optical telephoto inside a logical camera, 0 when none. */
    public final float logicalTeleZoom;
    public final int hardwareLevel;
    public final int sensorOrientation;

    public final boolean supportsHardwareEis;
    public final boolean supportsRaw;
    public final boolean supportsManualSensor;
    public final boolean supports4KVideo;
    public final boolean supports24Fps;
    public final boolean supports30Fps;
    public final boolean supports60Fps;
    public final Range<Integer> best60FpsRange;
    public final boolean highSpeed60Required;
    public final Size best60FpsSize;
    public final boolean supportsFlash;
    public final Range<Integer>[] aeFpsRanges;

    // Hardware High-Speed Slow-Motion capabilities (e.g. 720p@120fps / 1080p@120fps / 720p@240fps)
    public final boolean supportsConstrainedHighSpeed;
    public final Size bestSlowMoSize;
    public final Range<Integer> bestSlowMoFpsRange;
    public final int slowMoCaptureFps;

    public final Range<Integer> isoRange;
    public final Range<Long> exposureTimeRangeNs;
    public final Range<Integer> evRange;
    public final float evStep;
    public final float minFocusDistance;

    public final Size bestVideo1080p;
    /** Viewfinder stream with the shape of the photo, or null. */
    public final Size bestPhotoStream;
    public final Size bestVideo4K;
    public final Size bestPhoto12Mp;
    public final Size bestPhotoHighRes; // null if no >24MP size exposed
    public final Size bestRawSize;

    private CameraProfile(Builder b) {
        cameraId = b.cameraId;
        lensFacing = b.lensFacing;
        focalLength = b.focalLength;
        equivalentFocalMm = b.equivalentFocalMm;
        maxDigitalZoom = b.maxDigitalZoom;
        minZoomRatio = b.minZoomRatio;
        maxZoomRatio = b.maxZoomRatio;
        supportsZoomRatio = b.supportsZoomRatio;
        logicalMultiCamera = b.logicalMultiCamera;
        logicalTeleZoom = b.logicalTeleZoom;
        hardwareLevel = b.hardwareLevel;
        sensorOrientation = b.sensorOrientation;
        supportsHardwareEis = b.supportsHardwareEis;
        supportsRaw = b.supportsRaw;
        supportsManualSensor = b.supportsManualSensor;
        supports4KVideo = b.supports4KVideo;
        supports24Fps = b.supports24Fps;
        supports30Fps = b.supports30Fps;
        supports60Fps = b.supports60Fps;
        best60FpsRange = b.best60FpsRange;
        highSpeed60Required = b.highSpeed60Required;
        best60FpsSize = b.best60FpsSize;
        supportsFlash = b.supportsFlash;
        aeFpsRanges = b.aeFpsRanges;
        supportsConstrainedHighSpeed = b.supportsConstrainedHighSpeed;
        bestSlowMoSize = b.bestSlowMoSize;
        bestSlowMoFpsRange = b.bestSlowMoFpsRange;
        slowMoCaptureFps = b.slowMoCaptureFps;
        isoRange = b.isoRange;
        exposureTimeRangeNs = b.exposureTimeRangeNs;
        evRange = b.evRange;
        evStep = b.evStep;
        minFocusDistance = b.minFocusDistance;
        bestVideo1080p = b.bestVideo1080p;
        bestPhotoStream = b.bestPhotoStream;
        bestVideo4K = b.bestVideo4K;
        bestPhoto12Mp = b.bestPhoto12Mp;
        bestPhotoHighRes = b.bestPhotoHighRes;
        bestRawSize = b.bestRawSize;
    }

    public static final class Builder {
        public String cameraId;
        public int lensFacing;
        public float focalLength;
        public float equivalentFocalMm;
        public float maxDigitalZoom = 4.0f;
        public float minZoomRatio = 1.0f;
        public float maxZoomRatio = 4.0f;
        public boolean supportsZoomRatio;
        public boolean logicalMultiCamera;
        public float logicalTeleZoom;
        public int hardwareLevel;
        public int sensorOrientation = 90;
        public boolean supportsHardwareEis;
        public boolean supportsRaw;
        public boolean supportsManualSensor;
        public boolean supports4KVideo;
        public boolean supports24Fps;
        public boolean supports30Fps;
        public boolean supports60Fps;
        public Range<Integer> best60FpsRange;
        public boolean highSpeed60Required;
        public Size best60FpsSize;
        public boolean supportsFlash;
        public Range<Integer>[] aeFpsRanges;
        public boolean supportsConstrainedHighSpeed;
        public Size bestSlowMoSize;
        public Range<Integer> bestSlowMoFpsRange;
        public int slowMoCaptureFps = 30;
        public Range<Integer> isoRange;
        public Range<Long> exposureTimeRangeNs;
        public Range<Integer> evRange;
        public float evStep = 1.0f / 6.0f;
        public float minFocusDistance;
        public Size bestVideo1080p;
        public Size bestPhotoStream;
        public Size bestVideo4K;
        public Size bestPhoto12Mp;
        public Size bestPhotoHighRes;
        public Size bestRawSize;

        public CameraProfile build() {
            return new CameraProfile(this);
        }
    }

    public boolean supportsHighResPhoto() {
        return bestPhotoHighRes != null;
    }

    public boolean supportsRealHighFpsSlowMo() {
        return (supportsConstrainedHighSpeed && bestSlowMoSize != null && slowMoCaptureFps >= 60)
                || supports60Fps;
    }

    /** Rounded megapixels of a capture size, e.g. 4000x3000 -> 12. */
    public static int megapixels(Size size) {
        if (size == null) return 0;
        return Math.max(1, Math.round(size.getWidth() * (long) size.getHeight() / 1_000_000f));
    }

    public int photoMegapixels(boolean highRes) {
        return megapixels(highRes && bestPhotoHighRes != null ? bestPhotoHighRes : bestPhoto12Mp);
    }
}
