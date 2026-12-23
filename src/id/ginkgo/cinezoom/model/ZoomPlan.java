package id.ginkgo.cinezoom.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The zoom range of the current camera setup: its limits, the preset buttons, and the zoom
 * values at which a different physical camera takes over (0 = no such camera).
 */
public final class ZoomPlan {
    public final float min;
    public final float max;
    public final float ultrawideZoom;
    public final float teleZoom;
    private final float[] presets;

    private ZoomPlan(float min, float max, float ultrawideZoom, float teleZoom, float[] presets) {
        this.min = min;
        this.max = max;
        this.ultrawideZoom = ultrawideZoom;
        this.teleZoom = teleZoom;
        this.presets = presets;
    }

    public float[] presets() {
        return presets.clone();
    }

    /** One camera, no lens switching (front camera, dedicated macro). */
    public static ZoomPlan singleLens(float maxZoom) {
        float max = Math.max(2.0f, maxZoom);
        return new ZoomPlan(1.0f, max, 0f, 0f, new float[]{1.0f, 2.0f});
    }

    /**
     * Rear camera system.
     *
     * @param mainMinZoom   below 1 when the main camera reaches its ultrawide through zoom ratio
     * @param mainMaxZoom   largest zoom ratio of the main camera
     * @param ultrawideZoom native zoom of a separately opened ultrawide, or 0
     * @param teleZoom      native zoom of a separately opened telephoto, or 0
     * @param teleMaxZoom   largest zoom ratio of that telephoto
     * @param hintTeleZoom  optical tele reached through the main camera's zoom ratio, or 0
     */
    public static ZoomPlan rear(float mainMinZoom, float mainMaxZoom, float ultrawideZoom,
                                float teleZoom, float teleMaxZoom, float hintTeleZoom) {
        float wide = ultrawideZoom > 0f ? ultrawideZoom
                : (mainMinZoom < 0.95f ? Math.max(0.4f, mainMinZoom) : 0f);
        float min = wide > 0f ? wide : 1.0f;
        float max = Math.max(2.0f, mainMaxZoom);
        if (teleZoom > 0f) max = Math.max(max, Math.min(30f, teleZoom * Math.max(1f, teleMaxZoom)));

        List<Float> list = new ArrayList<>();
        if (wide > 0f) list.add(wide);
        list.add(1.0f);
        list.add(2.0f);
        float longest = teleZoom > 0f ? teleZoom : hintTeleZoom;
        if (longest >= 2.5f && longest <= max) list.add(longest);
        float[] presets = new float[list.size()];
        for (int i = 0; i < presets.length; i++) presets[i] = list.get(i);
        return new ZoomPlan(min, max, ultrawideZoom, teleZoom, presets);
    }

    /** Zoom to apply on the camera that plays {@code lens}, given the unified zoom value. */
    public float localZoom(LensRole lens, float globalZoom) {
        if (lens == LensRole.ULTRAWIDE && ultrawideZoom > 0f) {
            return Math.max(1.0f, globalZoom / ultrawideZoom);
        }
        if (lens == LensRole.TELEPHOTO && teleZoom > 0f) {
            return Math.max(1.0f, globalZoom / teleZoom);
        }
        // A main camera with its own ultrawide handles values below 1 itself.
        float floor = (ultrawideZoom > 0f) ? 1.0f : Math.min(1.0f, min);
        return Math.max(floor, globalZoom);
    }

    /** Native zoom of a lens: 1 for main and everything that is not a zoom lens. */
    public float baseZoom(LensRole lens) {
        if (lens == LensRole.ULTRAWIDE && ultrawideZoom > 0f) return ultrawideZoom;
        if (lens == LensRole.TELEPHOTO && teleZoom > 0f) return teleZoom;
        return 1.0f;
    }
}
