import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;

import id.ginkgo.cinezoom.gl.VideoStabilizer;
import id.ginkgo.cinezoom.gl.GyroCalibrator;
import id.ginkgo.cinezoom.media.burst.BurstMerger;
import id.ginkgo.cinezoom.model.ClipLayout;
import id.ginkgo.cinezoom.model.FocusKeeper;
import id.ginkgo.cinezoom.model.SceneWatch;
import id.ginkgo.cinezoom.media.burst.Picture;
import id.ginkgo.cinezoom.scan.CodeReader;
import id.ginkgo.cinezoom.scan.ScannedCode;
import android.util.Size;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import id.ginkgo.cinezoom.media.pano.PanoramaStitcher;
import id.ginkgo.cinezoom.model.*;
import id.ginkgo.cinezoom.segmentation.*;

/** Plain JVM tests for the parts that do not need a phone. Run with tests/run.sh. */
public final class LogicTests {
    private static int checks = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        ginkgoKeepsItsLenses();
        pocoX3NfcFindsHiddenUltrawide();
        hiddenLensesRespectListedAndLogicalMain();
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
        focusStaysCalm();
        videoIsSteadied();
        gyroIsCalibrated();
        burstIsMerged();
        clipHasTheShapeOfItsStill();
        codesAreRead();
        codesAreUnderstood();
        dualLensCapabilityIsReported();
        releaseInfoParsesGitHubUpdates();
        hdrBalanceProtectsHighlightsAndMatchesWb();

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

    // Poco X3 NFC (surya): listed 0/1, hidden 20 (13MP ultrawide), 21 (2MP macro), 22 (2MP depth)
    private static void pocoX3NfcFindsHiddenUltrawide() {
        DeviceQuirks quirks = DeviceQuirks.forDevice("Xiaomi", "POCO", "surya");
        check("surya trusts hidden ID 20", quirks.trustedHiddenIds.contains("20"));
        List<LensSpec> listed = Arrays.asList(
                back("0", 5.43f, 7.68f, 5.76f, 64f, 10f), front("1"));
        List<LensSpec> hidden = Arrays.asList(
                back("20", 1.95f, 4.7f, 3.5f, 13f, 0f),
                back("21", 1.77f, 2.8f, 2.1f, 2f, 25f),
                back("22", 1.77f, 2.8f, 2.1f, 2f, 0f));
        LensClassifier.Result r = LensClassifier.classifyWithHidden(
                listed, hidden, false, Collections.<String>emptySet(), quirks.trustedHiddenIds, quirks);
        check("surya finds ultrawide on ID 20", id(r.main).equals("0") && id(r.ultrawide).equals("20")
                && id(r.macro).equals("21") && id(r.front).equals("1"));
        check("surya ultrawide zoom is 0.6x", near(r.ultrawideZoom, 0.6f));
    }

