package id.ginkgo.cinezoom.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Which object the user had tapped at each moment of a recording, so that the finishing
 * pass can keep the same thing sharp. Positions are in viewfinder coordinates.
 */
public final class TapTrack {
    public static final class Point {
        public final long timeUs;
        public final boolean tapped;
        public final float x, y;

        Point(long timeUs, boolean tapped, float x, float y) {
            this.timeUs = timeUs;
            this.tapped = tapped;
            this.x = x;
            this.y = y;
        }
    }

    private final List<Point> points = new ArrayList<>();

    public synchronized void add(long timeUs, SubjectState subject) {
        points.add(new Point(Math.max(0, timeUs), subject.isManual(), subject.x(), subject.y()));
    }

    /** The state in force at a time of the video, or null before anything was noted. */
    public synchronized Point at(long timeUs) {
        Point current = null;
        for (Point p : points) {
            if (p.timeUs > timeUs) break;
            current = p;
        }
        return current;
    }
}
