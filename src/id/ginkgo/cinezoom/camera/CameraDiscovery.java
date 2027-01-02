package id.ginkgo.cinezoom.camera;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;
import android.util.Log;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.util.SizeF;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.DeviceCameras;
import id.ginkgo.cinezoom.model.DeviceQuirks;
import id.ginkgo.cinezoom.model.LensClassifier;
import id.ginkgo.cinezoom.model.LensRole;
import id.ginkgo.cinezoom.model.LensSpec;

/**
 * Reads every camera of the phone, including auxiliary IDs the system does not list, and
 * lets {@link LensClassifier} decide what each one is for.
 */
public final class CameraDiscovery {
    private static final String TAG = "CineZoom.Discovery";
    /** Vendors hide auxiliary cameras on small numeric IDs. */
    private static final int HIDDEN_ID_LIMIT = 64;

    private final CameraManager manager;
    private final CameraHealthStore health;
    private final DeviceQuirks quirks;

    public CameraDiscovery(Context context, CameraHealthStore health, DeviceQuirks quirks) {
        this.manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.health = health;
        this.quirks = quirks;
    }

    public static DeviceQuirks currentQuirks() {
        return DeviceQuirks.forDevice(Build.MANUFACTURER, Build.BRAND, Build.DEVICE);
    }

    /** Listed IDs first, then hidden numeric IDs that answer. */
    Set<String> probeIds(Set<String> listedOut) {
        Set<String> ids = new LinkedHashSet<>();
        try {
            Collections.addAll(ids, manager.getCameraIdList());
        } catch (Exception e) {
            Log.e(TAG, "getCameraIdList failed", e);
        }
        listedOut.addAll(ids);
        for (int i = 0; i < HIDDEN_ID_LIMIT; i++) ids.add(String.valueOf(i));
        return ids;
    }

    private static final class Candidate {
        CameraCharacteristics chars;
        CameraProfile.Builder profile;
        LensSpec spec;
        List<String> physicalIds = new ArrayList<>();
        boolean listed;
        boolean usable;
    }

    public DeviceCameras discover() {
        Set<String> listed = new LinkedHashSet<>();
        Map<String, Candidate> found = new LinkedHashMap<>();
        Set<String> initialIds = probeIds(listed);
        Set<String> extraPhysicalIds = new LinkedHashSet<>();
        for (String id : initialIds) {
            Candidate c = probeOne(id, listed);
            if (c == null) continue;
            found.put(id, c);
            for (String phys : c.physicalIds) {
                if (!initialIds.contains(phys)) extraPhysicalIds.add(phys);
            }
        }
        for (String id : extraPhysicalIds) {
            if (found.containsKey(id)) continue;
            Candidate c = probeOne(id, listed);
            if (c != null) found.put(id, c);
        }

        List<LensSpec> listedUsable = new ArrayList<>();
        List<LensSpec> hiddenUsable = new ArrayList<>();
        Set<String> verifiedHidden = new LinkedHashSet<>();
        for (Candidate c : found.values()) {
            if (!c.usable) continue;
            if (c.listed) {
                listedUsable.add(c.spec);
            } else {
                hiddenUsable.add(c.spec);
                if (quirks.trustedHiddenIds.contains(c.spec.id) || health.hasPassed(c.spec.id)) {
                    verifiedHidden.add(c.spec.id);
                }
            }
        }

        LensClassifier.Result prelim = LensClassifier.classify(listedUsable, quirks);
        Candidate listedMain = prelim.main != null ? found.get(prelim.main.id) : null;
        boolean mainCoversUw = listedMain != null && listedMain.profile.minZoomRatio < 0.95f;
        Set<String> mainPhysical = listedMain != null
                ? new LinkedHashSet<>(listedMain.physicalIds) : Collections.<String>emptySet();

        LensClassifier.Result roles = LensClassifier.classifyWithHidden(
                listedUsable, hiddenUsable, mainCoversUw, mainPhysical, verifiedHidden, quirks);
        if (roles.main == null && roles.front != null) {
            // Phones and tablets with only a front camera still get a working viewfinder.
            roles.main = roles.front;
        }

        Candidate main = roles.main != null ? found.get(roles.main.id) : null;
        if (main != null) main.profile.logicalTeleZoom = logicalTeleZoom(main);

        List<DeviceCameras.Entry> entries = new ArrayList<>();
        Map<String, CameraProfile> built = new LinkedHashMap<>();
        for (Map.Entry<String, Candidate> e : found.entrySet()) {
            Candidate c = e.getValue();
            CameraProfile profile = c.profile.build();
            built.put(e.getKey(), profile);
            LensRole role = roles.roleOf(e.getKey());
            entries.add(new DeviceCameras.Entry(profile, role, c.listed, c.usable, c.physicalIds));
        }

        CameraProfile mainProf = get(built, roles.main);
        CameraProfile uwProf = get(built, roles.ultrawide);
        CameraProfile frontProf = get(built, roles.front);
        boolean halConcurrent = supportsConcurrentPair(
                mainProf != null ? mainProf.cameraId : null,
                uwProf != null ? uwProf.cameraId : null);
        boolean halConcurrentFrontRear = supportsConcurrentPair(
                mainProf != null ? mainProf.cameraId : null,
                frontProf != null ? frontProf.cameraId : null);

        DeviceCameras result = new DeviceCameras(
                mainProf, uwProf, get(built, roles.tele),
                get(built, roles.macro), frontProf,
                roles.ultrawideZoom, roles.teleZoom, entries, halConcurrent, halConcurrentFrontRear);
        Log.i(TAG, "Discovered " + entries.size() + " cameras (listed=" + listed.size()
                + ", halConcurrentMainUw=" + halConcurrent
                + ", halConcurrentFrontRear=" + halConcurrentFrontRear + "): "
                + id(result.main) + "/uw=" + id(result.ultrawide) + "/tele=" + id(result.tele)
                + "/macro=" + id(result.macro) + "/front=" + id(result.front));
        return result;
    }