    private static void hiddenLensesRespectListedAndLogicalMain() {
        DeviceQuirks generic = DeviceQuirks.forDevice("Samsung", "samsung", "a54x");
        // Non-Xiaomi phone with hidden physical UW and no native logical wide zoom
        List<LensSpec> listed = Arrays.asList(
                back("0", 5.4f, 7.6f, 5.7f, 50f, 10f), front("1"));
        List<LensSpec> hidden = Collections.singletonList(
                back("2", 1.9f, 4.6f, 3.4f, 12f, 0f));
        LensClassifier.Result openHidden = LensClassifier.classifyWithHidden(
                listed, hidden, false, Collections.<String>emptySet(), Collections.<String>emptySet(), generic);
        check("non-Xiaomi hidden physical UW detected", id(openHidden.ultrawide).equals("2"));

        // Logical multi-camera main already covers <1x natively: do not swap to its hidden child
        Set<String> phys = new HashSet<>(Collections.singletonList("2"));
        LensClassifier.Result logicalMain = LensClassifier.classifyWithHidden(
                listed, hidden, true, phys, Collections.<String>emptySet(), generic);
        check("logical main keeps native wide zoom over hidden child", logicalMain.ultrawide == null);

        // Listed ultrawide always beats a hidden ultrawide
        List<LensSpec> listedWithUw = Arrays.asList(
                back("0", 5.4f, 7.6f, 5.7f, 50f, 10f), front("1"),
                back("3", 2.1f, 4.6f, 3.4f, 12f, 0f));
        LensClassifier.Result preferListed = LensClassifier.classifyWithHidden(
                listedWithUw, hidden, false, Collections.<String>emptySet(), Collections.<String>emptySet(), generic);
        check("listed UW beats hidden UW", id(preferListed.ultrawide).equals("3"));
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
        final boolean[] dualCam = {false};
        CameraState state = new CameraState(new VideoPreferences() {
            public int getVideoResolution() { return res[0]; }
            public int getVideoFps() { return fps[0]; }
            @Override public boolean isDualCamEnabled() { return dualCam[0]; }
        });
        state.setCameras(new DeviceCameras(profile("0", true, true, 8f), profile("2", false, false, 4f), null, null,
                profile("1", false, false, 4f), 0.6f, 0f, null));
        check("1080p60", state.effectiveVideoFps() == 60 && !state.isEffective4K());
        res[0] = AppSettings.RES_4K;
        check("4K caps at 30", state.isEffective4K() && state.effectiveVideoFps() == 30 && state.useGpuZoomOnMain());
        state.setMode(CaptureMode.PHOTO);
        check("photo is not 4K video", !state.isEffective4K());
        state.setMode(CaptureMode.VIDEO);
        state.flipCamera();
        check("front without 4K", !state.isEffective4K() && state.selectedProfile().cameraId.equals("1"));
        dualCam[0] = true;
        check("dual cam blocked when HAL lacks front+rear concurrency",
                !state.supportsDualCam() && !state.isDualCamActive());
        state.setCameras(new DeviceCameras(profile("0", true, true, 8f), profile("2", false, false, 4f), null, null,
                profile("1", false, false, 4f), 0.6f, 0f, null, false, true));
        check("dual cam active in video when HAL supports front+rear",
                state.supportsDualCam() && state.isDualCamActive() && !state.isFront()
                        && state.selectedProfile().cameraId.equals("0"));
        check("dual cam keeps ultrawide zoom plan", state.zoomPlan().ultrawideZoom == 0.6f);
        check("dual cam caps 4K/60 to 1080p30", !state.isEffective4K() && state.effectiveVideoFps() == 30);
        fps[0] = AppSettings.FPS_24;
        check("dual cam allows 24fps", state.effectiveVideoFps() == 24);
        state.toggleDualCamSwap();
        check("dual cam swap toggles cleanly", state.isDualCamSwapped());
        state.setMode(CaptureMode.PHOTO);
        check("dual cam stays off in photo mode", !state.isDualCamActive() && !state.isDualCamSwapped());
        dualCam[0] = false;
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

    /**
     * Films a far point with a shaking phone and checks where the corrected picture shows it.
     *
     * @return movement on screen without and with the stabilizer
     */
    private static double[] film(boolean front, boolean mirrored, float focal) {
        VideoStabilizer stabilizer = new VideoStabilizer();
        VideoStabilizer.Optics optics = new VideoStabilizer.Optics();
        optics.setLens(focal, 16f / 9f);
        // As SurfaceTexture reports it: one flip normally, two when the stream is mirrored
        optics.setTextureMatrix(new float[]{0, -1, 0, 0, mirrored ? 1 : -1, 0, 0, 0}, front);
        double yaw = 0, before = 0, after = 0, lastPlain = 0, lastSteady = 0;
        double pitch = 0, lastPlainY = 0, lastSteadyY = 0;
        for (int i = 0; i < 2000; i++) {
            double t = i * 0.005;
            double yawRate = 0.10 * Math.cos(t * 11), pitchRate = 0.08 * Math.sin(t * 14);
            yaw += yawRate * 0.005;
            pitch += pitchRate * 0.005;
            stabilizer.addGyro((long) (t * 1e9) + 1, (float) pitchRate, (float) yawRate, 0f);
            if (i % 7 != 0 || i < 7) continue;
            // Turning left (yaw up) moves a scene right; a front camera looks the other way when tilted
            double x = Math.tan(yaw) * focal / 19.47 * (mirrored ? -1 : 1);
            double y = -Math.tan(pitch) * focal / 34.6 * (front ? -1 : 1);
            float[] m = stabilizer.frame((long) (t * 1e9) + 1, optics);
            double steadyX = x - m[2], steadyY = y - m[5];
            if (i > 400) {
                before += Math.hypot(x - lastPlain, y - lastPlainY);
                after += Math.hypot(steadyX - lastSteady, steadyY - lastSteadyY);
            }
            lastPlain = x;
            lastPlainY = y;
            lastSteady = steadyX;
            lastSteadyY = steadyY;
        }
        return new double[]{before, after};
    }

    private static void videoIsSteadied() {
        for (float focal : new float[]{13f, 26f}) {
            double[] rear = film(false, false, focal);
            check("rear camera is steadied, " + focal + " mm: " + rear[1] / rear[0], rear[1] < rear[0] * 0.15);
            double[] front = film(true, false, focal);
            check("front camera is steadied: " + front[1] / front[0], front[1] < front[0] * 0.15);
            double[] mirrored = film(true, true, focal);
            check("mirrored front camera is steadied: " + mirrored[1] / mirrored[0], mirrored[1] < mirrored[0] * 0.15);
        }
        VideoStabilizer turning = new VideoStabilizer();
        VideoStabilizer.Optics optics = new VideoStabilizer.Optics();
        boolean inside = true;
        java.util.Random random = new java.util.Random(4);
        float[] rate = new float[3];
        for (int i = 0; i < 4000; i++) { // wild movement must never show the edge of the picture
            for (int k = 0; k < 3; k++) rate[k] = rate[k] * 0.98f + (float) random.nextGaussian() * 0.5f;
            turning.addGyro(i * 5_000_000L + 1, rate[0], rate[1], rate[2]);
            if (i < 10 || i % 7 != 0) continue;
            float[] m = turning.frame(i * 5_000_000L + 1, optics);
            float half = 0.5f / VideoStabilizer.CROP;
            for (int corner = 0; corner < 4; corner++) {
                float x = (corner & 1) == 0 ? half : -half, y = (corner & 2) == 0 ? half : -half;
                inside &= Math.abs(m[0] * x + m[1] * y + m[2]) <= 0.5f && Math.abs(m[3] * x + m[4] * y + m[5]) <= 0.5f;
            }
        }
        check("the picture edge never shows", inside);
        check("no readings, no change", java.util.Arrays.equals(new VideoStabilizer().frame(1L, optics),
                VideoStabilizer.identity()));

        // Sudden 16mm -> 52mm jump (0.6x -> 2x) after tilting must stay inside crop and settle without oscillating
        VideoStabilizer zoomStab = new VideoStabilizer();
        VideoStabilizer.Optics zOpt = new VideoStabilizer.Optics();
        zOpt.setLens(16f, 16f / 9f);
        for (int i = 0; i < 80; i++) {
            long t = i * 5_000_000L + 1;
            zoomStab.addGyro(t, 0.35f, 0.25f, 0f);
            if (i % 7 == 0) zoomStab.frame(t, zOpt);
        }
        zOpt.setLens(52f, 16f / 9f);
        boolean jumpInside = true;
        float[] settledM = VideoStabilizer.identity();
        for (int i = 80; i < 240; i++) {
            long t = i * 5_000_000L + 1;
            zoomStab.addGyro(t, 0f, 0f, 0f);
            if (i % 7 == 0) {
                settledM = zoomStab.frame(t, zOpt);
                float half = 0.5f / VideoStabilizer.CROP;
                for (int corner = 0; corner < 4; corner++) {
                    float x = (corner & 1) == 0 ? half : -half, y = (corner & 2) == 0 ? half : -half;
                    jumpInside &= Math.abs(settledM[0] * x + settledM[1] * y + settledM[2]) <= 0.5f
                            && Math.abs(settledM[3] * x + settledM[4] * y + settledM[5]) <= 0.5f;
                }
            }
        }
        check("16mm -> 52mm EIS focal jump stays inside crop", jumpInside);
        check("16mm -> 52mm EIS settles calmly", Math.abs(settledM[2]) < 0.05f && Math.abs(settledM[5]) < 0.05f);
    }

    /** A camera's autofocus: how it behaves differs a lot between phones. */
    private static final class FakeLens {
        final boolean noticesChanges;
        double at = 0, goal = 0, subject = 0;
        boolean single, locked, searching;
        int state = FocusKeeper.FOCUSED;
        long started = -1, noticeAt = -1;
        double travelled = 0;

        FakeLens(boolean noticesChanges) {
            this.noticesChanges = noticesChanges;
        }

        void moveSubject(double diopters, long now) {
            subject = diopters;
            noticeAt = now + 150;
        }

        void obey(FocusKeeper.Action action, long now) {
            if (action == FocusKeeper.Action.RELEASE) {
                single = locked = searching = false;
                state = FocusKeeper.FOCUSED; // still believes in the old place
                noticeAt = now + 150;
            } else if (action == FocusKeeper.Action.FORCE) {
                single = true;
                locked = false;
                searching = true;
                state = FocusKeeper.RUNNING;
            } else if (action == FocusKeeper.Action.FINISH) {
                single = true;
                if (!searching) {
                    locked = true;
                    state = FocusKeeper.LOCKED_SHARP;
                }
            }
        }

        void frame(long now) {
            if (locked) return;
            boolean offTarget = Math.abs(at - subject) > 0.05;
            if (!searching && !single && offTarget && noticesChanges && now >= noticeAt) {
                searching = true;
                state = FocusKeeper.SEARCHING;
            }
            double before = at;
            if (searching) {
                at += Math.max(-0.35, Math.min(0.35, subject - at));
                if (Math.abs(at - subject) < 0.05) {
                    searching = false;
                    state = single ? FocusKeeper.LOCKED_SHARP : FocusKeeper.FOCUSED;
                    locked = single;
                }
            } else if (!single) {
                at = subject * 0 + at + 0.15 * Math.sin(now * 0.03); // fidgets while it is free
            }
            travelled += Math.abs(at - before);
        }
    }

    /** Fills a tiny picture; {@code hand} puts something bright into its middle. */
    private static byte[] smallPicture(boolean hand, double wobble) {
        byte[] small = new byte[SceneWatch.SMALL_W * SceneWatch.SMALL_H * 4];
        for (int y = 0, i = 0; y < SceneWatch.SMALL_H; y++) {
            for (int x = 0; x < SceneWatch.SMALL_W; x++, i += 4) {
                boolean in = hand && Math.abs(x - 14 - wobble) < 8 && Math.abs(y - 26) < 14;
                small[i] = small[i + 1] = small[i + 2] = (byte) (in ? 190 : 60 + (x * 7 + y * 5) % 40);
            }
        }
        return small;
    }

    private static void focusStaysCalm() {
        byte[] patch = new byte[SceneWatch.PATCH * SceneWatch.PATCH * 4];
        java.util.Random random = new java.util.Random(3);
        random.nextBytes(patch);
        for (boolean notices : new boolean[]{true, false}) {
            FakeLens lens = new FakeLens(notices);
            SceneWatch scene = new SceneWatch();
            FocusKeeper keeper = new FocusKeeper();
            double[] still = new double[1];
            long arrived = -1;
            boolean[] hand = {false};
            double idleTravel = 0;
            for (long t = 0; t < 40_000; t += 33) {
                if (t / 33 == 10_000 / 33) { // a hand comes into the picture and stops after 0.3 s
                    idleTravel = lens.travelled;
                    lens.moveSubject(3.5, t);
                    hand[0] = true;
                }
                double wobble = t >= 10_000 && t < 10_300 ? (10_300 - t) / 30.0 : 0;
                if (t / 33 % 2 == 0) scene.add(smallPicture(hand[0], wobble), t / 33 % 4 == 0 ? patch : null, (int) (t / 132 % 3), true);
                lens.frame(t);
                lens.obey(keeper.step(lens.state, false, 0.02f, false, 0.1f, scene, t), t);
                if (hand[0] && arrived < 0 && keeper.isHolding() && Math.abs(lens.at - 3.5) < 0.2) {
                    arrived = t;
                    still[0] = lens.travelled;
                }
            }
            String who = notices ? "attentive camera" : "sleepy camera";
            check(who + " fidgets only at the start: " + idleTravel, idleTravel < 2);
            check(who + " focuses on what comes in after " + (arrived - 10_000) + " ms", arrived > 0 && arrived < 10_950);
            check(who + " then stands still", arrived > 0 && lens.travelled - still[0] < 0.01);
        }

        SceneWatch scene = new SceneWatch();
        for (int i = 0; i < 5; i++) scene.add(smallPicture(false, 0), patch, i % 3, true);
        check("a quiet scene is settled", scene.isSettled() && !scene.hasChanged());
        scene.begin();
        for (int i = 0; i < 4; i++) scene.add(smallPicture(false, 0), patch, i % 3, true);
        for (int i = 0; i < 2; i++) scene.add(smallPicture(true, 0), patch, i % 3, true);
        float[] place = scene.placeOfChange();
        check("knows where something came in: " + place[0] + ", " + place[1], scene.hasPlaceOfChange()
                && Math.abs(place[0] - 0.4f) < 0.1f && Math.abs(place[1] - 0.6f) < 0.1f);

        // Turning the phone to something else in focus must not move the lens; to something soft it must
        for (boolean soft : new boolean[]{false, true}) {
            byte[] other = new byte[patch.length];
            for (int i = 0; i < other.length; i++) other[i] = (byte) (125 + 60 * Math.sin(i / 4 % 256 * 0.06));
            byte[] sharpOne = new byte[patch.length];
            for (int i = 0; i < sharpOne.length; i++) sharpOne[i] = (byte) (i / 4 % 256 / 12 % 2 == 0 ? 60 : 190);
            if (!soft) other = sharpOne;
            SceneWatch room = new SceneWatch();
            FocusKeeper steady = new FocusKeeper();
            steady.step(FocusKeeper.FOCUSED, true, 0f, false, 0f, room, 0);
            steady.step(FocusKeeper.LOCKED_SHARP, false, 0f, false, 0f, room, 33);
            for (int i = 0; i < 8; i++) room.add(smallPicture(false, 0), sharpOne, i % 3, true);
            FocusKeeper.Action last = FocusKeeper.Action.NONE;
            for (int i = 0; i < 8 && last == FocusKeeper.Action.NONE; i++) {
                room.add(smallPicture(true, 0), other, i % 3, true);
                last = steady.step(FocusKeeper.LOCKED_SHARP, false, 0.1f, true, 0f, room, 1000 + i * 66);
            }
            check((soft ? "searches after turning to something soft: " : "leaves the lens alone while looking around: ") + last,
                    last == (soft ? FocusKeeper.Action.FORCE : FocusKeeper.Action.ACCEPT));
        }

        FocusKeeper keeper = new FocusKeeper();
        check("a lock waits for the search", keeper.step(FocusKeeper.SEARCHING, true, 0f, false, 0f, new SceneWatch(), 100)
                == FocusKeeper.Action.NONE);
        check("and then holds", keeper.step(FocusKeeper.FOCUSED, true, 0f, false, 0f, new SceneWatch(), 200)
                == FocusKeeper.Action.FINISH);
        keeper.step(FocusKeeper.LOCKED_SHARP, true, 0f, false, 0f, new SceneWatch(), 233);
        check("a lock ignores movement", keeper.isHolding() && keeper.step(4, true, 2f, true, 3f, scene, 9_000)
                == FocusKeeper.Action.NONE);
        check("waits a moment for movement to end", keeper.step(4, false, 0.4f, false, 0f, new SceneWatch(), 9_100)
                == FocusKeeper.Action.NONE);
        check("then follows it", keeper.step(4, false, 0.4f, false, 0f, new SceneWatch(), 9_800) == FocusKeeper.Action.RELEASE);
    }

    /** Soft random blobs, detailed enough to recognise movement in. */
    private static double texture(double x, double y) {
        return 118 + 32 * Math.sin(x * 0.11 + 2 * Math.sin(y * 0.031)) + 28 * Math.sin(y * 0.093 + 1.7 * Math.sin(x * 0.043))
                + 18 * Math.sin(x * 0.37 + y * 0.29) + 12 * Math.sin(x * 0.021 - y * 0.017);
    }

    /** Random patches blended into each other, like the light and dark things in a room. */
    private static double scenery(double[] cells, double x, double y) {
        int i = (int) x, j = (int) y;
        double u = x - i, v = y - j;
        int at = j * 64 + i;
        return (cells[at] * (1 - u) + cells[at + 1] * u) * (1 - v) + (cells[at + 64] * (1 - u) + cells[at + 65] * u) * v;
    }

    private static void gyroIsCalibrated() {
        double[] cells = new double[64 * 64];
        java.util.Random random = new java.util.Random(9);
        for (int i = 0; i < cells.length; i++) cells[i] = 30 + random.nextInt(200);
        for (double[] truth : new double[][]{{0.012, 1, 1}, {-0.015, 1.15, 1}, {0.006, 1, -1}}) {
            VideoStabilizer stabilizer = new VideoStabilizer();
            VideoStabilizer.Optics optics = new VideoStabilizer.Optics();
            optics.setLens(26f, 16f / 9f);
            GyroCalibrator calibrator = new GyroCalibrator();
            int w = GyroCalibrator.WIDTH, h = GyroCalibrator.HEIGHT;
            byte[] rgba = new byte[w * h * 4];
            int gyro = 0;
            for (int f = 0; f < 120 && !calibrator.isReady(); f++) {
                double t = 0.3 + f / 30.0;
                for (; gyro * 0.005 < t + 0.06; gyro++) {
                    double s = gyro * 0.005 - 0.0025;
                    stabilizer.addGyro((long) (gyro * 0.005e9) + 1, (float) (0.10 * Math.cos(s * 13 + 1)),
                            (float) (0.09 * Math.cos(s * 9)), 0f);
                }
                double real = t + truth[0];
                double x = Math.tan(0.09 / 9 * Math.sin(real * 9)) * 26 / 19.47 * truth[1] * truth[2] * w;
                double y = -Math.tan(0.10 / 13 * Math.sin(real * 13 + 1)) * 26 / 34.6 * truth[1] * h;
                for (int j = 0, i = 0; j < h; j++) {
                    for (int k = 0; k < w; k++, i += 4) {
                        byte v = (byte) Math.max(0, Math.min(255, scenery(cells, (k - x) / 7 + 5, (j - y) / 7 + 5)));
                        rgba[i] = rgba[i + 1] = rgba[i + 2] = v;
                    }
                }
                calibrator.add(rgba, (long) (t * 1e9));
            }
            GyroCalibrator.Result found = calibrator.solve(stabilizer.copyHistory(), optics);
            check("clock difference is found", found != null && Math.abs(found.offsetNs / 1e9 - truth[0]) < 0.002);
            check("scale and direction are found", found != null && Math.abs(found.scaleX - truth[1] * truth[2]) < 0.08
                    && Math.abs(found.scaleY - truth[1]) < 0.08);
        }
    }

    private static final class Pixels implements Picture {
        static final int W = 1024, H = 768;
        final int[] argb = new int[W * H];

        public int width() { return W; }
        public int height() { return H; }
        public void read(int[] into, int row, int rows) { System.arraycopy(argb, row * W, into, 0, rows * W); }
        public void write(int[] from, int row, int rows) { System.arraycopy(from, 0, argb, row * W, rows * W); }

        /** A scene seen from a slightly different place, with noise and a disc that moves on. */
        static Pixels shot(double dx, double dy, double angle, double noise, int disc, long seed) {
            Pixels p = new Pixels();
            java.util.Random random = new java.util.Random(seed);
            double c = Math.cos(angle), s = Math.sin(angle);
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    double u = (x - 512) * c - (y - 384) * s + 512 + dx, v = (x - 512) * s + (y - 384) * c + 384 + dy;
                    double t = texture(u, v);
                    boolean inDisc = Math.hypot(u - disc, v - 400) < 60;
                    int r = channel(inDisc ? 200 : t, noise, random), g = channel(inDisc ? 90 : t, noise, random);
                    int b = channel(inDisc ? 40 : t, noise, random);
                    p.argb[y * W + x] = 0xFF000000 | r << 16 | g << 8 | b;
                }
            }
            return p;
        }

