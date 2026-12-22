package id.ginkgo.cinezoom.gl;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.view.Surface;

public class EglCore {
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLConfig eglConfig = null;
    private EGLSurface dummySurface = EGL14.EGL_NO_SURFACE;

    public EglCore() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw new RuntimeException("Unable to get EGL14 display");
        }
        int[] version = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw new RuntimeException("Unable to initialize EGL14");
        }

        int[] attribList = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, configs.length, numConfigs, 0)
                || numConfigs[0] <= 0) {
            throw new RuntimeException("Unable to find RGB8888 recordable EGLConfig");
        }
        eglConfig = configs[0];

        int[] ctxAttribs = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
        };
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new RuntimeException("Unable to create EGLContext");
        }

        int[] pbufAttribs = {
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
        };
        dummySurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufAttribs, 0);
        makeCurrent(dummySurface);
    }

    public EGLSurface createWindowSurface(Surface surface) {
        if (surface == null || !surface.isValid() || eglDisplay == EGL14.EGL_NO_DISPLAY) {
            return null;
        }
        try {
            int[] surfaceAttribs = {EGL14.EGL_NONE};
            EGLSurface eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, surfaceAttribs, 0);
            if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
                return null;
            }
            return eglSurface;
        } catch (Exception e) {
            return null;
        }
    }

    public void destroySurface(EGLSurface surface) {
        if (surface != null && surface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) == surface) {
                makeCurrent(dummySurface);
            }
            EGL14.eglDestroySurface(eglDisplay, surface);
        }
    }

    public void makeCurrent(EGLSurface surface) {
        EGLSurface target = (surface != null && surface != EGL14.EGL_NO_SURFACE) ? surface : dummySurface;
        EGL14.eglMakeCurrent(eglDisplay, target, target, eglContext);
    }

    public void makeDummyCurrent() {
        makeCurrent(dummySurface);
    }

    public boolean swapBuffers(EGLSurface surface) {
        return EGL14.eglSwapBuffers(eglDisplay, surface);
    }

    public void setPresentationTime(EGLSurface surface, long nsecs) {
        EGLExt.eglPresentationTimeANDROID(eglDisplay, surface, nsecs);
    }

    public void release() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (dummySurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, dummySurface);
                dummySurface = EGL14.EGL_NO_SURFACE;
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(eglDisplay);
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
    }
}
