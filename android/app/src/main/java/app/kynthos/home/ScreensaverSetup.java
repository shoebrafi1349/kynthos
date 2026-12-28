package app.kynthos.home;

import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;

/**
 * Makes Kynthos the TV's screensaver (round 58). The launcher already holds WRITE_SECURE_SETTINGS (granted once
 * over adb), which is enough to write the two Android settings. Where that is not granted, nothing is written
 * and the caller opens Android's Screensaver page (Settings.ACTION_DREAM_SETTINGS) with a plain-words step.
 */
final class ScreensaverSetup {
    private static final String COMPONENTS = "screensaver_components";
    private static final String ENABLED = "screensaver_enabled";
    private static final String ACTIVATE_ON_SLEEP = "screensaver_activate_on_sleep";
    private static final String DREAM_CLASS = "app.kynthos.home.KynthosDreamService";

    private ScreensaverSetup() {}

    static String flatComponent(Context c) {
        return new ComponentName(c.getPackageName(), DREAM_CLASS).flattenToString();
    }

    /** True when the system's saver list already names Kynthos. */
    static boolean isSet(Context c) {
        try {
            String now = Settings.Secure.getString(c.getContentResolver(), COMPONENTS);
            return isOurs(now, flatComponent(c));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** True when Android's screensaver switch (screensaver_enabled) is on. */
    static boolean isEnabled(Context c) {
        try {
            return Settings.Secure.getInt(c.getContentResolver(), ENABLED, 0) != 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Pure check, unit tested: the stored list (comma separated) starts with Kynthos. */
    static boolean isOurs(String stored, String flat) {
        if (stored == null || flat == null) return false;
        String first = stored.split(",")[0].trim();
        return first.equals(flat);
    }

    /** The system's idle wait, in milliseconds, for "Start after" minutes (the phone's editor offers 5 to 30). */
    static long timeoutMs(int afterMin) {
        return Math.max(1, Math.min(60, afterMin)) * 60_000L;
    }

    /**
     * Makes the system start its saver after the phone's "Start after" wait. Needs WRITE_SECURE_SETTINGS (the
     * same one-time adb grant); false and nothing changed without it. Not verified on the TV yet: the wait the
     * TV's own Screensaver page shows is Settings.System.SCREEN_OFF_TIMEOUT on stock Android.
     */
    static boolean trySetTimeout(Context c, int afterMin) {
        try {
            long ms = timeoutMs(afterMin);
            if (Settings.System.getLong(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, -1L) == ms) return true;
            return Settings.System.putLong(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, ms);
        } catch (SecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Android's developer option "Stay awake" (stay_on_while_plugged_in, a TV is always plugged in) keeps the screen
     * on for ever, so the idle wait never ends and no saver starts (found on the Sharp TV 2026-11-13). Pure check.
     */
    static boolean staysAwake(int stayOnWhilePluggedIn) {
        return stayOnWhilePluggedIn != 0;
    }

    /** Switches Stay awake off while the saver is wanted; false when it is already off or the OS refuses. */
    static boolean clearStayAwake(Context c) {
        try {
            if (!staysAwake(Settings.Global.getInt(c.getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0))) {
                return false;
            }
            return Settings.Global.putInt(c.getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0);
        } catch (SecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /** Writes Kynthos as the saver; false when the OS does not allow it (no permission), nothing changed then. */
    static boolean trySet(Context c) {
        try {
            // The on switch is checked every time, not only the saver's name: after the saver was switched off once,
            // the name was still Kynthos, this returned early, and the TV went black after 5 minutes (2026-11-15).
            if (isSet(c) && isEnabled(c)) return true;
            if (!isSet(c)) Settings.Secure.putString(c.getContentResolver(), COMPONENTS, flatComponent(c));
            Settings.Secure.putInt(c.getContentResolver(), ENABLED, 1);
            Settings.Secure.putInt(c.getContentResolver(), ACTIVATE_ON_SLEEP, 1);
            return isSet(c) && isEnabled(c);
        } catch (SecurityException e) {
            return false;
        }
    }
}