        static int channel(double value, double noise, java.util.Random random) {
            return (int) Math.max(0, Math.min(255, value + (noise > 0 ? random.nextGaussian() * noise : 0) + 0.5));
        }

        /** Usual difference of the green channel in a rectangle, after matching brightness. */
        double differs(Pixels other, int left, int top, int right, int bottom) {
            double sum = 0, square = 0;
            int n = 0;
            for (int y = top; y < bottom; y++) {
                for (int x = left; x < right; x++, n++) {
                    double d = (argb[y * W + x] >> 8 & 0xFF) - (other.argb[y * W + x] >> 8 & 0xFF);
                    sum += d;
                    square += d * d;
                }
            }
            return Math.sqrt(square / n - sum / n * sum / n);
        }
    }

    private static void clipHasTheShapeOfItsStill() {
        int[][] stills = {{3000, 4380}, {4000, 3380}, {3000, 4000}, {2250, 4000}, {3000, 3000}, {3120, 4300}, {3000, 3380},
                {4000, 2630}, {4608, 3456}, {1800, 7000}};
        for (int[] still : stills) {
            int[] clip = ClipLayout.sizeLike(still[0], still[1]);
            double off = Math.abs(clip[0] / (double) clip[1] * still[1] / still[0] - 1);
            String name = still[0] + "x" + still[1] + " -> " + clip[0] + "x" + clip[1];
            check(name + " has the same shape", off < (still[1] > 2 * still[0] ? 0.03 : 0.0012));
            check(name + " can be encoded", Math.min(clip[0], clip[1]) % 16 == 0 && Math.max(clip[0], clip[1]) % 2 == 0
                    && Math.max(clip[0], clip[1]) <= 1920);
        }
        check("picture above the bar", java.util.Arrays.equals(ClipLayout.viewport(0, 0, 1080, 1440, 1576, false),
                new int[]{0, 136, 1080, 1440}));
        check("stored sideways", java.util.Arrays.equals(ClipLayout.viewport(20, 30, 1040, 1400, 1576, true),
                new int[]{30, 20, 1400, 1040}));
    }

    private static void burstIsMerged() {
        Pixels clean = Pixels.shot(0, 0, 0, 0, 300, 1);
        Pixels first = Pixels.shot(0, 0, 0, 10, 300, 1);
        Pixels merged = new Pixels();
        try (BurstMerger merger = new BurstMerger(first, 4)) {
            merger.add(Pixels.shot(9.4, -6.7, 0.002, 10, 360, 2));
            merger.add(Pixels.shot(-14.2, 11.3, -0.003, 10, 420, 3));
            merger.add(Pixels.shot(21.5, 3.1, 0.001, 10, 480, 4));
            merger.add(Pixels.shot(2.5, -18.9, 0.0, 10, 540, 5));
            merger.finish(merged);
            check("all frames are used", merger.frames() == 5);
        }
        double before = first.differs(clean, 640, 100, 980, 700), after = merged.differs(clean, 640, 100, 980, 700);
        check("noise is reduced: " + before + " -> " + after, after < before * 0.7);
        // Where the disc went in later frames there must be no trace of it
        double trace = merged.differs(clean, 380, 340, 600, 460), quiet = first.differs(clean, 380, 340, 600, 460);
        check("no ghosts: " + trace + " / " + quiet, trace < quiet * 1.1);
    }

    /** A frame like the scanner gets: a code on a grey scene, turned and scaled. */
    private static byte[] codeFrame(String text, BarcodeFormat format, float size, float degrees, boolean inverted)
            throws Exception {
        boolean square = format == BarcodeFormat.QR_CODE || format == BarcodeFormat.DATA_MATRIX;
        BitMatrix m = new MultiFormatWriter().encode(text, format, square ? 0 : 1, square ? 0 : 1);
        int w = 720, h = 1560;
        byte[] luma = new byte[w * h];
        double cell = size / m.getWidth();
        double tall = square ? size : size * 0.45;
        double cos = Math.cos(Math.toRadians(degrees)), sin = Math.sin(Math.toRadians(degrees));
        java.util.Random noise = new java.util.Random(1);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double dx = x - 330, dy = y - 700;
                double u = dx * cos + dy * sin + size / 2, v = -dx * sin + dy * cos + tall / 2;
                int value = 90 + (x + y) / 40;
                double margin = size * 0.12;
                if (u > -margin && v > -margin && u < size + margin && v < tall + margin) {
                    boolean black = u >= 0 && v >= 0 && u < size && v < tall
                            && m.get((int) (u / cell), square ? (int) (v / cell) : 0);
                    value = black != inverted ? 45 : 205;
                }
                luma[y * w + x] = (byte) (value + noise.nextInt(17) - 8);
            }
        }
        return luma;
    }

    private static CodeReader.Detection scan(byte[] frame) {
        CodeReader reader = new CodeReader();
        CodeReader.Detection found = null;
        for (int i = 0; i < 8 && found == null; i++) found = reader.read(frame, 720, 1560);
        return found;
    }

    private static boolean reads(String text, BarcodeFormat format, float size, float degrees, boolean inverted)
            throws Exception {
        CodeReader.Detection d = scan(codeFrame(text, format, size, degrees, inverted));
        if (d == null || !d.text.equals(text)) return false;
        float cx = 0f, cy = 0f;
        for (int i = 0; i < 8; i += 2) {
            cx += d.corners[i] * 720 / 4;
            cy += d.corners[i + 1] * 1560 / 4;
        }
        return Math.hypot(cx - 330, cy - 700) < size * 0.3; // the frame sits on the code
    }

    private static void codesAreRead() throws Exception {
        String link = "https://www.tokopedia.com/ginkgo?ref=qr";
        for (int turn : new int[]{0, 17, 45, 90, 180, 270}) {
            check("QR turned " + turn, reads(link, BarcodeFormat.QR_CODE, 300, turn, false));
        }
        check("small QR", reads(link, BarcodeFormat.QR_CODE, 110, 5, false));
        check("large QR", reads(link, BarcodeFormat.QR_CODE, 560, 5, false));
        check("white on black QR", reads(link, BarcodeFormat.QR_CODE, 300, 8, true));
        check("data matrix", reads("SN-20931-A", BarcodeFormat.DATA_MATRIX, 260, 3, false));
        for (int turn : new int[]{0, 6, 90, 180}) {
            check("EAN turned " + turn, reads("8991002101234", BarcodeFormat.EAN_13, 420, turn, false));
            check("Code 128 turned " + turn, reads("JNE0123456789", BarcodeFormat.CODE_128, 480, turn, false));
        }
        CodeReader once = new CodeReader();
        byte[] barcode = codeFrame("8991002101234", BarcodeFormat.EAN_13, 420, 0, false);
        check("a barcode needs two matching frames", once.read(barcode, 720, 1560) == null);

        CodeReader reader = new CodeReader();
        java.util.Random random = new java.util.Random(5);
        boolean quiet = true;
        for (int f = 0; f < 24; f++) { // stripes and noise, like blinds or fabric
            byte[] scene = new byte[720 * 1560];
            int period = 3 + random.nextInt(20);
            for (int i = 0; i < scene.length; i++) {
                scene[i] = (byte) (((i % 720) / period % 2 == 0 ? 60 : 180) + random.nextInt(60) - 30);
            }
            quiet &= reader.read(scene, 720, 1560) == null;
        }
        check("no codes in stripes", quiet);
    }

    private static void understands(String text, ScannedCode.Kind kind, String label) {
        ScannedCode code = ScannedCode.of(text, BarcodeFormat.QR_CODE);
        check(kind + " is recognised, not " + code.kind, code.kind == kind);
        check(label + " / " + code.label, code.label.equals(label));
    }

    private static void codesAreUnderstood() {
        understands("https://www.tokopedia.com/a?b=c", ScannedCode.Kind.LINK, "Buka tokopedia.com");
        understands("HTTPS://S.ID/abc", ScannedCode.Kind.LINK, "Buka s.id");
        understands("https://google.com@evil.example/login", ScannedCode.Kind.LINK, "Buka evil.example");
        understands("https://evil.example\\@google.com/", ScannedCode.Kind.LINK, "Buka evil.example");
        understands("https://g\u043e\u043egle.com/", ScannedCode.Kind.LINK, "Buka xn--ggle-55da.com");
        understands("https://accounts.google.com.secure-login.verify.example/", ScannedCode.Kind.LINK,
                "Buka …e.com.secure-login.verify.example");
        understands("intent://scan/#Intent;package=x;end", ScannedCode.Kind.TEXT,
                "Lihat teks: intent://scan/#Intent;package=x;e…");
        understands("https://www.tiktok.com/@toko", ScannedCode.Kind.LINK, "Buka tiktok.com");
        understands("s.id/menu", ScannedCode.Kind.LINK, "Buka s.id");
        understands("javascript:alert(1)", ScannedCode.Kind.TEXT, "Lihat teks: javascript:alert(1)");
        understands("WIFI:T:WPA;S:Kopi Kita;P:rahasia123;;", ScannedCode.Kind.WIFI, "Sambung WiFi Kopi Kita");
        understands("BEGIN:VCARD\nVERSION:3.0\nFN:Budi Santoso\nTEL:+628123\nEND:VCARD", ScannedCode.Kind.CONTACT,
                "Simpan kontak Budi Santoso");
        understands("tel:+62215550100", ScannedCode.Kind.PHONE, "Telepon +62215550100");
        understands("smsto:0812:Halo", ScannedCode.Kind.SMS, "Kirim SMS ke 0812");
        understands("mailto:a@b.id", ScannedCode.Kind.EMAIL, "Email a@b.id");
        understands("geo:-6.2,106.8", ScannedCode.Kind.PLACE, "Buka lokasi di peta");
        understands("BEGIN:VEVENT\nSUMMARY:Rapat\nDTSTART:20270101T090000\nEND:VEVENT", ScannedCode.Kind.EVENT,
                "Tambah acara Rapat");
        understands("00020101021126180014ID.CO.QRIS.WWW5802ID5911WARUNG BUDI6007JAKARTA6304ABCD",
                ScannedCode.Kind.PAYMENT, "QRIS · WARUNG BUDI");
        understands("halo dunia", ScannedCode.Kind.TEXT, "Lihat teks: halo dunia");
        check("damaged payment code", ScannedCode.of("000201599", BarcodeFormat.QR_CODE).kind == ScannedCode.Kind.TEXT);
        check("product", ScannedCode.of("8991002101234", BarcodeFormat.EAN_13).label.equals("Cari produk 8991002101234"));
    }

    private static void tapFocusIsReleased() {
        float none = Float.NaN;
        check("holds right after the tap", !TapFocusPolicy.shouldRelease(500, 1f, 3f, true));
        check("holds while the phone is still", !TapFocusPolicy.shouldRelease(5000, 0.05f, 0.3f, false));
        check("lets go when the phone turns", TapFocusPolicy.shouldRelease(2000, 0.4f, 0f, false));
        check("lets go when the light changes", TapFocusPolicy.shouldRelease(2000, 0f, -2f, false));
        check("keeps focus as long as nothing happens", !TapFocusPolicy.shouldRelease(600_000, 0.05f, 0f, false));
        check("without gyroscope the picture decides", !TapFocusPolicy.shouldRelease(7000, none, 0f, false)
                && TapFocusPolicy.shouldRelease(7000, none, 0f, true));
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

    private static void dualLensCapabilityIsReported() {
        CameraProfile main = profile("0", true, true, 8f);
        CameraProfile uw = profile("21", false, false, 4f);
        List<DeviceCameras.Entry> entries = Arrays.asList(
                new DeviceCameras.Entry(main, LensRole.MAIN, true, true, Collections.<String>emptyList()),
                new DeviceCameras.Entry(uw, LensRole.ULTRAWIDE, false, true, Collections.<String>emptyList()));
        DeviceCameras cams = new DeviceCameras(main, uw, null, null, null, 0.6f, 0f, entries, true);
        check("halConcurrentMainUw stored", cams.halConcurrentMainUw);
        check("live dual-lens reported", CapabilityReport.describe(cams, "Redmi Note 8", 1, true).contains("Aktif bersamaan (live)"));
        check("tested dual-lens reported", CapabilityReport.describe(cams, "Redmi Note 8", 1, false).contains("Didukung HAL (teruji)"));
        check("rejected dual-lens reported", CapabilityReport.describe(cams, "Redmi Note 8", 2, false).contains("Ditolak HAL"));
        check("hal advertised dual-lens reported", CapabilityReport.describe(cams, "Redmi Note 8", 0, false).contains("Dilaporkan HAL"));

        // WYSIWYG 16:9 / 4:3 / 1:1 preview frame on Redmi Note 8 (1080x2340, density 2.75)
        float[] r16 = PreviewFrame.compute(1080, 2340, true, AppSettings.ASPECT_16_9, 210f, 1750f, 2.75f);
        check("16:9 preview is 1080x1920 centered", near(r16[1], 210f) && near(r16[3] - r16[1], 1920f));
        float[] r43 = PreviewFrame.compute(1080, 2340, true, AppSettings.ASPECT_4_3, 210f, 1750f, 2.75f);
        check("4:3 preview is 1080x1440 above zoom pill", near(r43[3] - r43[1], 1440f) && r43[3] <= 1750f);
        float[] r11 = PreviewFrame.compute(1080, 2340, true, AppSettings.ASPECT_1_1, 210f, 1750f, 2.75f);
        check("1:1 preview is 1080x1080 centered", near(r11[3] - r11[1], 1080f) && r11[1] >= 210f && r11[3] <= 1750f);
        float[] rFull = PreviewFrame.compute(1080, 2340, false, AppSettings.ASPECT_16_9, 210f, 1750f, 2.75f);
        check("unframed mode fills screen", near(rFull[1], 0f) && near(rFull[3], 2340f));
    }

    private static void releaseInfoParsesGitHubUpdates() throws Exception {
        String sample = "{"
                + "\"tag_name\":\"v0.18.0\","
                + "\"name\":\"CineZoom v0.18.0\","
                + "\"body\":\"In-app GitHub updater\","
                + "\"assets\":["
                + "  {\"name\":\"CineZoom-v0.18.0-release.apk\",\"size\":11500000,\"browser_download_url\":\"https://example.com/app.apk\"},"
                + "  {\"name\":\"SHA256SUMS.txt\",\"size\":100,\"browser_download_url\":\"https://example.com/SHA256SUMS.txt\"}"
                + "]}";
        ReleaseInfo info = ReleaseInfo.parseGitHubReleaseJson(sample);
        check("release version parsed", "0.18.0".equals(info.version));
        check("release apk url parsed", "https://example.com/app.apk".equals(info.apkUrl));
        check("release sha url parsed", "https://example.com/SHA256SUMS.txt".equals(info.sha256Url));
        check("0.18.0 newer than 0.17.2", info.isNewerThan("0.17.2"));
        check("0.18.0 not newer than 0.18.0", !info.isNewerThan("0.18.0"));
        check("0.10.0 newer than 0.9.9", ReleaseInfo.compareVersions("0.10.0", "0.9.9") > 0);
        String sha = "a1b2c3d4e5f60718293a4b5c6d7e8f90112233445566778899aabbccddeeff00";
        check("sha256 sums parsed", sha.equals(
                ReleaseInfo.parseExpectedSha256(sha + "  CineZoom-v0.18.0-release.apk\n", "CineZoom-v0.18.0-release.apk")));
    }

    private static void hdrBalanceProtectsHighlightsAndMatchesWb() {
        // 1. Blown window (6% clipped) pulls EV negative; inside deadband (1% clipped) holds steady
        float ev = 0f;
        HdrBalanceMath.MeterStats blown = new HdrBalanceMath.MeterStats(0.06f, 0.14f, 0.32f);
        ev = HdrBalanceMath.stepAutoHdrEv(ev, blown, false);
        check("blown highlights pull main EV down", ev < -0.10f && ev >= HdrBalanceMath.MAIN_MIN_EV);
        float held = HdrBalanceMath.stepAutoHdrEv(ev, new HdrBalanceMath.MeterStats(0.012f, 0.06f, 0.35f), false);
        check("deadband holds EV steady with zero hunting", near(held, ev));
        float relaxed = HdrBalanceMath.stepAutoHdrEv(ev, new HdrBalanceMath.MeterStats(0f, 0.01f, 0.30f), false);
        check("calm scene relaxes EV back toward 0", relaxed > ev);

        // 2. Ultrawide starts with -0.33 baseline and allows deeper highlight protection (-1.50)
        float uwEv = HdrBalanceMath.stepAutoHdrEv(0f, new HdrBalanceMath.MeterStats(0f, 0.01f, 0.35f), true);
        check("ultrawide keeps baseline highlight headroom", uwEv <= HdrBalanceMath.UW_BASE_EV + 0.001f);
        for (int i = 0; i < 12; i++) uwEv = HdrBalanceMath.stepAutoHdrEv(uwEv, blown, true);
        check("ultrawide clamps cleanly at UW_MIN_EV", near(uwEv, HdrBalanceMath.UW_MIN_EV));

        // 3. Filmic HDR curve lifts shadows (0.20) while compressing bright highlights (0.85)
        float liftedShadow = HdrBalanceMath.filmicLuma(0.20f, 0.65f, 0.55f);
        float tamedHighlight = HdrBalanceMath.filmicLuma(0.85f, 0.65f, 0.55f);
        check("filmic curve lifts indoor shadows", liftedShadow > 0.28f);
        check("filmic curve protects highlights without lifting", tamedHighlight < 0.85f);

        // 4. Bidirectional midtone-only WB/brightness match dims an over-bright warm UW down to neutral Main
        byte[] mainPx = new byte[16 * 16 * 4];
        byte[] uwPx = new byte[16 * 16 * 4];
        for (int i = 0; i < 16 * 16; i++) {
            int o = i * 4;
            if (i < 40) {
                // Clipped white window pixels (must be ignored by midtone filter!)
                mainPx[o] = (byte) 255; mainPx[o + 1] = (byte) 255; mainPx[o + 2] = (byte) 255;
                uwPx[o] = (byte) 255; uwPx[o + 1] = (byte) 255; uwPx[o + 2] = (byte) 255;
            } else {
                // Main neutral midtone wall ~0.31; UW brighter & warmer ~0.46 (high R, lower B)
                mainPx[o] = (byte) 80; mainPx[o + 1] = (byte) 80; mainPx[o + 2] = (byte) 78;
                uwPx[o] = (byte) 130; uwPx[o + 1] = (byte) 122; uwPx[o + 2] = (byte) 104;
            }
            mainPx[o + 3] = (byte) 255;
            uwPx[o + 3] = (byte) 255;
        }
        float[] gain = HdrBalanceMath.computeAuxColorTarget(mainPx, uwPx);
        check("bidirectional WB match dims over-bright UW (< 0.90) & cools warm tint (B > R)",
                gain != null && gain[0] < 0.82f && gain[1] < 0.85f && gain[2] > gain[0]);

        // 5. Real-time 32x32 optical parallax + FOV scale estimator recovers shift and rejects flat walls
        int sz = 32;
        byte[] mPat = new byte[sz * sz * 4];
        byte[] uPat = new byte[sz * sz * 4];
        byte[] flatA = new byte[sz * sz * 4];
        byte[] flatB = new byte[sz * sz * 4];
        float half = (sz - 1) * 0.5f;
        for (int y = 0; y < sz; y++) {
            for (int x = 0; x < sz; x++) {
                int o = (y * sz + x) * 4;
                // Distinct 2D textured feature pattern (rings + diagonal bars)
                int mv = patternLuma(x - half, y - half);
                mPat[o] = (byte) mv; mPat[o + 1] = (byte) mv; mPat[o + 2] = (byte) mv; mPat[o + 3] = (byte) 255;
                // UW sees same scene shifted by dx=+2, dy=-1 and slightly smaller (uwScale=1.06 => coordinates * 1.06)
                float ux = (x - half - 2f) * 1.06f;
                float uy = (y - half + 1f) * 1.06f;
                int uv = patternLuma(ux, uy);
                uPat[o] = (byte) uv; uPat[o + 1] = (byte) uv; uPat[o + 2] = (byte) uv; uPat[o + 3] = (byte) 255;
                flatA[o] = (byte) 128; flatA[o + 1] = (byte) 128; flatA[o + 2] = (byte) 128; flatA[o + 3] = (byte) 255;
                flatB[o] = (byte) 130; flatB[o + 1] = (byte) 130; flatB[o + 2] = (byte) 130; flatB[o + 3] = (byte) 255;
            }
        }
        HdrBalanceMath.AlignmentEstimate est = HdrBalanceMath.estimateParallaxAndScale(mPat, uPat, sz, 0.50f);
        float expectedX = 2f * (0.50f / sz);
        float expectedY = -1f * (0.50f / sz);
        check("parallax estimator confident on textured scene", est.confident);
        check("parallax estimator recovers XY shift",
                Math.abs(est.uvShiftX - expectedX) < 0.004f && Math.abs(est.uvShiftY - expectedY) < 0.004f);
        check("parallax estimator recovers UW scale multiplier", est.uwScaleMul >= 1.02f && est.uwScaleMul <= 1.09f);
        HdrBalanceMath.AlignmentEstimate flatEst = HdrBalanceMath.estimateParallaxAndScale(flatA, flatB, sz, 0.50f);
        check("parallax estimator rejects flat featureless wall",
                !flatEst.confident && near(flatEst.uvShiftX, 0f) && near(flatEst.uwScaleMul, 1f));
    }

    private static int patternLuma(float x, float y) {
        double v = 0.5 + 0.25 * Math.sin(x * 0.65) * Math.cos(y * 0.55)
                + 0.22 * Math.cos((x + y) * 0.45);
        return Math.max(10, Math.min(245, (int) Math.round(v * 255.0)));
    }
}
