package id.ginkgo.cinezoom.controller;

import java.util.Date;

import id.ginkgo.cinezoom.camera.Camera2Engine;
import id.ginkgo.cinezoom.media.watermark.WatermarkInfo;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraProfile;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.util.DeviceName;

/** What a watermark would say about a shot taken right now. */
final class WatermarkSource {
    private WatermarkSource() {}

    static WatermarkInfo now(AppSettings settings, CameraState state, CameraSession session) {
        CameraProfile profile = state.selectedProfile();
        Camera2Engine camera = session.camera();
        int focal = profile != null && profile.equivalentFocalMm > 0f
                ? Math.round(profile.equivalentFocalMm) : (state.isFront() ? 24 : 26);
        float aperture = state.isBokehMode() ? settings.getCinematicFStop() : 1.8f;
        return new WatermarkInfo(DeviceName.marketing(), focal, aperture,
                camera != null ? camera.meteredIso() : 100,
                camera != null ? camera.meteredExposureNs() : 10_000_000L,
                new Date());
    }
}
