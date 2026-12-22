package id.ginkgo.cinezoom.camera;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Log;
import android.util.Range;
import android.util.Rational;
import android.util.Size;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import id.ginkgo.cinezoom.model.CameraProfile;

public class LensDiscovery {
    private static final String TAG = "CineZoom.LensDiscovery";

    public static class DeviceCameraSet {
        public final CameraProfile mainBack;
        public final CameraProfile ultrawideBack; // nullable
        public final CameraProfile front;         // nullable
        public final float ultrawideZoomLabel;    // e.g. 0.6f
        public final float ultrawideToMainRatio;  // e.g. 1.0 / 0.6 = 1.667f
        public final boolean supportsConcurrentUwMain;

        public DeviceCameraSet(
                CameraProfile mainBack,
                CameraProfile ultrawideBack,
                CameraProfile front,
                float ultrawideZoomLabel,
                float ultrawideToMainRatio,
                boolean supportsConcurrentUwMain) {
            this.mainBack = mainBack;
            this.ultrawideBack = ultrawideBack;
            this.front = front;
            this.ultrawideZoomLabel = ultrawideZoomLabel;
            this.ultrawideToMainRatio = ultrawideToMainRatio;
            this.supportsConcurrentUwMain = supportsConcurrentUwMain;
        }

        public boolean hasUltrawide() {
            return ultrawideBack != null;
        }
    }

