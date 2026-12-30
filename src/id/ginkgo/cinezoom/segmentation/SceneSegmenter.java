package id.ginkgo.cinezoom.segmentation;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides what stays sharp in one stream of frames (viewfinder, photo or video file):
 * <ol>
 *   <li>a tapped object of any kind, followed from frame to frame;</li>
 *   <li>otherwise the people, found through their faces so small or low ones count too;</li>
 *   <li>otherwise the object in the middle of the frame.</li>
 * </ol>
 * One instance per stream: it remembers what it saw. Not thread safe.
 */
public final class SceneSegmenter {
    private static final float MIN_PERSON_AREA = 0.004f;
    private static final float MIN_OBJECT_AREA = 0.01f;
    private static final float MAX_AUTO_OBJECT_AREA = 0.6f;
    /** Frames a tapped object may go missing before it is given up. */
    private static final int PATIENCE = 6;
    /** Size the color segmenter was tuned for. */
    private static final int COLOR_W = 96;
    private static final int COLOR_H = 128;

    /** What the user or the camera says about the subject, in normalized frame coordinates. */
    public static final class Target {
        public final boolean tap;
        /** A face reported by the camera; only needed when the face model is unavailable. */
        public final boolean face;
        public final float x, y, width, height;

        public Target(boolean tap, boolean face, float x, float y, float width, float height) {
            this.tap = tap;
            this.face = face;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        public static Target none() {
            return new Target(false, false, 0.5f, 0.45f, 0.28f, 0.24f);
        }

        public static Target tapAt(float x, float y) {
            return new Target(true, false, x, y, 0.28f, 0.24f);
        }
    }

    public static final class Result {
        public final boolean found;
        /** The main face, or null. */
        public final FaceBox face;
        /** The slow any-object model was needed for this frame. */
        public final boolean usedObjectModel;

        Result(boolean found, FaceBox face, boolean usedObjectModel) {
            this.found = found;
            this.face = face;
            this.usedObjectModel = usedObjectModel;
        }
    }

    private final ProbabilityModel person;
    private final FaceModel faceModel;
    private final ObjectModel object;
    /** Offline work: nothing is reused between frames and results are averaged with a mirror. */
    private final boolean thorough;

    private float[] previous;
    private boolean hasPrevious;
    private float pointX = -1f, pointY = -1f;
    private float tapX = -1f, tapY = -1f;
    private boolean wideObjectView;
    private int misses;
    private List<FaceBox> faces = new ArrayList<>();
    private int frame;

    public SceneSegmenter(ProbabilityModel person, FaceModel faceModel, ObjectModel object, boolean thorough) {
        this.person = person;
        this.faceModel = faceModel;
        this.object = object;
        this.thorough = thorough;
    }

    public void reset() {
        hasPrevious = false;
        pointX = pointY = tapX = tapY = -1f;
        wideObjectView = false;
        misses = 0;
        faces = new ArrayList<>();
        frame = 0;
    }

    /**
     * @param argb       upright frame
     * @param target     tap or camera face; may be null
     * @param background receives {@code maskW * maskH} values: 0 sharp, 1 blurred
     */
    public Result segment(int[] argb, int w, int h, Target target, int maskW, int maskH, float[] background) {
        if (target == null) target = Target.none();
        float[] subject = new float[maskW * maskH];
        FaceBox face = null;
        boolean found;
        boolean usedObject = false;
        if (person == null) {
            found = byColor(argb, w, h, target, subject, maskW, maskH);
        } else if (target.tap && object != null) {
            found = tappedObject(argb, w, h, target, subject, maskW, maskH);
            usedObject = true;
        } else {
            tapX = tapY = -1f;
            if (faceModel != null && (thorough || (frame & 1) == 0)) faces = findFaces(argb, w, h);
            face = mainFace();
            found = people(argb, w, h, face, subject, maskW, maskH);
            if (face != null && found) {
                pointX = pointY = -1f;
            } else if (object != null) {
                found = prominentObject(argb, w, h, found, subject, maskW, maskH);
                usedObject = true;
            }
        }
        frame++;
        if (!found) {
            hasPrevious = false;
            return new Result(false, face, usedObject);
        }
        refine(argb, w, h, subject, maskW, maskH, background);
        return new Result(true, face, usedObject);
    }

    // ==================== faces and people ====================

    /** Runs the face model on overlapping squares along the long side of the frame. */
    public List<FaceBox> findFaces(int[] argb, int w, int h) {
        List<FaceBox> found = new ArrayList<>();
        if (faceModel == null) return found;
        float side = Math.min(w, h);
        float extra = Math.max(w, h) - side;
        int count = extra < 1 ? 1 : (int) Math.ceil(extra / (side * 0.6f)) + 1;
        for (int i = 0; i < count; i++) {
            float offset = count == 1 ? 0f : extra * i / (count - 1);
            Region r = new Region(w > h ? offset : 0f, w > h ? 0f : offset, side);
            for (FaceBox f : faceModel.detect(r.sample(argb, w, h, faceModel.size()))) {
                add(found, new FaceBox((r.left + f.x * side) / w, (r.top + f.y * side) / h,
                        f.width * side / w, f.height * side / h, f.score));
            }
        }
        return found;
    }

