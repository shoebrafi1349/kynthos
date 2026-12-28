package app.kynthos.home;

/**
 * Back twice ends a Windows Desktop stream on the TV: the first Back says so, a second one within
 * {@link #WINDOW_MS} ends the session. Pure logic, unit tested.
 */
public final class BackTwice {
    public static final String MESSAGE = "Press Back again to end";
    static final long WINDOW_MS = 3000L;

    private long firstAt = -1L;

    /** True when this press is the second one in time (the session should end); otherwise it arms the window. */
    public boolean press(long nowMs) {
        if (firstAt >= 0 && nowMs - firstAt <= WINDOW_MS) {
            firstAt = -1L;
            return true;
        }
        firstAt = nowMs;
        return false;
    }
}
