package id.ginkgo.cinezoom.model;

import android.util.Range;
import android.util.Size;

public class CameraProfile {
    public final String cameraId;
    public final int lensFacing;
    public final float focalLength;
    public final float maxDigitalZoom;
    public final float minZoomRatio;
    public final float maxZoomRatio;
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
    public final Size bestVideo4K;
    public final Size bestPhoto12Mp;
    public final Size bestPhotoHighRes; // null if no >24MP size exposed
    public final Size bestRawSize;

    public CameraProfile(
            String cameraId,
            int lensFacing,
            float focalLength,
            float maxDigitalZoom,
            float minZoomRatio,
            float maxZoomRatio,
            int hardwareLevel,
            int sensorOrientation,
            boolean supportsHardwareEis,
            boolean supportsRaw,
            boolean supportsManualSensor,
            boolean supports4KVideo,
            boolean supports24Fps,
            boolean supports30Fps,
            boolean supports60Fps,
            Range<Integer> best60FpsRange,
            boolean highSpeed60Required,
            Size best60FpsSize,
            boolean supportsFlash,
            boolean supportsConstrainedHighSpeed,
            Size bestSlowMoSize,
            Range<Integer> bestSlowMoFpsRange,
            int slowMoCaptureFps,
            Range<Integer> isoRange,
            Range<Long> exposureTimeRangeNs,
            Range<Integer> evRange,
            float evStep,
            float minFocusDistance,
            Size bestVideo1080p,
            Size bestVideo4K,
            Size bestPhoto12Mp,
            Size bestPhotoHighRes,
            Size bestRawSize) {
        this.cameraId = cameraId;
        this.lensFacing = lensFacing;
        this.focalLength = focalLength;
        this.maxDigitalZoom = maxDigitalZoom;
        this.minZoomRatio = minZoomRatio;
        this.maxZoomRatio = maxZoomRatio;
        this.hardwareLevel = hardwareLevel;
        this.sensorOrientation = sensorOrientation;
        this.supportsHardwareEis = supportsHardwareEis;
        this.supportsRaw = supportsRaw;
        this.supportsManualSensor = supportsManualSensor;
        this.supports4KVideo = supports4KVideo;
        this.supports24Fps = supports24Fps;
        this.supports30Fps = supports30Fps;
        this.supports60Fps = supports60Fps;
        this.best60FpsRange = best60FpsRange;
        this.highSpeed60Required = highSpeed60Required;
        this.best60FpsSize = best60FpsSize;
        this.supportsFlash = supportsFlash;
        this.supportsConstrainedHighSpeed = supportsConstrainedHighSpeed;
        this.bestSlowMoSize = bestSlowMoSize;
        this.bestSlowMoFpsRange = bestSlowMoFpsRange;
        this.slowMoCaptureFps = slowMoCaptureFps;
        this.isoRange = isoRange;
        this.exposureTimeRangeNs = exposureTimeRangeNs;
        this.evRange = evRange;
        this.evStep = evStep;
        this.minFocusDistance = minFocusDistance;
        this.bestVideo1080p = bestVideo1080p;
        this.bestVideo4K = bestVideo4K;
        this.bestPhoto12Mp = bestPhoto12Mp;
        this.bestPhotoHighRes = bestPhotoHighRes;
        this.bestRawSize = bestRawSize;
    }

    public boolean supportsHighResPhoto() {
        return bestPhotoHighRes != null;
    }

    public boolean supportsRealHighFpsSlowMo() {
        return (supportsConstrainedHighSpeed && bestSlowMoSize != null && slowMoCaptureFps >= 60)
                || supports60Fps;
    }
}
