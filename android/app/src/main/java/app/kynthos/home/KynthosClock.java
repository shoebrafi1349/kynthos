package app.kynthos.home;

import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The one clock format of the TV screens, in the device's time zone. It is 12 hour with AM/PM ("8:51 PM")
 * unless Settings, Clock says 24 hour ("20:51"); the TV's own setting is not used. Every TV screen builds a
 * TvUi, which calls {@link #follow}, so the setting is read once per screen and {@link #now()} needs
 * no Context.
 */
final class KynthosClock {
    private static final String PATTERN_12 = "h:mm a";
    private static final String PATTERN_24 = "HH:mm";
    private static final String DATE_PATTERN = "EEEE d MMMM";

    /** What the TV's Date and time settings say; set by {@link #follow}. 12 hour until told otherwise. */
    private static volatile boolean use24Hour = false;

    private KynthosClock() {}

    /** Reads Kynthos's own Clock choice (Settings; 12 hour unless changed), not the TV's. Cheap; call it whenever a screen starts. */
    static void follow(Context c) {
        use24Hour = KynthosLook.load(c).clock24;
    }

    /** True when the clock shows 24 hour time (the last {@link #follow}). */
    static boolean is24() {
        return use24Hour;
    }

    /** The time now, as the device shows it. */
    static String now() {
        return format(System.currentTimeMillis(), TimeZone.getDefault(), use24Hour);
    }

    /** {@code millis} as the TV's setting says (12 or 24 hour) in {@code zone}. */
    static String formatFollowing(long millis, TimeZone zone) {
        return format(millis, zone, use24Hour);
    }

    /** {@code millis} as "h:mm a" in {@code zone} (no UTC conversion). */
    static String format(long millis, TimeZone zone) {
        return format(millis, zone, false);
    }

    /** {@code millis} as "h:mm a" or, when {@code is24Hour}, "HH:mm" in {@code zone}. */
    static String format(long millis, TimeZone zone, boolean is24Hour) {
        return pattern(millis, zone, is24Hour ? PATTERN_24 : PATTERN_12);
    }

    /** "Saturday 31 October" for the idle screen, in {@code zone}. */
    static String dateLine(long millis, TimeZone zone) {
        return pattern(millis, zone, DATE_PATTERN);
    }

    private static String pattern(long millis, TimeZone zone, String pattern) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(millis));
    }
}
