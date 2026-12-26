package id.ginkgo.cinezoom.model;

/** When a focus point set by tapping has served its purpose and autofocus takes over again. */
public final class TapFocusPolicy {
    /** Turning the phone about 14 degrees means the user looks at something else. */
    private static final float TURNED_RADIANS = 0.25f;
    private static final float LIGHT_CHANGE_STOPS = 1.5f;
    private static final long SETTLE_MS = 1500L;

    private TapFocusPolicy() {}

    /**
     * There is no time limit: letting go for no reason shows as a twitch.
     *
     * @param sinceMs      time since the lens settled on the point
     * @param turned       rotation of the phone since the tap in radians, NaN without a gyroscope
     * @param lightStops   change in metered light since then, in stops
     * @param otherScene   the picture shows something else now
     */
    public static boolean shouldRelease(long sinceMs, float turned, float lightStops, boolean otherScene) {
        if (sinceMs < SETTLE_MS) return false;
        return otherScene || Math.abs(lightStops) > LIGHT_CHANGE_STOPS || turned > TURNED_RADIANS;
    }
}
