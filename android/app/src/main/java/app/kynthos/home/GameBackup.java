package app.kynthos.home;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/** The words under "Back up saves now" on a game's page (round 57): when the saves were last copied. */
final class GameBackup {
    private static final String[] DAYS = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};
    private static final String[] MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    private static final int WEEK_DAYS = 6;

    private GameBackup() {}

    /** "last backup today", "... Saturday" within the last week, else "... 3 Nov"; no backup yet says so. */
    static String line(String iso, long nowMs, TimeZone zone) {
        long at = GamePageLogic.parseIsoTimestamp(iso);
        if (at <= 0L || at > nowMs) return "no backup yet";
        Calendar then = Calendar.getInstance(zone, Locale.US);
        then.setTimeInMillis(at);
        Calendar now = Calendar.getInstance(zone, Locale.US);
        now.setTimeInMillis(nowMs);
        int days = daysBetween(then, now);
        if (days == 0) return "last backup today";
        if (days == 1) return "last backup yesterday";
        if (days <= WEEK_DAYS) return "last backup " + DAYS[then.get(Calendar.DAY_OF_WEEK) - 1];
        return "last backup " + then.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[then.get(Calendar.MONTH)];
    }

    /** Whole calendar days from {@code then} to {@code now}. */
    private static int daysBetween(Calendar then, Calendar now) {
        Calendar a = (Calendar) then.clone();
        Calendar b = (Calendar) now.clone();
        for (Calendar c : new Calendar[]{a, b}) {
            c.set(Calendar.HOUR_OF_DAY, 12);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
        }
        return (int) Math.round((b.getTimeInMillis() - a.getTimeInMillis()) / 86_400_000.0);
    }
}
