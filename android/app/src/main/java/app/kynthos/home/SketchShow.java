package app.kynthos.home;

/**
 * When the Family home shows its one sketch (round 53, 2026-11-08). The phone sets it with a
 * {@code board.visibility} message: always, off, until a time (24 h, 48 h), or between two dates. The TV
 * shows no timer text; it simply hides the card outside the window. Times are epoch milliseconds.
 */
final class SketchShow {
    static final String ALWAYS = "always";
    static final String OFF = "off";
    static final String UNTIL = "until";
    static final String WINDOW = "window";

    final String mode;
    final long from;
    final long until;

    private SketchShow(String mode, long from, long until) {
        this.mode = mode;
        this.from = from;
        this.until = until;
    }

    static SketchShow always() {
        return new SketchShow(ALWAYS, 0, 0);
    }

    /** From a saved or received setting; anything unknown or broken falls back to always (today's behaviour). */
    static SketchShow of(String mode, long from, long until) {
        if (OFF.equals(mode)) return new SketchShow(OFF, 0, 0);
        if (UNTIL.equals(mode) && until > 0) return new SketchShow(UNTIL, 0, until);
        if (WINDOW.equals(mode) && from > 0 && until > from) return new SketchShow(WINDOW, from, until);
        return always();
    }

    /** Shown for {@code hours} from {@code now} (the phone's 24 and 48 hour choices). */
    static SketchShow forHours(long now, int hours) {
        return of(UNTIL, 0, now + hours * 3_600_000L);
    }

    /** The data of a {@code board.visibility} message, as the PC accepts it. */
    String toJson() {
        switch (mode) {
            case OFF:
                return "{\"mode\":\"off\"}";
            case UNTIL:
                return "{\"mode\":\"until\",\"until\":" + until + "}";
            case WINDOW:
                return "{\"mode\":\"window\",\"from\":" + from + ",\"until\":" + until + "}";
            default:
                return "{\"mode\":\"always\"}";
        }
    }

    boolean showsAt(long now) {
        switch (mode) {
            case OFF:
                return false;
            case UNTIL:
                return now < until;
            case WINDOW:
                return now >= from && now < until;
            default:
                return true;
        }
    }

    /**
     * When the answer of {@link #showsAt} next changes after {@code now}, or -1 when it never will. The home
     * schedules one check for that moment instead of polling.
     */
    long nextChangeAfter(long now) {
        if (UNTIL.equals(mode)) return now < until ? until : -1;
        if (WINDOW.equals(mode)) {
            if (now < from) return from;
            return now < until ? until : -1;
        }
        return -1;
    }
}
