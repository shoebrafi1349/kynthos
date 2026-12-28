package app.kynthos.home;

import android.content.Context;
import android.view.InputDevice;

import app.kynthos.stream.binding.input.ControllerHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * Round 63, the "Controller" line. When a Play on TV stream starts, the TV chip says which controller is
 * connected ("Controller: Lumoro connected", gone after a few seconds); the phone's Playing-on-the-TV card
 * tells the person to use the controller on the TV. The start screen marks the launch, the stream window
 * asks whether the stream it just connected is that one.
 */
final class ControllerLine {
    /** How long the TV chip stays up (round-63 mock-up: the fade-out runs four seconds). */
    static final long CHIP_MS = 4000L;
    /** A stream connecting within this long of the start screen's launch is the Play on TV stream. */
    static final long LAUNCH_WINDOW_MS = 90_000L;
    /** The phone card's bold line and the rest of it, as in the mock-up. */
    static final String PHONE_LEAD = "Use the controller on the TV.";
    static final String PHONE_REST = " This phone stays a remote: the TV tab still works, and the game's volume is on the PC tab.";
    private static final int MAX_NAME_CHARS = 24;
    private static final String PREFS = "kynthos_controller_line";
    private static final String KEY_LAUNCHED = "launched_ms";

    private ControllerLine() { }

    /** The start screen is launching a Play on TV stream now. */
    static void markLaunch(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAUNCHED, System.currentTimeMillis()).apply();
    }

    /** True once for the stream that follows a marked launch. */
    static boolean takeLaunch(Context c) {
        long at = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAUNCHED, 0L);
        if (!isRecentLaunch(System.currentTimeMillis(), at)) return false;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAUNCHED, 0L).apply();
        return true;
    }

    static boolean isRecentLaunch(long nowMs, long launchedMs) {
        return launchedMs > 0L && nowMs >= launchedMs && nowMs - launchedMs <= LAUNCH_WINDOW_MS;
    }

    /** The chip text for the first real controller, or null when none is connected. */
    static String chip(List<String> names) {
        if (names == null) return null;
        for (String n : names) {
            String clean = clean(n);
            if (!clean.isEmpty()) return "Controller: " + clean + " connected";
        }
        return null;
    }

    static String clean(String name) {
        if (name == null) return "";
        String s = name.trim().replaceAll("\\s+", " ");
        return s.length() > MAX_NAME_CHARS ? s.substring(0, MAX_NAME_CHARS).trim() : s;
    }

    /** Names of the real (not on-screen) game controllers attached now. */
    static List<String> connectedNames() {
        List<String> out = new ArrayList<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && ControllerHandler.isRealGamepad(d)) out.add(d.getName());
        }
        return out;
    }
}
