package id.ginkgo.cinezoom.controller;

import id.ginkgo.cinezoom.camera.Camera2Engine;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.view.CameraScreenView;
import id.ginkgo.cinezoom.view.Labels;

/** Asks the view to redraw parts of the screen from the models. */
public final class ScreenPresenter {
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final CameraSession session;

    public ScreenPresenter(AppSettings settings, CameraState state, CameraScreenView view,
                           CameraSession session) {
        this.settings = settings;
        this.state = state;
        this.view = view;
        this.session = session;
    }

    public void topBar() {
        Camera2Engine camera = session.camera();
        int captureFps = camera != null ? camera.getActiveCaptureFps() : 0;
        view.renderTopBar(state, Labels.format(state, settings, captureFps));
    }

    public void controls() {
        view.renderControls(state);
    }

    public void quickSettings() {
        view.renderQuickSettings(state);
    }

    public void topBarAndControls() {
        topBar();
        controls();
    }

    public void all() {
        topBar();
        quickSettings();
        controls();
    }
}
