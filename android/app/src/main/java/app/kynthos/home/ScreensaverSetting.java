package app.kynthos.home;

import android.content.Context;
import android.provider.Settings;

/**
 * U1: the TV's own Settings line for the Kynthos screensaver. Round 58 keeps the on/off in the Family wall's
 * screensaver settings (the same value the phones edit), so this line goes through that store and then asks the
 * system to use, or stop using, the Kynthos saver. Needs WRITE_SECURE_SETTINGS for the system part.
 */
final class ScreensaverSetting {
    private static final String ENABLED = "screensaver_enabled";

    private ScreensaverSetting() {}

    static boolean isOn(Context c) {
        return WallStore.load(c).settings.on && ScreensaverSetup.isSet(c) && ScreensaverSetup.isEnabled(c);
    }

    /** The Settings line's value: Kynthos is the saver, it is wanted but the TV needs one step, or off. */
    static String statusLine(Context c) {
        return statusLine(WallStore.load(c).settings.on, ScreensaverSetup.isSet(c) && ScreensaverSetup.isEnabled(c));
    }

    /** Pure, unit tested: wanted and set is "Kynthos, on"; wanted but not set is "one step left". */
    static String statusLine(boolean wanted, boolean set) {
        if (wanted && set) return "Kynthos, on";
        return wanted ? "one step left" : "off";
    }

    /** True when the system accepted it; false when the TV refused (no WRITE_SECURE_SETTINGS grant). */
    static boolean set(Context c, boolean on) {
        com.google.gson.JsonObject data = new com.google.gson.JsonObject();
        data.addProperty("on", on);
        WallStore.apply(c, "screensaver.set", data, System.currentTimeMillis());
        if (on) return ScreensaverSetup.trySet(c);
        try {
            Settings.Secure.putInt(c.getContentResolver(), ENABLED, 0);
            return true;
        } catch (SecurityException refused) {
            return false;
        }
    }
}
