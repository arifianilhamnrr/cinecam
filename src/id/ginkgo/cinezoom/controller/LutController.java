package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.model.AppSettings;
import id.ginkgo.cinezoom.view.CameraScreenView;

/** Stacks the chosen LUTs, imports .cube files and deletes custom ones. */
public final class LutController {
    private static final int REQ_IMPORT_LUT = 202;

    private final Activity activity;
    private final AppSettings settings;
    private final CameraScreenView view;
    private final CameraSession session;
    private final LutManager manager;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile byte[] composed = null;

    public LutController(Activity activity, AppSettings settings, CameraScreenView view,
                         CameraSession session) {
        this.activity = activity;
        this.settings = settings;
        this.view = view;
        this.session = session;
        this.manager = new LutManager(activity);
    }

    /** RGBA atlas of the current stack, or null when no LUT is active. */
    public byte[] composed() {
        return composed;
    }

    public void toggleDrawer() {
        view.toggleLutDrawer(manager);
    }

    public void renderDrawer() {
        view.renderLutDrawer(manager);
    }

    public void select(String lut1Id, int intensity1, String lut2Id, int intensity2) {
        settings.setLut1Id(lut1Id);
        settings.setLut1Intensity(intensity1);
        settings.setLut2Id(lut2Id);
        settings.setLut2Intensity(intensity2);
        applyStack();
        view.scheduleGlassSync();
    }

    public void applyStack() {
        final String id1 = settings.getLut1Id();
        final float a1 = settings.getLut1Intensity() / 100.0f;
        final String id2 = settings.getLut2Id();
        final float a2 = settings.getLut2Intensity() / 100.0f;
        view.renderLutButton();
        executor.execute(() -> {
            byte[] result = manager.composeStackRgba(id1, a1, id2, a2);
            composed = result;
            GlVideoEngine gl = session.gl();
            if (gl != null) gl.setComposedLutRgba(result);
        });
    }

    public void delete(LutManager.LutEntry entry) {
        if (entry == null || !manager.deleteCustomLut(entry.id)) return;
        if (entry.id.equals(settings.getLut1Id())) settings.setLut1Id(LutManager.ID_OFF);
        if (entry.id.equals(settings.getLut2Id())) settings.setLut2Id(LutManager.ID_OFF);
        renderDrawer();
        applyStack();
        Toast.makeText(activity, "LUT dihapus: " + entry.name, Toast.LENGTH_SHORT).show();
    }

    public void pickCubeFile() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            activity.startActivityForResult(intent, REQ_IMPORT_LUT);
        } catch (Exception e) {
            Toast.makeText(activity, "Tidak bisa membuka pemilih file: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_IMPORT_LUT || resultCode != Activity.RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        Toast.makeText(activity, "Mengimport file .cube...", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                LutManager.LutEntry imported = manager.importCubeFromUri(uri);
                List<LutManager.LutEntry> catalog = manager.getAllLuts();
                activity.runOnUiThread(() -> {
                    view.openLutDrawer();
                    view.luts().applyImportedLutToActiveSlot(catalog, imported.id);
                    Toast.makeText(activity, "LUT diimport: " + imported.name, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception ex) {
                activity.runOnUiThread(() -> Toast.makeText(activity,
                        "Gagal import LUT: " + ex.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
