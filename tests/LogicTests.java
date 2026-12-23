import android.util.Size;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import id.ginkgo.cinezoom.media.pano.PanoramaStitcher;
import id.ginkgo.cinezoom.model.*;
import id.ginkgo.cinezoom.segmentation.*;

/** Plain JVM tests for the parts that do not need a phone. Run with tests/run.sh. */
public final class LogicTests {
    private static int checks = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) {
        ginkgoKeepsItsLenses();
        flagshipWithSeparateLenses();
        logicalMultiCameraZoomsWithoutSwapping();
        depthSensorIsNotAMacro();
        zoomHandoffHasHysteresis();
        coordinatesMatchTheOriginalMapping();
        orientationFollowsTheDevice();
        videoFormatRules();
        maskKeepsTheChosenPeople();
        segmenterPrefersTapThenPeopleThenObject();
        regionsMapBackToTheFrame();
        faceOutputIsDecoded();
        cropsAreUndone();
        tapsAreReplayedByTime();
        panoramaIsStitched();
        exposuresBlend();
        tapFocusIsReleased();

        System.out.println(checks + " checks, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) failures.add(name);
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.011f;
    }

    private static LensSpec back(String id, float focal, float sw, float sh, float mp, float diopters) {
        return new LensSpec(id, false, focal, sw, sh, mp, diopters, true);
    }

    private static LensSpec front(String id) {
        return new LensSpec(id, true, 3.5f, 5.2f, 3.9f, 13f, 0f, true);
    }

    private static String id(LensSpec s) {
        return s == null ? "-" : s.id;
    }

    // Redmi Note 8: main 0, depth 20, ultrawide 21, macro 22
    private static void ginkgoKeepsItsLenses() {
        DeviceQuirks quirks = DeviceQuirks.forDevice("Xiaomi", "ginkgo");
        LensClassifier.Result r = LensClassifier.classify(Arrays.asList(
                back("0", 4.74f, 6.4f, 4.8f, 48f, 10f), front("1"),
                back("20", 1.75f, 2.8f, 2.1f, 2f, 0f), back("21", 1.77f, 4.6f, 3.4f, 8f, 0f),
                back("22", 1.75f, 2.8f, 2.1f, 2f, 0f)), quirks);
        check("ginkgo roles", id(r.main).equals("0") && id(r.ultrawide).equals("21")
                && id(r.macro).equals("22") && r.tele == null && id(r.front).equals("1"));
        check("ginkgo keeps the 0.6x label", near(r.ultrawideZoom, 0.6f));
        ZoomPlan plan = ZoomPlan.rear(1f, 8f, r.ultrawideZoom, 0f, 0f, 0f);
        check("ginkgo presets unchanged", Arrays.equals(plan.presets(), new float[]{0.6f, 1f, 2f}));
        check("ginkgo zoom range unchanged", near(plan.min, 0.6f) && near(plan.max, 8f));
    }

    private static void flagshipWithSeparateLenses() {
        DeviceQuirks quirks = DeviceQuirks.forDevice("Acme", "flagship");
        LensClassifier.Result r = LensClassifier.classify(Arrays.asList(
                back("0", 5.6f, 8.0f, 6.0f, 50f, 10f), front("1"),
                back("2", 2.2f, 5.6f, 4.2f, 12f, 33f), back("3", 9.0f, 4.0f, 3.0f, 10f, 2f),
                back("4", 19.0f, 4.0f, 3.0f, 10f, 1f)), quirks);
        check("flagship roles", id(r.ultrawide).equals("2") && id(r.tele).equals("3") && id(r.main).equals("0"));
        check("tele zoom about 3.2x", r.teleZoom > 2.8f && r.teleZoom < 3.6f);
        check("ultrawide zoom about 0.6x", r.ultrawideZoom > 0.4f && r.ultrawideZoom < 0.7f);
        ZoomPlan plan = ZoomPlan.rear(1f, 8f, r.ultrawideZoom, r.teleZoom, 4f, 0f);
        float[] p = plan.presets();
        check("tele gets a preset button", p.length == 4 && near(p[3], r.teleZoom));
        check("tele local zoom starts at 1x", near(plan.localZoom(LensRole.TELEPHOTO, r.teleZoom), 1f));
        check("max zoom reaches tele range", plan.max > 8f);
    }

    private static void logicalMultiCameraZoomsWithoutSwapping() {
        ZoomPlan plan = ZoomPlan.rear(0.6f, 8f, 0f, 0f, 0f, 3f);
        check("logical range starts below 1x", near(plan.min, 0.6f));
        check("logical local zoom passes through", near(plan.localZoom(LensRole.MAIN, 0.6f), 0.6f));
        check("logical never switches lens", ZoomLensSelector.select(plan, LensRole.MAIN, 0.6f, 0.6f) == LensRole.MAIN
                && ZoomLensSelector.select(plan, LensRole.MAIN, 5f, 5f) == LensRole.MAIN);
        check("optical tele shown as preset", near(plan.presets()[plan.presets().length - 1], 3f));
    }

    private static void depthSensorIsNotAMacro() {
        LensClassifier.Result r = LensClassifier.classify(Arrays.asList(
                back("0", 4.7f, 6.4f, 4.8f, 48f, 10f), back("2", 1.8f, 2.8f, 2.1f, 2f, 0f)),
                DeviceQuirks.forDevice("Acme", "budget"));
        check("fixed-focus 2MP is left alone", r.macro == null && r.ultrawide == null && r.tele == null);
        r = LensClassifier.classify(Arrays.asList(
                back("0", 4.7f, 6.4f, 4.8f, 48f, 10f), back("3", 1.8f, 2.8f, 2.1f, 5f, 25f)),
                DeviceQuirks.forDevice("Acme", "budget"));
        check("close focusing 5MP is a macro", id(r.macro).equals("3"));
        r = LensClassifier.classify(Collections.singletonList(front("1")), DeviceQuirks.forDevice("a", "b"));
        check("front only device has no back main", r.main == null && r.front != null);
    }

    private static void zoomHandoffHasHysteresis() {
        ZoomPlan plan = ZoomPlan.rear(1f, 8f, 0.6f, 3f, 8f, 0f);
        check("stays wide at 0.97x", ZoomLensSelector.select(plan, LensRole.ULTRAWIDE, 0.97f, 0.97f) == LensRole.ULTRAWIDE);
        check("leaves wide at 1x", ZoomLensSelector.select(plan, LensRole.ULTRAWIDE, 1.0f, 1.0f) == LensRole.MAIN);
        check("stays main at 0.97x", ZoomLensSelector.select(plan, LensRole.MAIN, 0.97f, 0.97f) == LensRole.MAIN);
        check("goes wide below 0.94x", ZoomLensSelector.select(plan, LensRole.MAIN, 0.9f, 0.9f) == LensRole.ULTRAWIDE);
        check("tele at its base", ZoomLensSelector.select(plan, LensRole.MAIN, 3f, 3f) == LensRole.TELEPHOTO);
        check("tele held just below base", ZoomLensSelector.select(plan, LensRole.TELEPHOTO, 2.85f, 2.85f) == LensRole.TELEPHOTO);
        check("tele released", ZoomLensSelector.select(plan, LensRole.TELEPHOTO, 2.5f, 2.5f) == LensRole.MAIN);
    }

    private static void coordinatesMatchTheOriginalMapping() {
        for (float x = 0.1f; x < 1f; x += 0.2f) {
            for (float y = 0.15f; y < 1f; y += 0.2f) {
                float[] b = CoordinateMapper.previewToSensor(x, y, 90, false);
                check("back tap", near(b[0], y) && near(b[1], 1f - x));
                float[] f = CoordinateMapper.previewToSensor(x, y, 270, true);
                check("front tap", near(f[0], 1f - y) && near(f[1], 1f - x));
                for (int o : new int[]{0, 90, 180, 270}) {
                    for (boolean m : new boolean[]{false, true}) {
                        float[] s = CoordinateMapper.previewToSensor(x, y, o, m);
                        float[] p = CoordinateMapper.sensorToPreview(s[0], s[1], o, m);
                        check("round trip " + o + " " + m, near(p[0], x) && near(p[1], y));
                    }
                }
            }
        }
    }

    private static void orientationFollowsTheDevice() {
        DeviceQuirks ginkgo = DeviceQuirks.forDevice("Xiaomi", "ginkgo");
        DeviceQuirks other = DeviceQuirks.forDevice("Google", "panther");
        for (int rot : new int[]{0, 90, 180, 270}) {
            check("ginkgo back as before", OrientationMath.jpegOrientation(90, rot, false, ginkgo) == (90 + rot) % 360);
            check("ginkgo front as before", OrientationMath.jpegOrientation(270, rot, true, ginkgo) == (270 + rot) % 360);
            check("standard front", OrientationMath.jpegOrientation(270, rot, true, other) == (270 - rot + 360) % 360);
        }
        check("ginkgo mirror off flips", OrientationMath.needsMirrorFlip(false, ginkgo));
        check("ginkgo mirror on keeps", !OrientationMath.needsMirrorFlip(true, ginkgo));
        check("standard mirror on flips", OrientationMath.needsMirrorFlip(true, other));
        check("standard mirror off keeps", !OrientationMath.needsMirrorFlip(false, other));
    }

    private static CameraProfile profile(String id, boolean fourK, boolean sixty, float maxZoom) {
        CameraProfile.Builder b = new CameraProfile.Builder();
        b.cameraId = id;
        b.supports4KVideo = fourK;
        b.supports60Fps = sixty;
        b.maxZoomRatio = maxZoom;
        b.bestPhoto12Mp = new Size(4000, 3000);
        return b.build();
    }

    private static void videoFormatRules() {
        final int[] res = {AppSettings.RES_1080P};
        final int[] fps = {AppSettings.FPS_60};
        CameraState state = new CameraState(new VideoPreferences() {
            public int getVideoResolution() { return res[0]; }
            public int getVideoFps() { return fps[0]; }
        });
        state.setCameras(new DeviceCameras(profile("0", true, true, 8f), null, null, null,
                profile("1", false, false, 4f), 0f, 0f, null));
        check("1080p60", state.effectiveVideoFps() == 60 && !state.isEffective4K());
        res[0] = AppSettings.RES_4K;
        check("4K caps at 30", state.isEffective4K() && state.effectiveVideoFps() == 30 && state.useGpuZoomOnMain());
        state.setMode(CaptureMode.PHOTO);
        check("photo is not 4K video", !state.isEffective4K());
        state.setMode(CaptureMode.VIDEO);
        state.flipCamera();
        check("front without 4K", !state.isEffective4K() && state.selectedProfile().cameraId.equals("1"));
        state.setMode(CaptureMode.MACRO);
        check("macro returns to the back camera", !state.isFront() && state.selectedProfile().cameraId.equals("0"));
        check("macro fallback has no own lens", !state.usesMacroLens());
        check("megapixels", CameraProfile.megapixels(new Size(4000, 3000)) == 12
                && CameraProfile.megapixels(new Size(8000, 6000)) == 48);
    }

    private static void fill(float[] plane, int w, int x0, int y0, int x1, int y1) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) plane[y * w + x] = 1f;
        }
    }

    private static void maskKeepsTheChosenPeople() {
        int w = 128;
        float[] prob = new float[w * w];
        fill(prob, w, 10, 30, 50, 120);   // big person
        fill(prob, w, 70, 40, 100, 110);  // friend of similar size
        fill(prob, w, 115, 5, 120, 10);   // speck
        MaskOps.keepSubjects(prob, w, w, 0.5f, -1f, -1f);
        check("people of similar size stay", prob[60 * w + 30] > 0f && prob[60 * w + 80] > 0f);
        check("specks are removed", prob[7 * w + 117] == 0f);
    }

    private static final class FakePeople implements ProbabilityModel {
        float[] answer = new float[64 * 64];
        public int size() { return 64; }
        public float[] predict(int[] argb) { return answer.clone(); }
    }

    private static final class FakeObjects implements ObjectModel {
        boolean nothing = false;
        float lastX = -1f, lastY = -1f;
        public int size() { return 64; }
        /** A small square object around whatever point it is given. */
        public float[] segment(int[] argb, float x, float y) {
            lastX = x;
            lastY = y;
            float[] out = new float[64 * 64];
            if (!nothing) {
                int cx = (int) (x * 64), cy = (int) (y * 64);
                fill(out, 64, Math.max(0, cx - 10), Math.max(0, cy - 10), Math.min(64, cx + 10), Math.min(64, cy + 10));
            }
            return out;
        }
    }

    private static void segmenterPrefersTapThenPeopleThenObject() {
        int w = 64, h = 128;
        int[] image = new int[w * h];
        Arrays.fill(image, 0xFF808080);
        FakePeople people = new FakePeople();
        FakeObjects objects = new FakeObjects();
        SceneSegmenter segmenter = new SceneSegmenter(people, null, objects, false);
        float[] out = new float[w * h];

        check("central object without people", segmenter.segment(image, w, h, null, w, h, out).found);
        check("middle stays sharp", out[64 * w + 32] < 0.1f);
        check("corner is blurred", out[2 * w + 2] > 0.9f);

        objects.nothing = true;
        segmenter.reset();
        check("empty scene is not blurred", !segmenter.segment(image, w, h, null, w, h, out).found);

        objects.nothing = false;
        segmenter.reset();
        SceneSegmenter.Target tap = SceneSegmenter.Target.tapAt(0.25f, 0.8f);
        check("tapped object found", segmenter.segment(image, w, h, tap, w, h, out).found);
        check("tapped spot is sharp", out[(int) (0.8f * h) * w + 16] < 0.1f);
        check("middle blurred after tap", out[64 * w + 32] > 0.9f);
        objects.nothing = true;
        check("tapped object survives a lost frame", segmenter.segment(image, w, h, tap, w, h, out).found);
        for (int i = 0; i < 8; i++) segmenter.segment(image, w, h, tap, w, h, out);
        check("tapped object given up eventually", !segmenter.segment(image, w, h, tap, w, h, out).found);

        fill(people.answer, 64, 8, 8, 56, 56);
        segmenter.reset();
        check("people win over the central object", segmenter.segment(image, w, h, null, w, h, out).found);
    }

    private static void regionsMapBackToTheFrame() {
        float[] prob = new float[16 * 16];
        fill(prob, 16, 0, 0, 16, 16);
        float[] plane = new float[40 * 80];
        new Region(0f, 40f, 40f).paste(prob, 16, plane, 40, 80, 40, 80);
        check("region covers its square", plane[60 * 40 + 20] > 0.9f && plane[41 * 40 + 1] > 0.9f);
        check("region leaves the rest", plane[10 * 40 + 20] == 0f);
        int[] frame = new int[40 * 80];
        Arrays.fill(frame, 0xFF102030);
        int[] view = new Region(-10f, 0f, 60f).sample(frame, 40, 80, 12);
        check("outside the frame is black", view[0] == 0 && view[6 * 12 + 6] == 0xFF102030);
    }

    private static void faceOutputIsDecoded() {
        float[] boxes = new float[48 * 48 * 16];
        float[] logits = new float[48 * 48];
        Arrays.fill(logits, -20f);
        int anchor = 30 * 48 + 10;
        logits[anchor] = 5f;
        logits[anchor + 1] = 3f; // neighbour reporting the same face
        boxes[anchor * 16 + 2] = 24f;
        boxes[anchor * 16 + 3] = 24f;
        boxes[(anchor + 1) * 16] = -4f;
        boxes[(anchor + 1) * 16 + 2] = 24f;
        boxes[(anchor + 1) * 16 + 3] = 24f;
        List<FaceBox> faces = BlazeFace.decode(boxes, logits);
        check("one face from two anchors", faces.size() == 1);
        check("face position", near(faces.get(0).x, 10.5f / 48) && near(faces.get(0).y, 30.5f / 48)
                && near(faces.get(0).width, 0.125f));
    }

    private static void cropsAreUndone() {
        float[] p = CoordinateMapper.cropToFull(1f, 0.5f, 9f / 19.5f, 9f / 16f);
        check("tall screen edge is inside the stream", near(p[0], 0.5f + 0.5f * 16f / 19.5f) && near(p[1], 0.5f));
        float[] q = CoordinateMapper.fullToCrop(p[0], p[1], 9f / 19.5f, 9f / 16f);
        check("crop round trip", near(q[0], 1f) && near(q[1], 0.5f));
    }

    private static void tapFocusIsReleased() {
        float none = Float.NaN;
        check("holds right after the tap", !TapFocusPolicy.shouldRelease(500, 1f, 3f, false));
        check("holds while the phone is still", !TapFocusPolicy.shouldRelease(5000, 0.05f, 0.3f, false));
        check("lets go when the phone turns", TapFocusPolicy.shouldRelease(2000, 0.4f, 0f, false));
        check("lets go when the light changes", TapFocusPolicy.shouldRelease(2000, 0f, -2f, true));
        check("keeps focus through a steady video", !TapFocusPolicy.shouldRelease(60_000, 0.05f, 0f, true));
        check("without gyroscope it times out", TapFocusPolicy.shouldRelease(7000, none, 0f, false)
                && !TapFocusPolicy.shouldRelease(7000, none, 0f, true));
    }

    private static void exposuresBlend() {
        int dark = 0xFF000000, grey = 0xFF808080, white = 0xFFFFFFFF, red = 0xFFFF0000, blue = 0xFF0000FF;
        check("average", ExposureBlend.AVERAGE.mix(dark, white) == 0xFF808080);
        check("additive keeps the other in shadows", ExposureBlend.ADDITIVE.mix(dark, grey) == grey);
        check("additive never clips past white", ExposureBlend.ADDITIVE.mix(white, grey) == white);
        check("bright per channel", ExposureBlend.BRIGHT.mix(red, blue) == 0xFFFF00FF);
        check("dark per channel", ExposureBlend.DARK.mix(red, blue) == dark);
    }

    /** A textured scene swept sideways in 7 pixel steps, in both directions. */
    private static void panoramaIsStitched() {
        int worldW = 1400, frameW = 320, frameH = 480;
        java.util.Random random = new java.util.Random(7);
        int[] blocks = new int[(worldW / 16 + 1) * (frameH / 16 + 1)];
        for (int i = 0; i < blocks.length; i++) blocks[i] = random.nextInt(256);
        for (int dir : new int[]{1, -1}) {
            // a very long focal length makes turning the same as sliding
            PanoramaStitcher stitcher = new PanoramaStitcher(frameW, frameH, 40000f, 3000);
            int[] frame = new int[frameW * frameH];
            for (int step = 0; step <= 60; step++) {
                int left = dir > 0 ? step * 14 : worldW - frameW - step * 14;
                for (int y = 0; y < frameH; y++) {
                    for (int x = 0; x < frameW; x++) {
                        int v = blocks[(y / 16) * (worldW / 16 + 1) + (left + x) / 16];
                        frame[y * frameW + x] = 0xFF000000 | v * 0x010101;
                    }
                }
                stitcher.add(frame, Float.NaN);
            }
            PanoramaStitcher.Image image = stitcher.finish();
            check("panorama made, direction " + dir, image != null && stitcher.direction() == dir);
            check("panorama width " + dir, image != null && Math.abs(image.width - (frameW + 840)) < 40);
        }
        check("one frame is not a panorama", new PanoramaStitcher(frameW, frameH, 500f, 2000).finish() == null);
    }

    private static void tapsAreReplayedByTime() {
        TapTrack track = new TapTrack();
        SubjectState subject = new SubjectState();
        track.add(0L, subject);
        subject.selectByTap(0.2f, 0.7f);
        track.add(2_000_000L, subject);
        check("before the tap", !track.at(1_000_000L).tapped);
        check("after the tap", track.at(3_000_000L).tapped && near(track.at(3_000_000L).x, 0.2f));
    }
}