    private boolean supportsConcurrentPair(String idA, String idB) {
        if (idA == null || idB == null || idA.equals(idB)) return false;
        try {
            Set<Set<String>> sets = manager.getConcurrentCameraIds();
            if (sets == null) return false;
            for (Set<String> s : sets) {
                if (s != null && s.contains(idA) && s.contains(idB)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private Candidate probeOne(String id, Set<String> listed) {
        try {
            Candidate c = read(id, manager.getCameraCharacteristics(id));
            if (c == null) return null;
            c.listed = listed.contains(id);
            boolean trustedHidden = quirks.trustedHiddenIds.contains(id) || health.hasPassed(id);
            boolean physicalHidden = !c.listed && c.spec.backwardCompatible && !c.profile.logicalMultiCamera;
            c.usable = (c.listed || trustedHidden || physicalHidden) && !health.hasFailed(id);
            return c;
        } catch (Exception ignored) {
            // No such camera, or not accessible on this ROM
            return null;
        }
    }

    private static CameraProfile get(Map<String, CameraProfile> map, LensSpec spec) {
        return spec == null ? null : map.get(spec.id);
    }

    private static String id(CameraProfile p) {
        return p == null ? "-" : p.cameraId;
    }

    /** Finds an optical telephoto among the physical lenses behind a logical camera. */
    private float logicalTeleZoom(Candidate logical) {
        float base = logical.profile.equivalentFocalMm;
        float best = 0f;
        if (base <= 0f) return 0f;
        for (String physicalId : logical.physicalIds) {
            try {
                Candidate c = read(physicalId, manager.getCameraCharacteristics(physicalId));
                if (c == null || !c.spec.backwardCompatible) continue;
                float ratio = Math.round(c.profile.equivalentFocalMm / base * 10f) / 10f;
                if (ratio > 1.6f && ratio <= logical.profile.maxZoomRatio && (best == 0f || ratio < best)) {
                    best = ratio;
                }
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    private Candidate read(String id, CameraCharacteristics cc) {
        Integer facingObj = cc.get(CameraCharacteristics.LENS_FACING);
        StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (facingObj == null || map == null) return null;
        int facing = facingObj;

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
        boolean highSpeed60Required = false;
        Range<Integer> best60Range = null;
        Size best60Size = null;
        Range<Integer>[] fpsRanges = cc.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (fpsRanges != null) {
            for (Range<Integer> r : fpsRanges) {
                if (r.getLower() == 24 && r.getUpper() == 24) supports24 = true;
                if (r.getUpper() == 30) supports30 = true;
                if (r.getUpper() >= 60) {
                    supports60 = true;
                    // Prefer locked [60, 60] over variable [30, 60] or [15, 60]
                    if (best60Range == null
                            || (r.getUpper() == 60 && r.getLower() == 60)
                            || (best60Range.getLower() < r.getLower() && r.getUpper() == 60)) {
                        best60Range = r;
                    }
                }
            }
        }

        // Discover real hardware Constrained High-Speed Slow-Mo AND High-Speed 1080p 60fps (Qualcomm/Xiaomi ginkgo!)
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

                            // Check for 1080p 60fps advertised inside Constrained High-Speed Video!
                            if (!supports60 && hs.getWidth() >= 1920 && hs.getHeight() >= 1080 && upper == 60) {
                                boolean betterRange = (best60Range == null)
                                        || (r.getLower() == 60 && best60Range.getLower() < 60)
                                        || (r.getLower() > best60Range.getLower());
                                if (betterRange) {
                                    best60Range = r;
                                    best60Size = hs;
                                    highSpeed60Required = true;
                                }
                            }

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
        if (!supports60 && best60Range != null && best60Size != null) {
            supports60 = true;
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

        // Check 3: SurfaceTexture 1080p minFrameDuration <= 17.5ms (hardware sensor supports 60fps stream!)
        if (quirks.unlistedMain60Fps && !supports60 && best1080 != null) {
            try {
                long minDurNs = map.getOutputMinFrameDuration(SurfaceTexture.class, best1080);
                if (minDurNs > 0L && minDurNs <= 17_500_000L) {
                    supports60 = true;
                    highSpeed60Required = false;
                    best60Range = new Range<>(60, 60);
                    best60Size = best1080;
                }
            } catch (Exception ignored) {
            }
        }
        // Check 4: Rear main camera with 4K + High-Speed capability (e.g. Redmi Note 8 ginkgo AOSP/MIUI HAL)
        if (quirks.unlistedMain60Fps && !supports60 && facing == CameraCharacteristics.LENS_FACING_BACK
                && "0".equals(id) && supports4K && hasConstrainedHs && best1080 != null) {
            supports60 = true;
            highSpeed60Required = false;
            best60Range = new Range<>(60, 60);
            best60Size = best1080;
        }
        if (best60Size == null) {
            best60Size = best1080;
        }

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
            bestSlowMoRange = best60Range != null ? best60Range : new Range<>(60, 60);
            bestSlowMoFps = 60;
        }

        Log.i(TAG, "Cam " + id + ": 4K=" + supports4K + " 60fps=" + supports60
                + (highSpeed60Required ? " (HS)" : "")
                + (best60Range != null ? (" " + best60Range) : "")
                + " HS=" + hasConstrainedHs
                + (bestSlowMoSize != null ? (" " + bestSlowMoSize + "@" + bestSlowMoFps + "fps") : ""));

        CameraProfile.Builder b = new CameraProfile.Builder();
        b.cameraId = id;
        b.lensFacing = facing;
        b.focalLength = focal;
        b.maxDigitalZoom = maxDig;
        b.minZoomRatio = minZoom;
        b.maxZoomRatio = maxZoom;
        b.supportsZoomRatio = zoomRange != null;
        b.hardwareLevel = hwLevel;
        b.sensorOrientation = orient;
        b.supportsHardwareEis = hwEis;
        b.supportsRaw = supportsRaw;
        b.supportsManualSensor = supportsManual;
        b.supports4KVideo = supports4K;
        b.supports24Fps = supports24;
        b.supports30Fps = supports30;
        b.supports60Fps = supports60;
        b.best60FpsRange = best60Range;
        b.highSpeed60Required = highSpeed60Required;
        b.best60FpsSize = best60Size;
        b.supportsFlash = supportsFlash;
        b.aeFpsRanges = fpsRanges;
        b.supportsConstrainedHighSpeed = hasConstrainedHs;
        b.bestSlowMoSize = bestSlowMoSize;
        b.bestSlowMoFpsRange = bestSlowMoRange;
        b.slowMoCaptureFps = bestSlowMoFps;
        b.isoRange = isoRange;
        b.exposureTimeRangeNs = expRange;
        b.evRange = evRange;
        b.evStep = evStep;
        b.minFocusDistance = minFocus;
        b.bestVideo1080p = best1080;
        b.bestPhotoStream = pickSizeLike(videoSizes, best12Mp);
        b.bestVideo4K = best4K;
        b.bestPhoto12Mp = best12Mp;
        b.bestPhotoHighRes = bestHighRes;
        b.bestRawSize = bestRaw;

        SizeF sensor = cc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        Size largest = bestHighRes != null ? bestHighRes : best12Mp;
        boolean compatible = false;
        boolean logical = false;
        if (caps != null) {
            for (int c : caps) {
                if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) compatible = true;
                if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) logical = true;
            }
        }
        b.logicalMultiCamera = logical;

        Candidate out = new Candidate();
        out.chars = cc;
        out.profile = b;
        out.spec = new LensSpec(id, facing == CameraCharacteristics.LENS_FACING_FRONT, focal,
                sensor != null ? sensor.getWidth() : 0f, sensor != null ? sensor.getHeight() : 0f,
                largest.getWidth() * (long) largest.getHeight() / 1_000_000f, minFocus, compatible);
        b.equivalentFocalMm = out.spec.equivalentFocalMm();
        if (logical) out.physicalIds.addAll(cc.getPhysicalCameraIds());
        Collections.sort(out.physicalIds);
        return out;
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

    /** The largest stream up to 1920 pixels long with the shape of the photo. */
    private static Size pickSizeLike(Size[] sizes, Size photo) {
        if (sizes == null || photo == null) return null;
        float shape = photo.getWidth() / (float) photo.getHeight();
        Size best = null;
        for (Size s : sizes) {
            if (s.getWidth() > 1920 || s.getHeight() < 960) continue;
            if (Math.abs(s.getWidth() / (float) s.getHeight() - shape) > 0.01f) continue;
            if (best == null || s.getWidth() > best.getWidth()) best = s;
        }
        return best;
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
        Size best43 = null;
        long bestArea = 0;
        long bestArea43 = 0;
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area > maxPixels) continue;
            if (area > bestArea) {
                bestArea = area;
                best = s;
            }
            if (area > bestArea43 && Math.abs(s.getWidth() * 3 - s.getHeight() * 4) <= s.getHeight() / 16) {
                bestArea43 = area;
                best43 = s;
            }
        }
        if (best43 != null && bestArea43 * 10 >= bestArea * 7) return best43;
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