    public static DeviceCameraSet discover(Context context) {
        CameraManager cm = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        List<CameraProfile> backProfiles = new ArrayList<>();
        CameraProfile frontProfile = null;

        try {
            String[] ids = cm.getCameraIdList();
            // Also probe well-known Qualcomm/Xiaomi aux ID "21" if not in getCameraIdList
            List<String> probeIds = new ArrayList<>();
            for (String id : ids) probeIds.add(id);
            if (!probeIds.contains("21")) {
                probeIds.add("21");
            }

            for (String id : probeIds) {
                try {
                    CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                    CameraProfile profile = buildProfile(id, cc);
                    if (profile == null) continue;
                    if (profile.lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                        backProfiles.add(profile);
                    } else if (profile.lensFacing == CameraCharacteristics.LENS_FACING_FRONT && frontProfile == null) {
                        frontProfile = profile;
                    }
                } catch (Exception ignored) {
                    // Aux ID not accessible on this ROM
                }
            }

            CameraProfile mainBack = null;
            for (CameraProfile p : backProfiles) {
                if ("0".equals(p.cameraId)) {
                    mainBack = p;
                    break;
                }
            }
            if (mainBack == null && !backProfiles.isEmpty()) {
                mainBack = backProfiles.get(0);
            }

            // Find Ultrawide: different from mainBack, shorter focal length, >= 1920px video & >= 2500px photo
            // This avoids picking 2MP depth (ID 20) or 2MP macro (ID 22) on Redmi Note 8 (ginkgo)
            CameraProfile ultrawide = null;
            if (mainBack != null) {
                for (CameraProfile p : backProfiles) {
                    if (p.cameraId.equals(mainBack.cameraId)) continue;
                    boolean isWideEnough = p.focalLength > 0.5f && p.focalLength < mainBack.focalLength * 0.72f;
                    boolean hasEnoughRes = p.bestPhoto12Mp != null && p.bestPhoto12Mp.getWidth() >= 2500
                            && p.bestVideo1080p != null && p.bestVideo1080p.getWidth() >= 1920;
                    if (isWideEnough && hasEnoughRes) {
                        if (ultrawide == null || p.focalLength < ultrawide.focalLength) {
                            ultrawide = p;
                        }
                    }
                }
            }

            float uwLabel = 0.6f;
            float uwToMain = 1.6667f;
            if (mainBack != null && ultrawide != null && mainBack.focalLength > 0f && ultrawide.focalLength > 0f) {
                // Effective crop factor between 48MP(1/2") and 8MP UW(1/4") on ginkgo is ~0.6x
                // Keep UI label clean at 0.6x (matching iPhone/MIUI), ratio 1.67x for FOV handoff
                uwLabel = 0.6f;
                uwToMain = 1.0f / uwLabel;
            }

            boolean concurrent = false;
            if (mainBack != null && ultrawide != null) {
                try {
                    Set<Set<String>> concurrentSets = cm.getConcurrentCameraIds();
                    for (Set<String> set : concurrentSets) {
                        if (set.contains(mainBack.cameraId) && set.contains(ultrawide.cameraId)) {
                            concurrent = true;
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            Log.i(TAG, "Discovered cameras: main=" + (mainBack != null ? mainBack.cameraId : "null")
                    + " uw=" + (ultrawide != null ? ultrawide.cameraId : "null")
                    + " front=" + (frontProfile != null ? frontProfile.cameraId : "null")
                    + " concurrentUwMain=" + concurrent
                    + " hwEis=" + (mainBack != null && mainBack.supportsHardwareEis));

            return new DeviceCameraSet(mainBack, ultrawide, frontProfile, uwLabel, uwToMain, concurrent);
        } catch (Exception e) {
            Log.e(TAG, "Discovery failed", e);
            return new DeviceCameraSet(null, null, null, 0.6f, 1.6667f, false);
        }
    }

    private static CameraProfile buildProfile(String id, CameraCharacteristics cc) {
        Integer facingObj = cc.get(CameraCharacteristics.LENS_FACING);
        if (facingObj == null) return null;
        int facing = facingObj;

        StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return null;

        float[] focals = cc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        float focal = (focals != null && focals.length > 0) ? focals[0] : 4.0f;

        Float maxDigObj = cc.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        float maxDig = maxDigObj != null ? maxDigObj : 4.0f;

        float minZoom = 1.0f;
        float maxZoom = maxDig;
        Range<Float> zoomRange = cc.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        if (zoomRange != null) {
            minZoom = zoomRange.getLower();
            maxZoom = zoomRange.getUpper();
        }

        Integer hwLevelObj = cc.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
        int hwLevel = hwLevelObj != null ? hwLevelObj : CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED;

        Integer orientObj = cc.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int orient = orientObj != null ? orientObj : 90;

        boolean hwEis = false;
        int[] stabModes = cc.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        if (stabModes != null) {
            for (int m : stabModes) {
                if (m == CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON) {
                    hwEis = true;
                    break;
                }
            }
        }

        boolean supportsRaw = false;
        boolean supportsManual = false;
        int[] caps = cc.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps != null) {
            for (int c : caps) {
                if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) supportsRaw = true;
                if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) supportsManual = true;
            }
        }

        boolean supports24 = false;
        boolean supports30 = false;
        boolean supports60 = false;
        Range<Integer>[] fpsRanges = cc.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (fpsRanges != null) {
            for (Range<Integer> r : fpsRanges) {
                if (r.getLower() == 24 && r.getUpper() == 24) supports24 = true;
                if (r.getUpper() == 30) supports30 = true;
                if (r.getUpper() >= 60) supports60 = true;
            }
        }

        // Discover real hardware Constrained High-Speed Slow-Mo modes (e.g. 1280x720@120fps, 1920x1080@120fps)
        boolean supportsHighSpeedCap = false;
        if (caps != null) {
            for (int c : caps) {
                if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO) {
                    supportsHighSpeedCap = true;
                    break;
                }
            }
        }
        Size bestSlowMoSize = null;
        Range<Integer> bestSlowMoRange = null;
        int bestSlowMoFps = supports60 ? 60 : 30;
        if (supportsHighSpeedCap) {
            try {
                Size[] hsSizes = map.getHighSpeedVideoSizes();
                if (hsSizes != null) {
                    int bestScore = -1;
                    for (Size hs : hsSizes) {
                        if (hs.getWidth() < 1280 || hs.getHeight() < 720) continue;
                        Range<Integer>[] hsRanges = map.getHighSpeedVideoFpsRangesFor(hs);
                        if (hsRanges == null) continue;
                        for (Range<Integer> r : hsRanges) {
                            int upper = r.getUpper();
                            if (upper < 60) continue;
                            // Prefer 120fps (clean 4x slow-mo at 30fps) at 1080p > 720p, or 240fps > 60fps;
                            // strongly prefer locked [upper, upper] range for constant slow-mo speed!
                            int fpsScore = (upper == 120) ? 300 : (upper >= 240 ? 280 : 180);
                            int resScore = (hs.getWidth() >= 1920) ? 100 : 60;
                            int lockedBonus = (r.getLower().equals(r.getUpper())) ? 40 : 0;
                            int score = fpsScore + resScore + lockedBonus;
                            if (score > bestScore) {
                                bestScore = score;
                                bestSlowMoSize = hs;
                                bestSlowMoRange = r;
                                bestSlowMoFps = upper;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "High-speed video probe skipped for camera " + id, e);
            }
        }
        boolean hasConstrainedHs = (bestSlowMoSize != null && bestSlowMoRange != null);

        Boolean flashObj = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
        boolean supportsFlash = flashObj != null && flashObj;

        Range<Integer> isoRange = cc.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        if (isoRange == null) isoRange = new Range<>(100, 3200);

        Range<Long> expRange = cc.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        if (expRange == null) expRange = new Range<>(100_000L, 1_000_000_000L);

        Range<Integer> evRange = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        if (evRange == null) evRange = new Range<>(-12, 12);

        Rational evStepRat = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
        float evStep = evStepRat != null ? evStepRat.floatValue() : (1.0f / 6.0f);

        Float minFocusObj = cc.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        float minFocus = minFocusObj != null ? minFocusObj : 0.0f;

        Size[] videoSizes = map.getOutputSizes(SurfaceTexture.class);
        Size best1080 = pickClosestSize(videoSizes, 1920, 1080);
        Size best4K = pickExactOrNearSize(videoSizes, 3840, 2160);
        boolean supports4K = best4K != null;

        Size[] jpegSizes = map.getOutputSizes(ImageFormat.JPEG);
        Size best12Mp = pickBestPhotoSize(jpegSizes, 24_000_000L);
        Size bestHighRes = pickHighResPhotoSize(jpegSizes, 24_000_000L);

        Size bestRaw = null;
        if (supportsRaw) {
            Size[] rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR);
            bestRaw = pickLargestSize(rawSizes);
            if (bestRaw == null) supportsRaw = false;
        }

        if (!hasConstrainedHs && supports60) {
            bestSlowMoSize = best1080;
            bestSlowMoRange = new Range<>(60, 60);
            bestSlowMoFps = 60;
        }

        Log.i(TAG, "Cam " + id + ": 4K=" + supports4K + " 60fps=" + supports60
                + " HS=" + hasConstrainedHs
                + (bestSlowMoSize != null ? (" " + bestSlowMoSize + "@" + bestSlowMoFps + "fps") : ""));

        return new CameraProfile(
                id, facing, focal, maxDig, minZoom, maxZoom, hwLevel, orient,
                hwEis, supportsRaw, supportsManual, supports4K, supports24, supports30, supports60, supportsFlash,
                hasConstrainedHs, bestSlowMoSize, bestSlowMoRange, bestSlowMoFps,
                isoRange, expRange, evRange, evStep, minFocus,
                best1080, best4K, best12Mp, bestHighRes, bestRaw);
    }

    private static Size pickClosestSize(Size[] sizes, int targetW, int targetH) {
        if (sizes == null || sizes.length == 0) return new Size(1920, 1080);
        Size best = null;
        long bestDiff = Long.MAX_VALUE;
        for (Size s : sizes) {
            if (s.getWidth() == targetW && s.getHeight() == targetH) return s;
            long diff = Math.abs((long) s.getWidth() - targetW) + Math.abs((long) s.getHeight() - targetH);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = s;
            }
        }
        return best != null ? best : new Size(1920, 1080);
    }

    private static Size pickExactOrNearSize(Size[] sizes, int targetW, int targetH) {
        if (sizes == null) return null;
        for (Size s : sizes) {
            if (s.getWidth() >= targetW - 64 && s.getWidth() <= targetW + 64
                    && s.getHeight() >= targetH - 64 && s.getHeight() <= targetH + 64) {
                return s;
            }
        }
        return null;
    }

    private static Size pickBestPhotoSize(Size[] sizes, long maxPixels) {
        if (sizes == null || sizes.length == 0) return new Size(4000, 3000);
        Size best = null;
        long bestArea = 0;
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area <= maxPixels && area > bestArea) {
                bestArea = area;
                best = s;
            }
        }
        return best != null ? best : pickLargestSize(sizes);
    }

    private static Size pickHighResPhotoSize(Size[] sizes, long minPixels) {
        if (sizes == null) return null;
        Size best = null;
        long bestArea = minPixels;
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = s;
            }
        }
        return best;
    }

    private static Size pickLargestSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return null;
        Size best = sizes[0];
        long bestArea = (long) best.getWidth() * best.getHeight();
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = s;
            }
        }
        return best;
    }
}
