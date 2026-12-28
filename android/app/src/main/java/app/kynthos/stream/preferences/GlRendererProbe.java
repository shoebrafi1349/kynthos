package app.kynthos.stream.preferences;

import android.content.Context;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;

import app.kynthos.stream.LimeLog;

/**
 * Reads the phone's GPU name once and saves it in {@link GlPreferences}. The video decoder rules
 * (is this Qualcomm HEVC decoder a good one, how many slices per frame) depend on it. The old
 * the stream engine home screen fetched it; Kynthos never opens that screen, so the name stayed empty and every
 * Snapdragon phone was treated as an old one (HEVC off, four slices). This reads it with a tiny
 * off-screen GL context, no window needed.
 */
public final class GlRendererProbe {
    private GlRendererProbe() {}

    /** Fills in the saved GPU name when it is missing or the phone's software changed. Safe to call often. */
    public static void ensure(Context context) {
        GlPreferences prefs = GlPreferences.readPreferences(context);
        if (prefs.savedFingerprint.equals(Build.FINGERPRINT) && !prefs.glRenderer.isEmpty()) {
            return;
        }
        String renderer = read();
        if (renderer == null || renderer.isEmpty()) {
            LimeLog.warning("Could not read the GL renderer");
            return;
        }
        prefs.glRenderer = renderer;
        prefs.savedFingerprint = Build.FINGERPRINT;
        prefs.writePreferences();
        LimeLog.info("Fetched GL Renderer: " + renderer);
    }

    private static String read() {
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY) return null;
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null;

        EGLContext gl = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            int[] wanted = {
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            if (!EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) || count[0] == 0) return null;

            gl = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                    new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (gl == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE) return null;
            if (!EGL14.eglMakeCurrent(display, surface, surface, gl)) return null;
            return GLES20.glGetString(GLES20.GL_RENDERER);
        } catch (RuntimeException e) {
            LimeLog.warning("GL renderer probe failed: " + e);
            return null;
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
            if (gl != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, gl);
        }
    }
}
