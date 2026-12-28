package app.kynthos.home;

import android.content.Context;
import android.os.Build;
import android.view.Display;
import android.view.WindowManager;

/**
 * The opt-in 120 fps stream for a phone at home. The decisions are plain functions so they can be
 * tested; the Context helpers only read the display and the saved choice. The choice is off unless
 * the person turns it on in the More screen, so nobody's current frame rate changes.
 */
final class StreamFps {
    static final int HIGH_FPS = 120;
    /** A display mode counts as 120 Hz from this rate (some panels report 119.88). */
    static final float MIN_HIGH_HZ = 119f;
    /** 120 fps carries twice the frames, so the profile's bitrate is scaled by this share. */
    static final float HIGH_FPS_BITRATE_SCALE = 1.5f;

    private static final String PREFS = "kynthos_stream_tools";
    private static final String KEY_FPS = "home_fps";

    private StreamFps() {}

    // ------------------------------------------------------------ pure logic

    /** 120 is offered on a phone (not the TV), on the home network, whose display has a 120 Hz mode. */
    static boolean isOffered(boolean isTv, boolean atHome, float maxDisplayHz) {
        return !isTv && atHome && maxDisplayHz >= MIN_HIGH_HZ;
    }

    /** 120 fps is used only when offered and chosen; otherwise the stream keeps its usual rate. */
    static boolean isActive(boolean offered, int savedFps) {
        return offered && savedFps == HIGH_FPS;
    }

    /** The profile's bitrate at 120 fps: one and a half times, rounded to the 0.5 Mb/s step. */
    static int scaleKbps(int baseKbps) {
        int step = StreamQuality.ROUND_KBPS;
        return Math.round(baseKbps * HIGH_FPS_BITRATE_SCALE / step) * step;
    }

    // ------------------------------------------------------------ device and saved choice

    /** The highest refresh rate any display mode of the main display offers (0 when unknown). */
    static float maxDisplayHz(Context c) {
        WindowManager wm = c.getSystemService(WindowManager.class);
        Display d = wm == null ? null : wm.getDefaultDisplay();
        if (d == null) return 0f;
        float best = d.getRefreshRate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            for (Display.Mode m : d.getSupportedModes()) best = Math.max(best, m.getRefreshRate());
        }
        return best;
    }

    static boolean isOffered(Context c) {
        return isOffered(KynthosTv.isTv(c), StreamProfile.atHome(c), maxDisplayHz(c));
    }

    /** Would a stream started now use 120 fps? Reads the display, network and saved choice. */
    static boolean isActive(Context c) {
        return isActive(isOffered(c), saved(c));
    }

    /**
     * What the stream that started last decided. The More screen can change the saved choice
     * mid-stream; that only counts from the next start, so the running stream keeps its own
     * quality key and base bitrate.
     */
    private static volatile Boolean streamHigh;

    static void markStream(boolean high) {
        streamHigh = high;
    }

    /** 120 fps for the running stream (or, before any stream has started, for one started now). */
    static boolean isActiveInStream(Context c) {
        Boolean h = streamHigh;
        return h != null ? h : isActive(c);
    }

    static int saved(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_FPS, 0);
    }

    /** 0 = the usual rate, {@link #HIGH_FPS} = 120. */
    static void save(Context c, int fps) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_FPS, fps).apply();
    }
}
