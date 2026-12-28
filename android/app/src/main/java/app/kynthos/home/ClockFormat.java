package app.kynthos.home;

import java.util.Date;
import java.util.TimeZone;

/** The TV home's clock text: the TV's own 12 or 24 hour setting, in the device's own time zone. */
final class ClockFormat {
    private ClockFormat() {
    }

    /** "8:51 PM" or "20:51" (as the TV's setting says) for the device's time zone. */
    static String time(Date when) {
        return time(when, TimeZone.getDefault());
    }

    static String time(Date when, TimeZone zone) {
        return KynthosClock.formatFollowing(when.getTime(), zone);
    }
}
