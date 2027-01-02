package id.ginkgo.cinezoom.model;

import java.util.Collections;
import java.util.List;

/** Every camera found on this phone, with the roles the app gave them. */
public final class DeviceCameras {
    /** One entry of the capability report. */
    public static final class Entry {
        public final CameraProfile profile;
        public final LensRole role;
        /** Returned by CameraManager.getCameraIdList(). */
        public final boolean listed;
        /** Allowed to be opened by the app. */
        public final boolean usable;
        /** Physical lens IDs behind a logical camera. */
        public final List<String> physicalIds;

        public Entry(CameraProfile profile, LensRole role, boolean listed, boolean usable,
                     List<String> physicalIds) {
            this.profile = profile;
            this.role = role;
            this.listed = listed;
            this.usable = usable;
            this.physicalIds = physicalIds;
        }
    }

    public final CameraProfile main;
    public final CameraProfile ultrawide; // nullable, separately opened
    public final CameraProfile tele;      // nullable, separately opened
    public final CameraProfile macro;     // nullable
    public final CameraProfile front;     // nullable
    public final float ultrawideZoom;     // 0 when there is no separate ultrawide
    public final float teleZoom;          // 0 when there is no separate telephoto
    public final List<Entry> entries;
    /** True if CameraManager.getConcurrentCameraIds() explicitly lists main + ultrawide together. */
    public final boolean halConcurrentMainUw;
    /** True if CameraManager.getConcurrentCameraIds() explicitly lists main + front together. */
    public final boolean halConcurrentFrontRear;

    public DeviceCameras(CameraProfile main, CameraProfile ultrawide, CameraProfile tele,
                         CameraProfile macro, CameraProfile front, float ultrawideZoom,
                         float teleZoom, List<Entry> entries) {
        this(main, ultrawide, tele, macro, front, ultrawideZoom, teleZoom, entries, false, false);
    }

    public DeviceCameras(CameraProfile main, CameraProfile ultrawide, CameraProfile tele,
                         CameraProfile macro, CameraProfile front, float ultrawideZoom,
                         float teleZoom, List<Entry> entries, boolean halConcurrentMainUw) {
        this(main, ultrawide, tele, macro, front, ultrawideZoom, teleZoom, entries, halConcurrentMainUw, false);
    }

    public DeviceCameras(CameraProfile main, CameraProfile ultrawide, CameraProfile tele,
                         CameraProfile macro, CameraProfile front, float ultrawideZoom,
                         float teleZoom, List<Entry> entries, boolean halConcurrentMainUw,
                         boolean halConcurrentFrontRear) {
        this.main = main;
        this.ultrawide = ultrawide;
        this.tele = tele;
        this.macro = macro;
        this.front = front;
        this.ultrawideZoom = ultrawide != null ? ultrawideZoom : 0f;
        this.teleZoom = tele != null ? teleZoom : 0f;
        this.entries = entries != null ? entries : Collections.<Entry>emptyList();
        this.halConcurrentMainUw = halConcurrentMainUw;
        this.halConcurrentFrontRear = halConcurrentFrontRear;
    }

    public static DeviceCameras none() {
        return new DeviceCameras(null, null, null, null, null, 0f, 0f, null, false, false);
    }

    /**
     * The lens used in macro mode: a dedicated macro camera, else an ultrawide that focuses
     * close enough, else null (the main camera at 2x).
     */
    public CameraProfile macroLens() {
        if (macro != null) return macro;
        if (ultrawide != null && ultrawide.minFocusDistance >= 20f) return ultrawide;
        return null;
    }

    public CameraProfile profileFor(LensRole role) {
        if (role == LensRole.ULTRAWIDE && ultrawide != null) return ultrawide;
        if (role == LensRole.TELEPHOTO && tele != null) return tele;
        return main;
    }
}
