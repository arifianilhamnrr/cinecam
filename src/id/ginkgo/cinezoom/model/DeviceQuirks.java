package id.ginkgo.cinezoom.model;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Behaviour that differs from the Camera2 specification on particular phones. Everything
 * device specific lives here; the rest of the app follows the standard API.
 */
public final class DeviceQuirks {
    /** Front JPEG orientation is sensor + device rotation instead of sensor - rotation. */
    public final boolean frontJpegAddsRotation;
    /** The HAL already mirrors front-camera JPEGs. */
    public final boolean halMirrorsFrontJpeg;
    /** Camera IDs that work although the system does not list them. */
    public final Set<String> trustedHiddenIds;
    public final String macroCameraId;
    public final Set<String> ignoredCameraIds;
    /** Fixed ultrawide zoom label, or 0 to derive it from the focal lengths. */
    public final float ultrawideLabelOverride;
    /** The main camera delivers 1080p60 although its AE ranges do not advertise it. */
    public final boolean unlistedMain60Fps;

    private DeviceQuirks(boolean frontJpegAddsRotation, boolean halMirrorsFrontJpeg,
                         Set<String> trustedHiddenIds, String macroCameraId,
                         Set<String> ignoredCameraIds, float ultrawideLabelOverride,
                         boolean unlistedMain60Fps) {
        this.frontJpegAddsRotation = frontJpegAddsRotation;
        this.halMirrorsFrontJpeg = halMirrorsFrontJpeg;
        this.trustedHiddenIds = trustedHiddenIds;
        this.macroCameraId = macroCameraId;
        this.ignoredCameraIds = ignoredCameraIds;
        this.ultrawideLabelOverride = ultrawideLabelOverride;
        this.unlistedMain60Fps = unlistedMain60Fps;
    }

    public static DeviceQuirks forDevice(String manufacturer, String device) {
        return forDevice(manufacturer, "", device);
    }

    public static DeviceQuirks forDevice(String manufacturer, String brand, String device) {
        String dev = device == null ? "" : device.toLowerCase(Locale.US);
        String maker = manufacturer == null ? "" : manufacturer.toLowerCase(Locale.US);
        String br = brand == null ? "" : brand.toLowerCase(Locale.US);

        // Redmi Note 8 / 8T: values verified on real hardware.
        if (dev.equals("ginkgo") || dev.equals("willow")) {
            return new DeviceQuirks(true, true, set("21", "22"), "22", set("20"), 0.6f, true);
        }
        // Other Xiaomi/Redmi/POCO phones commonly hide auxiliary lenses on IDs 2-4 and 20-23
        // (e.g. Poco X3 NFC uses ID 20 for ultrawide, 21 for macro, 22 for depth).
        boolean xiaomiFamily = maker.equals("xiaomi") || maker.equals("redmi") || maker.equals("poco")
                || br.equals("xiaomi") || br.equals("redmi") || br.equals("poco");
        Set<String> hidden = xiaomiFamily
                ? set("2", "3", "4", "20", "21", "22", "23") : Collections.<String>emptySet();
        return new DeviceQuirks(false, false, hidden, null, Collections.<String>emptySet(), 0f, false);
    }

    private static Set<String> set(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }
}
