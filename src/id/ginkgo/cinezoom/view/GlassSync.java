package id.ginkgo.cinezoom.view;

import android.view.View;

import java.util.ArrayList;
import java.util.List;

import id.ginkgo.cinezoom.gl.GlVideoEngine;
import id.ginkgo.cinezoom.model.AppSettings;

/**
 * Measures where the glass pills, drawers and buttons sit so the GL engine can draw the
 * refraction exactly behind them. Also tells the grid overlay how much room is free.
 */
final class GlassSync {
    private final CameraScreenView screen;
    private final AppSettings settings;

    GlassSync(CameraScreenView screen, AppSettings settings) {
        this.screen = screen;
        this.settings = settings;
    }

    /** @return the glass shapes, or null while the viewfinder has no size yet. */
    List<GlVideoEngine.GlassShape> measure() {
        View surfaceView = screen.surfaceView;
        GridOverlayView gridOverlay = screen.gridOverlay;
        if (surfaceView.getWidth() <= 0) return null;
        TopBarView topArea = screen.top;
        BottomDeckView bottomContainer = screen.bottom;
        SettingsGlassSheet settingsSheet = screen.settingsSheet;
        float[] svPos = getUnrotatedPosInRoot(surfaceView);
        float svX = svPos[0];
        float svY = svPos[1];

        List<GlVideoEngine.GlassShape> list = new ArrayList<>();

        if (screen.dialogCard() != null) {
            addViewGlass(list, screen.dialogCard(), svX, svY, Ui.dp(screen.getContext(), 28), 0x00000000);
            return list;
        }

        // When SettingsGlassSheet is open, devote live GL Liquid Glass refraction purely to it!
        if (settingsSheet != null && settingsSheet.getVisibility() == View.VISIBLE) {
            addViewGlass(list, settingsSheet.getGlassCardView(), svX, svY, Ui.dp(screen.getContext(), 28), 0x00000000);
            return list;
        }

        if (topArea != null && topArea.getVisibility() == View.VISIBLE) {
            addViewGlass(list, topArea.formatPill, svX, svY, -1f, 0x00000000);
            if (topArea.badgeDualRecLayout != null && topArea.badgeDualRecLayout.getVisibility() == View.VISIBLE) {
                addViewGlass(list, topArea.badgeDualRecLayout, svX, svY, -1f, 0x44FFD60A);
            }
            if (topArea.topRightRow != null && topArea.topRightRow.getVisibility() == View.VISIBLE) {
                if (topArea.aperturePill != null && topArea.aperturePill.getVisibility() == View.VISIBLE) {
                    addViewGlass(list, topArea.aperturePill, svX, svY, -1f, 0x44FFD60A);
                }
                if (topArea.btnDualLayout != null && topArea.btnDualLayout.getVisibility() == View.VISIBLE) {
                    addViewGlass(list, topArea.btnDualLayout, svX, svY, -1f, 0x44FFD60A);
                }
                if (topArea.btnLut != null && topArea.btnLut.getVisibility() == View.VISIBLE) {
                    int lutTint = (screen.isLutDrawerOpen() || settings.isAnyLutActive()) ? 0x44FFD60A : 0x00000000;
                    addViewGlass(list, topArea.btnLut, svX, svY, -1f, lutTint);
                }
                int flashTint = settings.getFlashMode() != AppSettings.FLASH_OFF ? 0x44FFD60A : 0x00000000;
                addViewGlass(list, topArea.btnFlash, svX, svY, -1f, flashTint);
                if (topArea.btnLivePhoto != null && topArea.btnLivePhoto.getVisibility() == View.VISIBLE) {
                    int liveTint = settings.isLivePhotoEnabled() ? 0x44FFD60A : 0x00000000;
                    addViewGlass(list, topArea.btnLivePhoto, svX, svY, -1f, liveTint);
                }
                addViewGlass(list, topArea.btnSettings, svX, svY, -1f, 0x00000000);
            }
            if (topArea.apertureDrawer != null && topArea.apertureDrawer.getVisibility() == View.VISIBLE) {
                addViewGlass(list, topArea.apertureDrawer, svX, svY, -1f, 0x00000000);
            }
            if (topArea.quickPopover != null && topArea.quickPopover.getVisibility() == View.VISIBLE) {
                addViewGlass(list, topArea.quickPopover, svX, svY, Ui.dp(screen.getContext(), 20), 0x00000000);
            }
        }

        if (bottomContainer != null && bottomContainer.getVisibility() == View.VISIBLE) {
            if (bottomContainer.proDrawer != null && bottomContainer.proDrawer.getVisibility() == View.VISIBLE) {
                addViewGlass(list, bottomContainer.proDrawer, svX, svY, Ui.dp(screen.getContext(), 20), 0x00000000);
            }
            if (bottomContainer.lutDrawer != null && bottomContainer.lutDrawer.getVisibility() == View.VISIBLE) {
                addViewGlass(list, bottomContainer.lutDrawer, svX, svY, Ui.dp(screen.getContext(), 20), 0x00000000);
            }
            if (bottomContainer.controlsPopover != null && bottomContainer.controlsPopover.getVisibility() == View.VISIBLE) {
                addViewGlass(list, bottomContainer.controlsPopover, svX, svY, Ui.dp(screen.getContext(), 24), 0x00000000);
            }
            if (bottomContainer.zoomWheel != null && bottomContainer.zoomWheel.getVisibility() == View.VISIBLE && !bottomContainer.zoomWheel.isWheelExpanded()) {
                android.graphics.RectF cr = bottomContainer.zoomWheel.getCapsuleLocalRect();
                if (cr.width() > 4f && cr.height() > 4f) {
                    float[] zwPos = getUnrotatedPosInRoot(bottomContainer.zoomWheel);
                    float l = zwPos[0] - svX + cr.left;
                    float t = zwPos[1] - svY + cr.top;
                    float r = zwPos[0] - svX + cr.right;
                    float b = zwPos[1] - svY + cr.bottom;
                    list.add(new GlVideoEngine.GlassShape(l, t, r, b, (b - t) * 0.5f, 0x00000000));
                }
            }
            if (bottomContainer.btnControlsDots != null) {
                int ctrlTint = screen.isControlsOpen() ? 0x48FFD60A : 0x00000000;
                addViewGlass(list, bottomContainer.btnControlsDots, svX, svY, -1f, ctrlTint);
            }
            addViewGlass(list, bottomContainer.flipBtn, svX, svY, -1f, 0x00000000);
            addViewGlass(list, bottomContainer.modeSwitcher, svX, svY, -1f, 0x00000000);
        }

        if (gridOverlay != null) {
            float topSafe = 0f;
            if (topArea.formatPill != null && topArea.formatPill.getHeight() > 0) {
                float[] fpPos = getUnrotatedPosInRoot(topArea.formatPill);
                topSafe = fpPos[1] - svY + topArea.formatPill.getHeight();
            }
            float botSafe = 0f;
            if (bottomContainer.zoomWheel != null && bottomContainer.zoomWheel.getHeight() > 0) {
                float[] zwPos = getUnrotatedPosInRoot(bottomContainer.zoomWheel);
                android.graphics.RectF cr = bottomContainer.zoomWheel.getCapsuleLocalRect();
                botSafe = (cr.height() > 4f) ? (zwPos[1] - svY + cr.top) : (zwPos[1] - svY);
            } else if (bottomContainer.shutterBtn != null && bottomContainer.shutterBtn.getHeight() > 0) {
                float[] shPos = getUnrotatedPosInRoot(bottomContainer.shutterBtn);
                botSafe = shPos[1] - svY;
            }
            gridOverlay.setVerticalSafeBounds(topSafe, botSafe);
        }

        return list;
    }

    /**
     * Computes exact unrotated bounds inside screen so rotated circular buttons (like bottomContainer.flipBtn at 90/180/270 deg)
     * NEVER drift off-center from their live GL Liquid Glass circles!
     */
    private float[] getUnrotatedPosInRoot(View v) {
        float x = 0f;
        float y = 0f;
        View cur = v;
        while (cur != null && cur != screen) {
            x += cur.getLeft() + cur.getTranslationX() - cur.getScrollX();
            y += cur.getTop() + cur.getTranslationY() - cur.getScrollY();
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return new float[]{x, y};
    }

    private void addViewGlass(List<GlVideoEngine.GlassShape> list, View v, float svX, float svY, float radiusPx, int tintArgb) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        float[] pos = getUnrotatedPosInRoot(v);
        float l = pos[0] - svX;
        float t = pos[1] - svY;
        float r = l + v.getWidth();
        float b = t + v.getHeight();
        float rad = radiusPx < 0f ? Math.min(r - l, b - t) * 0.5f : radiusPx;
        list.add(new GlVideoEngine.GlassShape(l, t, r, b, rad, tintArgb));
    }
}
