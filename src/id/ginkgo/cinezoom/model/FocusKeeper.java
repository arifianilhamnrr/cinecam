package id.ginkgo.cinezoom.model;

/**
 * Keeps continuous autofocus from twitching. Left alone it goes on searching although the
 * picture is sharp, and every search visibly pumps the picture. So the lens is held once it is
 * focused, and let go when the scene really changes.
 */
public final class FocusKeeper {
    public enum Action { NONE, HOLD, RELEASE }

    /** What autofocus reports, from CaptureResult.CONTROL_AF_STATE. */
    public static final int INACTIVE = 0;
    public static final int SEARCHING = 1;
    public static final int FOCUSED = 2;
    public static final int UNFOCUSED = 6;

    private static final long CALM_PHOTO_MS = 450L;
    private static final long CALM_VIDEO_MS = 700L;
    /** A camera that finds nothing would go back and forth forever. */
    private static final long GIVE_UP_MS = 3500L;
    private static final long TRY_AGAIN_MS = 6000L;
    private static final long SEARCH_AFTER_BLUR_MS = 2500L;
    private static final float TURNED_RADIANS = 0.17f;
    private static final float LIGHT_STOPS = 1.3f;
    private static final int RESTLESS = 3;

    private boolean holding = false;
    private boolean sharp = false;
    private long since = 0L;        // start of holding, or of searching
    private long calmSince = -1L;
    private int searches = 0;
    private int lastState = -1;
    private boolean afterBlur = false;

    /** Autofocus is free again, for example with a new lens or after tapping. */
    public void reset(long nowMs) {
        holding = false;
        since = nowMs;
        calmSince = -1L;
        searches = 0;
        lastState = -1;
        afterBlur = false;
    }

    public boolean isHolding() {
        return holding;
    }

    /**
     * Decides after every frame.
     *
     * @param state    what autofocus reports
     * @param locked   the user or the mode wants focus fixed
     * @param turned   rotation of the phone since holding began in radians, NaN when unknown
     * @param light    change of light since then in stops
     * @param scene    what the picture itself says
     * @param video    be calmer, a search would be recorded
     */
    public Action step(int state, boolean locked, float turned, float light, SceneWatch scene,
                       boolean video, long nowMs) {
        if (holding) {
            if (locked) return Action.NONE;
            boolean other = scene.hasChanged() || turned > TURNED_RADIANS || Math.abs(light) > LIGHT_STOPS;
            boolean retry = !sharp && nowMs - since > TRY_AGAIN_MS;
            if (!other && !retry) return Action.NONE;
            boolean blur = scene.becameSoft();
            reset(nowMs);
            afterBlur = blur;
            return Action.RELEASE;
        }

        if (state == SEARCHING && lastState != SEARCHING) searches++;
        if (state == FOCUSED) {
            if (calmSince < 0L) calmSince = nowMs;
        } else {
            calmSince = -1L;
        }
        lastState = state;

        boolean calm = calmSince >= 0L && nowMs - calmSince >= (video ? CALM_VIDEO_MS : CALM_PHOTO_MS);
        boolean restless = state == FOCUSED && searches >= RESTLESS;
        // Autofocus that calls a soft picture sharp has to search at least once
        if (afterBlur && searches == 0 && nowMs - since < SEARCH_AFTER_BLUR_MS) return Action.NONE;
        long searching = nowMs - since;
        boolean hopeless = state == UNFOCUSED && searching > GIVE_UP_MS || state == SEARCHING && searching > 2 * GIVE_UP_MS;
        // Freezing the lens in the middle of a search would leave it out of focus
        boolean now = locked && state != SEARCHING;
        if (!calm && !restless && !hopeless && !now) return Action.NONE;
        holding = true;
        sharp = state == FOCUSED;
        since = nowMs;
        return Action.HOLD;
    }
}
