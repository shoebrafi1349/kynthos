package app.kynthos.home;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The pure rules of the Sketchpad (round 29, frame F): when a picture is saved, how often the live
 * picture is published, and the caption's time text. No Android types, so it is unit tested.
 */
final class SketchLogic {
    /** The picture is saved this long after the last stroke (and at once on board.close). */
    static final long QUIET_SAVE_MS = 3_000;
    /** The live picture is published at most this often while strokes arrive (about 5 per second). */
    static final long PUBLISH_EVERY_MS = 200;
    private static final long DAY_MS = 86_400_000L;
    private static final int WEEK_DAYS = 7;

    private SketchLogic() {}

    /** Whether a live publish is due; {@code lastPublishAt} below 0 means none yet. */
    static boolean publishDue(long lastPublishAt, long now) {
        return lastPublishAt < 0 || now - lastPublishAt >= PUBLISH_EVERY_MS;
    }

    /** How long until the next live publish is due (0 when due now). */
    static long publishWaitMs(long lastPublishAt, long now) {
        if (publishDue(lastPublishAt, now)) return 0;
        return PUBLISH_EVERY_MS - (now - lastPublishAt);
    }

    /** Whether the picture should be saved now: it has strokes not saved yet and the phone paused long enough. */
    static boolean saveDue(boolean dirty, long lastStrokeAt, long now) {
        return dirty && lastStrokeAt >= 0 && now - lastStrokeAt >= QUIET_SAVE_MS;
    }

    /** How long after {@code lastStrokeAt} the save is due, counted from {@code now} (0 when due). */
    static long saveWaitMs(long lastStrokeAt, long now) {
        return Math.max(0, QUIET_SAVE_MS - Math.max(0, now - lastStrokeAt));
    }

    /**
     * When a drawing was saved, for its caption: "Today 5:14 PM", "Yesterday 5:14 PM", "Mon 5:14 PM"
     * within the last week, else "12 Oct 5:14 PM". Empty when the time is unknown.
     */
    static String captionTime(long savedAt, long now, TimeZone zone, boolean is24Hour) {
        if (savedAt <= 0) return "";
        long ago = dayNumber(now, zone) - dayNumber(savedAt, zone);
        String time = KynthosClock.format(savedAt, zone, is24Hour);
        if (ago <= 0) return "Today " + time;
        if (ago == 1) return "Yesterday " + time;
        if (ago < WEEK_DAYS) return pattern(savedAt, zone, "EEE") + " " + time;
        return pattern(savedAt, zone, "d MMM") + " " + time;
    }

    private static long dayNumber(long millis, TimeZone zone) {
        return Math.floorDiv(millis + zone.getOffset(millis), DAY_MS);
    }

    private static String pattern(long millis, TimeZone zone, String p) {
        SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
        f.setTimeZone(zone);
        return f.format(new Date(millis));
    }
}
