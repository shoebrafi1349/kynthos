package app.kynthos.home;

/**
 * The rules of the phone's notice bar (round 67), kept free of Android so they are tested: how long it stays, which
 * dot colour a kind gets, and the plain words for an outcome ("Sent", "On the TV", "Queued"). The bar itself is
 * {@link KynthosNotice}.
 */
final class NoticeLogic {
    /** The status dot: ok (green), waiting (amber), error (red). */
    enum Kind { OK, WAITING, ERROR }

    static final long HIDE_MS = 3_000;
    static final long HIDE_WITH_ACTION_MS = 6_000;
    /** A notice longer than this is cut so it never grows into a banner. */
    static final int TEXT_MAX = 90;

    private NoticeLogic() {}

    /** 3 seconds, or 6 when the notice has an action to reach. */
    static long hideDelayMs(boolean hasAction) {
        return hasAction ? HIDE_WITH_ACTION_MS : HIDE_MS;
    }

    /** The text as shown: one line, trimmed, cut with an ellipsis past {@link #TEXT_MAX}. */
    static String clean(String message) {
        if (message == null) return "";
        String s = message.replace('\n', ' ').trim();
        return s.length() > TEXT_MAX ? s.substring(0, TEXT_MAX - 1).trim() + "…" : s;
    }

    /** The word for a change the hub accepted: it may still be on its way to the TV. */
    static String sent(String what) {
        return what + " · sent";
    }

    /** The word once the TV's own state shows the change. */
    static String onTv(String what) {
        return what + " · on the TV";
    }

    /** The word when the TV did not follow in time (it is off or asleep): the hub keeps it. */
    static String queued(String what) {
        return what + " · queued, applies when the TV wakes";
    }
}
