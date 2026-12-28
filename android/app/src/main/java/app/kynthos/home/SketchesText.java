package app.kynthos.home;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The words of the phone's Sketches screen (round 53): which timer choice a setting is, and the line under the
 * choices ("Showing until Mon 9 Nov, 7:42 pm"). The TV never shows any of this. Pure, unit tested.
 */
final class SketchesText {
    /** The four choices, in the order of the buttons. */
    static final String[] CHOICES = {"Always", "24 hours", "48 hours", "Dates"};

    private SketchesText() {}

    /** Which button a setting lights up: 0 always, 1 and 2 for an end time about 24 or 48 hours from when it was set, 3 dates. */
    static int choiceOf(SketchShow s, int savedChoice) {
        if (SketchShow.WINDOW.equals(s.mode)) return 3;
        if (SketchShow.UNTIL.equals(s.mode)) return savedChoice == 2 ? 2 : 1;
        return 0;
    }

    /** The line under the choices. */
    static String line(SketchShow s, long now, TimeZone zone) {
        if (SketchShow.OFF.equals(s.mode)) return "Hidden on the TV";
        if (SketchShow.UNTIL.equals(s.mode)) {
            return now < s.until ? "Showing until " + when(s.until, zone) : "Hidden on the TV (the time ran out)";
        }
        if (SketchShow.WINDOW.equals(s.mode)) {
            if (now >= s.until) return "Hidden on the TV (the dates are over)";
            return "Showing " + day(s.from, zone) + " to " + day(s.until - 1, zone);
        }
        return "Showing until you turn it off";
    }

    /** "Mon 9 Nov, 7:42 pm". */
    static String when(long millis, TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat("EEE d MMM, h:mm a", Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(millis)).replace("AM", "am").replace("PM", "pm");
    }

    /** "Sun 8 Nov". */
    static String day(long millis, TimeZone zone) {
        SimpleDateFormat f = new SimpleDateFormat("EEE d MMM", Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(millis));
    }

    /** The window for two picked days: from the start of the first to the end of the last (both included). */
    static SketchShow dates(int y1, int m1, int d1, int y2, int m2, int d2, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone);
        c.clear();
        c.set(y1, m1, d1, 0, 0, 0);
        long from = c.getTimeInMillis();
        c.clear();
        c.set(y2, m2, d2, 0, 0, 0);
        c.add(Calendar.DAY_OF_MONTH, 1);
        long until = c.getTimeInMillis();
        return SketchShow.of(SketchShow.WINDOW, from, until);
    }
}
