package id.ginkgo.cinezoom.controller;

import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.model.CameraState;
import id.ginkgo.cinezoom.model.SubjectState;
import id.ginkgo.cinezoom.segmentation.Segmenters;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Keeps track of the subject that stays sharp in Cinematic and Portrait modes. */
public final class BokehController {
    private final AppSettings settings;
    private final CameraState state;
    private final CameraScreenView view;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public BokehController(AppSettings settings, CameraState state, CameraScreenView view) {
        this.settings = settings;
        this.state = state;
        this.view = view;
    }

    /** Pushes the bokeh settings and subject to a (re)configured GL engine. */
    public void apply(GlVideoEngine gl) {
        if (gl == null) return;
        gl.setCinematicBokeh(state.isBokehMode(), settings.getCinematicFStop());
        sendSubject(gl, state.subject().isFace());
    }

    private void sendSubject(GlVideoEngine gl, boolean isFace) {
        SubjectState s = state.subject();
        gl.setCinematicSubject(s.x(), s.y(), s.width(), s.height(), isFace, s.isManual());
    }

    /** Face reported by the camera HAL. */
    public void onCameraFace(GlVideoEngine gl, boolean found, float x, float y, float w, float h) {
        // The face model sees exactly what is on screen, so it wins over the camera's report
        if (Segmenters.detectsFaces()) return;
        if (!state.isBokehMode() || !state.subject().updateFace(found, x, y, w, h)) return;
        if (gl != null) sendSubject(gl, found);
        showBracket(found, x, y, w, h);
    }

    /** Face found by the face model in the viewfinder picture. */
    public void onDetectedFace(boolean found, float x, float y, float w, float h) {
        if (!state.isBokehMode() || !state.subject().updateFace(found, x, y, w, h)) return;
        showBracket(found, x, y, w, h);
    }

    /** The segmenter found (or lost) something to keep sharp, with or without a face. */
    public void onSubjectPresence(boolean present) {
        mainHandler.post(() -> {
            state.subject().setVisible(present);
            view.renderBokehHint(state);
        });
    }

    private void showBracket(boolean found, float x, float y, float w, float h) {
        mainHandler.post(() -> {
            view.focus().updateCinematicFaceBracket(found && !state.subject().isManual(), x, y, w, h);
            view.renderBokehHint(state);
        });
    }

    public void selectByTap(GlVideoEngine gl, float x, float y) {
        if (!state.isBokehMode() || gl == null) return;
        state.subject().selectByTap(x, y);
        sendSubject(gl, false);
        view.focus().updateCinematicFaceBracket(false, x, y, state.subject().width(), state.subject().height());
        view.setRackFocusBadge(true);
        view.renderBokehHint(state);
    }

    public void releaseTap(GlVideoEngine gl) {
        state.subject().releaseTap();
        view.setRackFocusBadge(false);
        if (gl != null) sendSubject(gl, state.subject().isFace());
        view.renderBokehHint(state);
        Toast.makeText(view.getContext(), "Auto Face Tracking aktif", Toast.LENGTH_SHORT).show();
    }

    public void setFStop(GlVideoEngine gl, float fStop) {
        settings.setCinematicFStop(fStop);
        if (gl != null) gl.setCinematicBokeh(state.isBokehMode(), fStop);
    }
}
