package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/** Settings, Notifications: "PC power warnings" (on by default) and "Warn under" (10 to 50, steps of 5). */
final class PowerPrefs {
    static final int MIN_PERCENT = 10;
    static final int MAX_PERCENT = 50;
    static final int STEP_PERCENT = 5;
    static final int DEFAULT_PERCENT = 30;
    static final boolean DEFAULT_ENABLED = true;
    private static final String PREFS = "kynthos_power";
    private static final String KEY_ENABLED = "warn_enabled";
    private static final String KEY_PERCENT = "warn_percent";

    private PowerPrefs() {}

    /** The stored level pulled onto the 10..50 grid of 5s. */
    static int clamp(int percent) {
        int stepped = Math.round(percent / (float) STEP_PERCENT) * STEP_PERCENT;
        return Math.max(MIN_PERCENT, Math.min(MAX_PERCENT, stepped));
    }

    /** One tap of minus (-1) or plus (+1). */
    static int step(int percent, int direction) {
        return clamp(clamp(percent) + direction * STEP_PERCENT);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean(KEY_ENABLED, DEFAULT_ENABLED);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_ENABLED, on).apply();
    }

    static int percent(Context c) {
        return clamp(prefs(c).getInt(KEY_PERCENT, DEFAULT_PERCENT));
    }

    static void setPercent(Context c, int percent) {
        prefs(c).edit().putInt(KEY_PERCENT, clamp(percent)).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
