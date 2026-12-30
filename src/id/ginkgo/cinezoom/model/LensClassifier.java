package id.ginkgo.cinezoom.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Decides which camera is main, ultrawide, telephoto, macro and front on any phone. */
public final class LensClassifier {
    /** Relative to the main lens: anything wider than this is an ultrawide. */
    private static final float ULTRAWIDE_MAX_RATIO = 0.8f;
    /** Relative to the main lens: anything longer than this is a telephoto. */
    private static final float TELE_MIN_RATIO = 1.6f;
    private static final float MIN_ZOOM_LENS_MEGAPIXELS = 4.5f;
    private static final float MACRO_MIN_MEGAPIXELS = 1.2f;
    private static final float MACRO_MAX_MEGAPIXELS = 6.0f;
    /** 15 diopters = focuses at about 6.7 cm. */
    private static final float MACRO_MIN_DIOPTERS = 15f;

    public static final class Result {
        public LensSpec main;
        public LensSpec ultrawide;
        public LensSpec tele;
        public LensSpec macro;
        public LensSpec front;
        /** Zoom value at which each lens has its native field of view; 0 when absent. */
        public float ultrawideZoom;
        public float teleZoom;

        public LensRole roleOf(String cameraId) {
            if (matches(main, cameraId)) return LensRole.MAIN;
            if (matches(ultrawide, cameraId)) return LensRole.ULTRAWIDE;
            if (matches(tele, cameraId)) return LensRole.TELEPHOTO;
            if (matches(macro, cameraId)) return LensRole.MACRO;
            if (matches(front, cameraId)) return LensRole.FRONT;
            return LensRole.AUXILIARY;
        }

        private static boolean matches(LensSpec spec, String id) {
            return spec != null && spec.id.equals(id);
        }
    }

    private LensClassifier() {}

    /** @param cameras in the order the system lists them; the first back camera is the default main. */
    public static Result classify(List<LensSpec> cameras, DeviceQuirks quirks) {
        Result r = new Result();
        for (LensSpec c : cameras) {
            if (!c.backwardCompatible) continue;
            if (c.front) {
                if (r.front == null) r.front = c;
            } else if (r.main == null || "0".equals(c.id)) {
                r.main = c;
            }
        }
        if (r.main == null) return r;

        float mainEq = r.main.equivalentFocalMm();
        for (LensSpec c : cameras) {
            if (!isExtraBackCamera(c, r, quirks)) continue;
            float ratio = ratioToMain(c, r.main, mainEq);
            if (ratio <= 0f || c.megapixels < MIN_ZOOM_LENS_MEGAPIXELS) continue;
            if (c.id.equals(quirks.macroCameraId)) continue;
            if (ratio < ULTRAWIDE_MAX_RATIO) {
                if (r.ultrawide == null || ratio < ratioToMain(r.ultrawide, r.main, mainEq)) r.ultrawide = c;
            } else if (ratio > TELE_MIN_RATIO) {
                // With several telephotos keep the shortest; longer focal lengths stay reachable by zoom.
                if (r.tele == null || ratio < ratioToMain(r.tele, r.main, mainEq)) r.tele = c;
            }
        }

        for (LensSpec c : cameras) {
            if (!isExtraBackCamera(c, r, quirks) || c == r.ultrawide || c == r.tele) continue;
            if (c.id.equals(quirks.macroCameraId)) {
                r.macro = c;
                break;
            }
            if (quirks.macroCameraId == null && r.macro == null
                    && c.megapixels >= MACRO_MIN_MEGAPIXELS && c.megapixels <= MACRO_MAX_MEGAPIXELS
                    && c.minFocusDiopters >= MACRO_MIN_DIOPTERS) {
                r.macro = c;
            }
        }

        if (r.ultrawide != null) {
            r.ultrawideZoom = ultrawideZoomFor(r.ultrawide, r.main, mainEq, quirks);
        }
        if (r.tele != null) {
            r.teleZoom = roundToTenth(ratioToMain(r.tele, r.main, mainEq));
        }
        return r;
    }

    /**
     * Classifies listed cameras first so they always keep priority, then fills missing
     * auxiliary roles (ultrawide, telephoto, macro) from hidden cameras.
     *
     * @param mainCoversUltrawide true when the main camera already zooms below 1x natively
     * @param mainPhysicalIds     physical IDs backing the main camera (may be empty)
     * @param verifiedHiddenIds   hidden IDs explicitly trusted or verified by self-test
     */
    public static Result classifyWithHidden(List<LensSpec> listed, List<LensSpec> hidden,
                                            boolean mainCoversUltrawide,
                                            Set<String> mainPhysicalIds,
                                            Set<String> verifiedHiddenIds,
                                            DeviceQuirks quirks) {
        Result fromListed = classify(listed, quirks);
        if (hidden == null || hidden.isEmpty()) return fromListed;

        List<LensSpec> all = new ArrayList<>(listed.size() + hidden.size());
        all.addAll(listed);
        all.addAll(hidden);
        Result fromAll = classify(all, quirks);

        Result merged = new Result();
        merged.main = fromListed.main != null ? fromListed.main : fromAll.main;
        merged.front = fromListed.front != null ? fromListed.front : fromAll.front;
        if (merged.main == null) return merged;

        merged.ultrawide = fromListed.ultrawide;
        if (merged.ultrawide == null && fromAll.ultrawide != null) {
            String uwId = fromAll.ultrawide.id;
            boolean redundantChild = mainCoversUltrawide
                    && mainPhysicalIds != null && mainPhysicalIds.contains(uwId)
                    && (verifiedHiddenIds == null || !verifiedHiddenIds.contains(uwId));
            if (!redundantChild) merged.ultrawide = fromAll.ultrawide;
        }
        merged.tele = fromListed.tele != null ? fromListed.tele : fromAll.tele;
        merged.macro = fromListed.macro != null ? fromListed.macro : fromAll.macro;

        float mainEq = merged.main.equivalentFocalMm();
        if (merged.ultrawide != null) {
            merged.ultrawideZoom = ultrawideZoomFor(merged.ultrawide, merged.main, mainEq, quirks);
        }
        if (merged.tele != null) {
            merged.teleZoom = roundToTenth(ratioToMain(merged.tele, merged.main, mainEq));
        }
        return merged;
    }

    private static float ultrawideZoomFor(LensSpec uw, LensSpec main, float mainEq, DeviceQuirks quirks) {
        float z = quirks.ultrawideLabelOverride > 0f
                ? quirks.ultrawideLabelOverride
                : roundToTenth(ratioToMain(uw, main, mainEq));
        return Math.max(0.4f, Math.min(0.8f, z));
    }

    private static boolean isExtraBackCamera(LensSpec c, Result r, DeviceQuirks quirks) {
        return c.backwardCompatible && !c.front && !c.id.equals(r.main.id)
                && !quirks.ignoredCameraIds.contains(c.id);
    }

    /** Field-of-view ratio; falls back to raw focal length when sensor size is unknown. */
    public static float ratioToMain(LensSpec lens, LensSpec main, float mainEquivalentMm) {
        float eq = lens.equivalentFocalMm();
        if (eq > 0f && mainEquivalentMm > 0f) return eq / mainEquivalentMm;
        return main.focalLengthMm > 0f ? lens.focalLengthMm / main.focalLengthMm : 0f;
    }

    private static float roundToTenth(float v) {
        return Math.round(v * 10f) / 10f;
    }
}