    private static void add(List<FaceBox> list, FaceBox face) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).overlap(face) > 0.3f) {
                if (face.score > list.get(i).score) list.set(i, face);
                return;
            }
        }
        list.add(face);
    }

    /** The largest face is taken as the one the picture is about. */
    private FaceBox mainFace() {
        FaceBox best = null;
        for (FaceBox f : faces) {
            if (best == null || f.width * f.height > best.width * best.height) best = f;
        }
        return best;
    }

    /** Windows that hold the body belonging to each face, or the whole frame without faces. */
    private List<Region> peopleRegions(int w, int h) {
        List<Region> regions = new ArrayList<>();
        float limit = Math.min(w, h);
        if (faces.isEmpty()) {
            if (Math.max(w, h) <= limit * 1.25f) {
                regions.add(Region.around(w / 2f, h / 2f, Math.max(w, h), w, h));
            } else if (h > w) {
                regions.add(new Region(0f, 0f, limit));
                regions.add(new Region(0f, h - limit, limit));
            } else {
                regions.add(new Region(0f, 0f, limit));
                regions.add(new Region(w - limit, 0f, limit));
            }
            return regions;
        }
        for (int i = 0; i < Math.min(3, faces.size()); i++) {
            FaceBox f = faces.get(i);
            float fw = f.width * w;
            float fh = f.height * h;
            float side = Math.min(limit, Math.max(12f * fw, 8f * fh));
            float left = Region.place(f.x * w - side / 2, side, w);
            float top = Region.place(f.y * h - 1.8f * fh, side, h);
            float bottom = Math.min(h, f.y * h + 10f * fh);
            addRegion(regions, new Region(left, top, side));
            if (bottom > top + side * 1.1f) addRegion(regions, new Region(left, bottom - side, side));
        }
        return regions;
    }

    private static void addRegion(List<Region> regions, Region r) {
        for (Region o : regions) {
            float tolerance = 0.2f * r.side;
            if (Math.abs(o.left - r.left) < tolerance && Math.abs(o.top - r.top) < tolerance
                    && Math.abs(o.side - r.side) < tolerance) {
                return;
            }
        }
        regions.add(r);
    }

    private boolean people(int[] argb, int w, int h, FaceBox face, float[] subject, int maskW, int maskH) {
        int size = person.size();
        for (Region region : peopleRegions(w, h)) {
            int[] view = region.sample(argb, w, h, size);
            float[] prob = person.predict(view);
            if (prob == null) continue;
            if (thorough) averageWithMirror(view, prob, size);
            region.paste(prob, size, subject, maskW, maskH, w, h);
        }
        int kept = MaskOps.keepSubjects(subject, maskW, maskH, 0.5f,
                face != null ? face.x : -1f, face != null ? face.y : -1f);
        return kept >= maskW * maskH * MIN_PERSON_AREA;
    }

    private void averageWithMirror(int[] view, float[] prob, int size) {
        int[] mirrored = new int[view.length];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) mirrored[y * size + x] = view[y * size + size - 1 - x];
        }
        float[] other = person.predict(mirrored);
        if (other == null) return;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = y * size + x;
                prob[i] = (prob[i] + other[y * size + size - 1 - x]) / 2f;
            }
        }
    }

    // ==================== objects ====================

    private boolean tappedObject(int[] argb, int w, int h, Target target, float[] subject, int maskW, int maskH) {
        if (target.x != tapX || target.y != tapY) {
            tapX = pointX = target.x;
            tapY = pointY = target.y;
            wideObjectView = false;
            hasPrevious = false;
            misses = 0;
        }
        if (objectAt(argb, w, h, pointX, pointY, subject, maskW, maskH) >= MIN_OBJECT_AREA) {
            misses = 0;
            follow(subject, maskW, maskH);
            return true;
        }
        // Ride out a few bad frames on the last good matte
        if (hasPrevious && ++misses <= PATIENCE) {
            System.arraycopy(previous, 0, subject, 0, subject.length);
            return true;
        }
        return false;
    }

    /**
     * Without a face the person model is only a hint: it also fires on food or furniture. The
     * object model then cuts out whatever really is there, starting from that hint or from the
     * middle of the frame, and keeps following it.
     *
     * @param hinted {@code subject} holds what the person model saw
     */
    private boolean prominentObject(int[] argb, int w, int h, boolean hinted, float[] subject,
                                    int maskW, int maskH) {
        float[] hint = hinted ? subject.clone() : null;
        float x = 0.5f;
        float y = 0.5f;
        if (pointX >= 0f) {
            x = pointX;
            y = pointY;
        } else if (hinted && follow(hint, maskW, maskH)) {
            x = pointX;
            y = pointY;
        }
        float area = objectAt(argb, w, h, x, y, subject, maskW, maskH);
        // Nearly the whole view means a wall or the sky, not an object
        if (area >= MIN_OBJECT_AREA && area <= MAX_AUTO_OBJECT_AREA) {
            follow(subject, maskW, maskH);
            return true;
        }
        pointX = pointY = -1f;
        wideObjectView = false;
        // A large, certain silhouette is still a person, e.g. seen from behind
        if (hinted && confidentlyLarge(hint)) {
            System.arraycopy(hint, 0, subject, 0, hint.length);
            return true;
        }
        return false;
    }

    private static boolean confidentlyLarge(float[] mask) {
        float sum = 0f;
        int count = 0;
        for (float v : mask) {
            if (v < 0.5f) continue;
            sum += v;
            count++;
        }
        return count > mask.length * 0.08f && sum / count > 0.9f;
    }

    /** @return share of the frame the object covers. */
    private float objectAt(int[] argb, int w, int h, float x, float y, float[] subject, int maskW, int maskH) {
        int size = object.size();
        Region region = wideObjectView
                ? Region.around(w / 2f, h / 2f, Math.max(w, h), w, h)
                : Region.around(x * w, y * h, Math.min(w, h), w, h);
        float u = (x * w - region.left) / region.side;
        float v = (y * h - region.top) / region.side;
        float[] prob = object.segment(region.sample(argb, w, h, size), u, v);
        java.util.Arrays.fill(subject, 0f);
        if (prob == null) return 0f;
        region.paste(prob, size, subject, maskW, maskH, w, h);
        // An object cut off by the window needs the wider view next time
        if (!wideObjectView) wideObjectView = cutOff(prob, size, region, w, h);
        int kept = MaskOps.keepSubjects(subject, maskW, maskH, 0.5f, x, y);
        return kept / (float) (maskW * maskH);
    }

    private static boolean cutOff(float[] prob, int size, Region r, int w, int h) {
        int top = 0, bottom = 0, left = 0, right = 0;
        for (int i = 0; i < size; i++) {
            if (prob[i] > 0.5f) top++;
            if (prob[(size - 1) * size + i] > 0.5f) bottom++;
            if (prob[i * size] > 0.5f) left++;
            if (prob[i * size + size - 1] > 0.5f) right++;
        }
        int some = size / 16;
        return (top > some && r.top > 1) || (bottom > some && r.top + r.side < h - 1)
                || (left > some && r.left > 1) || (right > some && r.left + r.side < w - 1);
    }

    /** Moves the tracking point to the middle of the object, staying on it. */
    private boolean follow(float[] subject, int maskW, int maskH) {
        float sx = 0, sy = 0, total = 0;
        for (int i = 0; i < subject.length; i++) {
            if (subject[i] < 0.5f) continue;
            sx += i % maskW;
            sy += i / maskW;
            total++;
        }
        if (total == 0) return false;
        float cx = sx / total;
        float cy = sy / total;
        float bestDistance = Float.MAX_VALUE;
        int best = 0;
        for (int i = 0; i < subject.length; i++) {
            if (subject[i] < 0.8f) continue;
            float dx = i % maskW - cx;
            float dy = i / maskW - cy;
            if (dx * dx + dy * dy < bestDistance) {
                bestDistance = dx * dx + dy * dy;
                best = i;
            }
        }
        if (bestDistance == Float.MAX_VALUE) return false;
        pointX = (best % maskW + 0.5f) / maskW;
        pointY = (best / maskW + 0.5f) / maskH;
        return true;
    }

    // ==================== output ====================

    private void refine(int[] argb, int w, int h, float[] subject, int maskW, int maskH, float[] background) {
        int n = maskW * maskH;
        if (previous == null || previous.length != n) {
            previous = new float[n];
            hasPrevious = false;
        }
        if (hasPrevious) {
            MaskOps.blendOverTime(previous, subject);
        } else {
            System.arraycopy(subject, 0, previous, 0, n);
        }
        hasPrevious = true;

        float[] guide = MaskOps.resize(MaskOps.luma(argb, w * h), w, h, maskW, maskH);
        float[] refined = new float[n];
        MaskOps.guidedFilter(guide, previous, refined, maskW, maskH, Math.max(2, maskW / 96), 0.002f);
        for (int i = 0; i < n; i++) background[i] = 1f - MaskOps.smoothstep(0.25f, 0.75f, refined[i]);
    }

    /** Without models: color and edge segmentation around the camera's face or the tap. */
    private boolean byColor(int[] argb, int w, int h, Target target, float[] subject, int maskW, int maskH) {
        int[] small = new int[COLOR_W * COLOR_H];
        for (int y = 0; y < COLOR_H; y++) {
            for (int x = 0; x < COLOR_W; x++) small[y * COLOR_W + x] = argb[y * h / COLOR_H * w + x * w / COLOR_W];
        }
        float[] blur = new float[COLOR_W * COLOR_H];
        if (!ColorSegmenter.computeMask(small, COLOR_W, COLOR_H, target.face, target.tap,
                target.x, target.y, target.width, target.height, blur)) {
            return false;
        }
        float[] scaled = MaskOps.resize(blur, COLOR_W, COLOR_H, maskW, maskH);
        for (int i = 0; i < scaled.length; i++) subject[i] = 1f - scaled[i];
        return true;
    }
}
