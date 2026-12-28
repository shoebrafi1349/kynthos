package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Calendar;

/**
 * The phone's copy of the "When a check appears" rules, so a check
 * notification can honour "Notify the phone" and quiet hours (00:00-08:00,
 * local time) without asking the PC first.
 */
final class KynthosVerifyRules {
    private static final String PREFS = "kynthos_verify";
    private static final int QUIET_UNTIL_HOUR = 8;

    private KynthosVerifyRules() {}

    static void remember(Context c, KynthosApi.VerifyRules r) {
        if (r == null) return;
        prefs(c).edit().putBoolean("notify", r.notify).putBoolean("quiet", r.quiet_hours).apply();
    }

    /** Whether a "check needed" notification should be shown right now. */
    static boolean shouldNotify(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("notify", true)) return false;
        if (!p.getBoolean("quiet", false)) return true;
        return Calendar.getInstance().get(Calendar.HOUR_OF_DAY) >= QUIET_UNTIL_HOUR;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
