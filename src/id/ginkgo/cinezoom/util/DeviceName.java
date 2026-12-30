package id.ginkgo.cinezoom.util;

import android.os.Build;

/** Name of the phone as shown in watermarks and info panels. */
public final class DeviceName {
    private DeviceName() {}

    public static String marketing() {
        // Redmi Note 8 reports different model codes per region.
        if ("ginkgo".equalsIgnoreCase(Build.DEVICE)) return "Redmi Note 8";
        String model = Build.MODEL;
        return model == null || model.trim().isEmpty() ? "Android" : model.trim();
    }
}
