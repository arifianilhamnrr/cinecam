package id.ginkgo.cinezoom.model;

/** When a focus point set by tapping has served its purpose and autofocus takes over again. */
public final class TapFocusPolicy {
    /** Turning the phone about 14 degrees means the user looks at something else. */
    private static final float TURNED_RADIANS = 0.25f;
    private static final float LIGHT_CHANGE_STOPS = 1.5f;
    private static final long SETTLE_MS = 1500L;

    private TapFocusPolicy() {}

    /**
     * @param sinceMs      time since the lens settled on the point
     * @param turned       rotation of the phone since the tap in radians, NaN without a gyroscope
     * @param lightStops   change in metered light since then, in stops
     * @param video        true in the video modes, where a sudden refocus would show
     */
    public static boolean shouldRelease(long sinceMs, float turned, float lightStops, boolean video) {
        if (sinceMs < SETTLE_MS) return false;
        if (Math.abs(lightStops) > LIGHT_CHANGE_STOPS) return true;
        if (Float.isNaN(turned)) return sinceMs > (video ? 10_000L : 6_000L);
        if (turned > TURNED_RADIANS) return true;
        return !video && sinceMs > 15_000L;
    }
}
