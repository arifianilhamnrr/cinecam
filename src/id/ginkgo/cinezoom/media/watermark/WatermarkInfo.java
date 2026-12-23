package id.ginkgo.cinezoom.media.watermark;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The facts a frame can print about a photo. */
public final class WatermarkInfo {
    public final String deviceName;
    public final int focalMm;
    public final float aperture;
    public final int iso;
    public final long exposureNs;
    private final Date takenAt;

    public WatermarkInfo(String deviceName, int focalMm, float aperture, int iso, long exposureNs,
                         Date takenAt) {
        this.deviceName = deviceName;
        this.focalMm = focalMm;
        this.aperture = (aperture <= 0.5f || Float.isNaN(aperture)) ? 1.8f : aperture;
        this.iso = Math.max(50, iso);
        this.exposureNs = exposureNs;
        this.takenAt = takenAt;
    }

    public String date() {
        return new SimpleDateFormat("yyyy.MM.dd  HH:mm", Locale.US).format(takenAt);
    }

    public String focal() {
        return focalMm + "mm";
    }

    public String apertureText() {
        return String.format(Locale.US, "f/%.1f", aperture);
    }

    public String isoText() {
        return "ISO" + iso;
    }

    public String shutter() {
        return shutterSpeed(exposureNs);
    }

    /** Focal length, aperture, shutter and ISO joined with {@code gap}. */
    public String exposureLine(String gap) {
        return focal() + gap + apertureText() + gap + shutter() + gap + isoText();
    }

    static String shutterSpeed(long exposureNs) {
        if (exposureNs <= 0L) return "1/100s";
        if (exposureNs >= 950_000_000L) {
            double sec = exposureNs / 1_000_000_000.0;
            if (Math.abs(sec - Math.round(sec)) < 0.08) {
                return Math.round(sec) + "s";
            }
            return String.format(Locale.US, "%.1fs", sec);
        }
        int denom = (int) Math.max(1, Math.round(1_000_000_000.0 / exposureNs));
        return "1/" + denom + "s";
    }
}
