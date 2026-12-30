package id.ginkgo.cinezoom.model;

import java.util.Locale;

/** Human readable list of what every camera on the phone supports. */
public final class CapabilityReport {
    private CapabilityReport() {}

    public static String describe(DeviceCameras cameras, String deviceName) {
        StringBuilder out = new StringBuilder(deviceName).append('\n');
        if (cameras == null || cameras.entries.isEmpty()) {
            return out.append("Kamera belum terdeteksi.").toString();
        }
        out.append(summary(cameras)).append('\n');
        for (DeviceCameras.Entry e : cameras.entries) {
            CameraProfile p = e.profile;
            out.append("\nID ").append(p.cameraId).append(" · ").append(e.role.label());
            if (!e.listed) out.append(" · tersembunyi");
            if (!e.usable) out.append(" · tidak dipakai");
            out.append("\n  Foto ").append(CameraProfile.megapixels(p.bestPhoto12Mp)).append(" MP");
            if (p.bestPhotoHighRes != null) {
                out.append(" / ").append(CameraProfile.megapixels(p.bestPhotoHighRes)).append(" MP");
            }
            if (p.equivalentFocalMm > 0f) {
                out.append(String.format(Locale.US, " · %.0fmm", p.equivalentFocalMm));
            }
            out.append(String.format(Locale.US, " · zoom %.1f–%.1fx", p.minZoomRatio, p.maxZoomRatio));
            out.append("\n  Video ").append(p.supports4KVideo ? "4K" : "1080p")
                    .append(p.supports60Fps ? " · 60fps" : "");
            if (p.supportsConstrainedHighSpeed && p.bestSlowMoSize != null) {
                out.append(" · slo-mo ").append(p.slowMoCaptureFps).append("fps");
            }
            out.append("\n  ").append(yesNo("RAW", p.supportsRaw))
                    .append(yesNo("Manual", p.supportsManualSensor))
                    .append(yesNo("Flash", p.supportsFlash))
                    .append(yesNo("EIS", p.supportsHardwareEis));
            if (!e.physicalIds.isEmpty()) {
                out.append("\n  Lensa fisik: ").append(join(e.physicalIds));
            }
            out.append('\n');
        }
        boolean zoomWide = cameras.main != null && cameras.main.minZoomRatio < 0.95f;
        if (cameras.ultrawide == null && !zoomWide && cameras.entries.size() <= 2) {
            out.append("\nCatatan: ROM ini hanya mengekspos ").append(cameras.entries.size())
                    .append(" kamera ke aplikasi pihak ketiga, sehingga lensa ultrawide tidak bisa diakses lewat Camera2 API.\n");
        }
        return out.toString();
    }

    /** One line per lens role, also shown in the settings sheet. */
    public static String summary(DeviceCameras c) {
        CameraProfile main = c.main;
        boolean zoomWide = main != null && c.ultrawide == null && main.minZoomRatio < 0.95f;
        String uw = c.ultrawide != null ? "ID " + c.ultrawide.cameraId : (zoomWide ? "lewat zoom" : "N/A");
        String tele = c.tele != null ? "ID " + c.tele.cameraId
                : (main != null && main.logicalTeleZoom > 0f ? "lewat zoom" : "N/A");
        CameraProfile macro = c.macroLens();
        return "Main: ID " + (main != null ? main.cameraId : "-")
                + "  •  UW: " + uw
                + "  •  Tele: " + tele
                + "  •  Macro: " + (macro != null ? "ID " + macro.cameraId : "2x Digital")
                + "\n60fps: " + (main != null && main.supports60Fps ? "1080p 60" : "30 max")
                + "  •  HW EIS: " + (main != null && main.supportsHardwareEis ? "Didukung" : "Gyro-EIS");
    }

    private static String yesNo(String name, boolean value) {
        return name + (value ? " ✓  " : " ✗  ");
    }

    private static String join(Iterable<String> items) {
        StringBuilder b = new StringBuilder();
        for (String s : items) {
            if (b.length() > 0) b.append(", ");
            b.append(s);
        }
        return b.toString();
    }
}
