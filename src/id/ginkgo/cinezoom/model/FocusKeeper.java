package id.ginkgo.cinezoom.model;

/**
 * Runs autofocus so that it neither twitches nor sleeps. The lens is held while the scene stays
 * the same. When something changes there is one search as soon as things have come to rest, and
 * the lens is held again when it arrives, without the back and forth of a camera left to itself.
 * Only while the scene keeps moving does the camera follow by its own means.
 */
public final class FocusKeeper {
    public enum Action {
        NONE,
        /** End the running search at its goal and hold the lens there. */
        FINISH,
        /** Start one complete search now, from wherever the lens is. */
        FORCE,
        /** Let the lens follow the scene again. */
        RELEASE,
        /** The new view is in focus already: leave the lens where it is. */
        ACCEPT
    }

    private enum Phase { FOLLOWING, FINISHING, FORCED, HELD }

    /** What autofocus reports, from CaptureResult.CONTROL_AF_STATE. */
    public static final int INACTIVE = 0;
    public static final int SEARCHING = 1;
    public static final int FOCUSED = 2;
    public static final int RUNNING = 3;
    public static final int LOCKED_SHARP = 4;
    public static final int LOCKED_SOFT = 5;
    public static final int UNFOCUSED = 6;

    /** A camera left to itself that has noticed a change starts within this time. */
    private static final long OWN_START_MS = 250L;
    /** Movement lasting longer than this is followed instead of waited for. */
    private static final long KEEPS_MOVING_MS = 600L;
    /** Reports of a finished search before this are left over from the last one. */
    private static final long SHORTEST_SEARCH_MS = 500L;
    private static final long LONGEST_WAIT_MS = 2500L;
    private static final long CALM_MS = 150L;
    private static final long CALM_WHILE_MOVING_MS = 700L;
    private static final long FINISH_TIMEOUT_MS = 1500L;
    private static final long FORCED_TIMEOUT_MS = 2500L;
    private static final long TRY_AGAIN_MS = 6000L;
    private static final float TURNED_RADIANS = 0.17f;
    private static final float LIGHT_STOPS = 1.3f;

    private Phase phase = Phase.FOLLOWING;
    private long since = 0L;
    private long calmSince = -1L;
    private boolean sharp = false;
    private boolean searched = false;
    private boolean mustSearch = false;
    private boolean forced = false;
    private boolean started = false;
    private long changedAt = -1L;

    /** Autofocus is free again, for example with a new lens or after tapping. */
    public void reset(long nowMs) {
        enter(Phase.FOLLOWING, nowMs);
        searched = false;
        mustSearch = false;
        forced = false;
    }

    private void enter(Phase next, long nowMs) {
        phase = next;
        since = nowMs;
        calmSince = -1L;
    }

    public boolean isHolding() {
        return phase == Phase.HELD;
    }

    /** True while the camera runs, or stands after, a complete search instead of following. */
    public boolean isForced() {
        return forced;
    }

    /**
     * Decides after every frame.
     *
     * @param state    what autofocus reports for this frame
     * @param locked   the user or the mode wants focus fixed
     * @param turned   rotation of the phone since holding began in radians, NaN when unknown
     * @param panned   the phone itself was turned just now, rather than something in front of it
     * @param light    change of light since then in stops
     * @param scene    what the picture itself says
     */
    public Action step(int state, boolean locked, float turned, boolean panned, float light, SceneWatch scene,
                       long nowMs) {
        long time = nowMs - since;
        switch (phase) {
            case HELD:
                return held(locked, turned, panned, light, scene, time, nowMs);
            case FINISHING:
                if (state == LOCKED_SOFT && !forced) return force(nowMs);
                if (state == LOCKED_SHARP || state == LOCKED_SOFT || time > FINISH_TIMEOUT_MS) {
                    hold(state != LOCKED_SOFT, scene, nowMs);
                }
                return Action.NONE;
            case FORCED:
                if (state == RUNNING) started = true;
                if (!started && time < SHORTEST_SEARCH_MS) return Action.NONE;
                if (state == LOCKED_SHARP || state == LOCKED_SOFT || time > FORCED_TIMEOUT_MS) {
                    hold(state == LOCKED_SHARP, scene, nowMs);
                }
                return Action.NONE;
            default:
                return following(state, locked, scene, time, nowMs);
        }
    }

    private Action held(boolean locked, float turned, boolean panned, float light, SceneWatch scene, long time,
                        long nowMs) {
        if (locked) return Action.NONE;
        boolean other = scene.hasChanged() || turned > TURNED_RADIANS || Math.abs(light) > LIGHT_STOPS;
        if (!other && (sharp || time < TRY_AGAIN_MS)) {
            changedAt = -1L;
            return Action.NONE;
        }
        if (changedAt < 0L) {
            changedAt = nowMs;
            scene.lookAgain(); // what was sharp before does not count
        }
        if (panned && sharp) {
            // Looking around in one room needs no new focus, and every search would be seen
            Boolean good = scene.looksSharp();
            if (good == null) return Action.NONE;
            if (good) {
                hold(true, scene, nowMs);
                return Action.ACCEPT;
            }
        }
        if (scene.isResting()) return force(nowMs);
        if (nowMs - changedAt < KEEPS_MOVING_MS) return Action.NONE;
        reset(nowMs);
        mustSearch = true;
        return Action.RELEASE;
    }

    private Action following(int state, boolean locked, SceneWatch scene, long time, long nowMs) {
        boolean settled = scene.isSettled();
        if (state == SEARCHING) searched = true;
        if (state != FOCUSED) {
            calmSince = -1L;
        } else if (calmSince < 0L) {
            calmSince = nowMs;
        }
        // "Focused" without having searched only means that the camera has not noticed yet
        if (mustSearch && !searched) {
            boolean due = time > OWN_START_MS && settled || time > LONGEST_WAIT_MS;
            return due ? force(nowMs) : Action.NONE;
        }
        if (state == SEARCHING) {
            // While things still move the camera should keep following them
            return settled && !locked || time > LONGEST_WAIT_MS ? finish(nowMs) : Action.NONE;
        }
        if (state == FOCUSED) {
            long calm = nowMs - calmSince;
            return locked || calm >= (settled ? CALM_MS : CALM_WHILE_MOVING_MS) ? finish(nowMs) : Action.NONE;
        }
        if (state == UNFOCUSED && (settled || time > LONGEST_WAIT_MS)) return force(nowMs);
        return Action.NONE;
    }

    private Action finish(long nowMs) {
        enter(Phase.FINISHING, nowMs);
        return Action.FINISH;
    }

    private Action force(long nowMs) {
        enter(Phase.FORCED, nowMs);
        forced = true;
        started = false;
        return Action.FORCE;
    }

    private void hold(boolean isSharp, SceneWatch scene, long nowMs) {
        enter(Phase.HELD, nowMs);
        sharp = isSharp;
        changedAt = -1L;
        scene.begin();
    }
}
