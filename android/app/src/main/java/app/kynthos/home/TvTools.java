package app.kynthos.home;

import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/**
 * On the TV: what a phone's "TV tools" ask for (tv.tool, round 57). Only the four tools the PC lets through
 * are known; anything else does nothing. Switching wireless debugging needs WRITE_SECURE_SETTINGS (the launcher
 * holds it); without it nothing changes and false comes back.
 */
final class TvTools {
    private static final String ADB_WIFI = "adb_wifi_enabled";
    private static final String ADB = "adb_enabled";

    private TvTools() {}

    /** The Settings screen a tool opens, or null for a tool that is not a screen. */
    static String screenFor(String tool) {
        if (TvEvent.TOOL_SETTINGS.equals(tool)) return Settings.ACTION_SETTINGS;
        if (TvEvent.TOOL_DEV_OPTIONS.equals(tool)) return Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS;
        return null;
    }

    /** Does the tool. Returns false when it was unknown or the TV refused. */
    static boolean run(Context c, String tool) {
        String screen = screenFor(tool);
        try {
            if (screen != null) {
                c.startActivity(new Intent(screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            }
            if (TvEvent.TOOL_ADB_ON.equals(tool) || TvEvent.TOOL_ADB_OFF.equals(tool)) {
                int value = TvEvent.TOOL_ADB_ON.equals(tool) ? 1 : 0;
                if (value == 1) Settings.Global.putInt(c.getContentResolver(), ADB, 1);
                return Settings.Global.putInt(c.getContentResolver(), ADB_WIFI, value);
            }
        } catch (RuntimeException e) {
            return false; // no grant, or no such screen on this TV
        }
        return false;
    }
}