package app.kynthos.home;

/**
 * The layout the phone's Wall Studio is showing live (round 65, {@code wall.layout.preview}). It is held in memory
 * only: the saved wall is never touched, a preview ends when a layout is saved or after {@link #LIFE_MS}, and a
 * restart of the app forgets it. Time is passed in so the rule can be tested.
 */
final class LayoutPreview {
    static final long LIFE_MS = 2 * 60_000L;

    private static KynthosLayout layout;
    private static long at;

    private LayoutPreview() {}

    static synchronized void set(KynthosLayout next, long nowMs) {
        layout = next;
        at = nowMs;
    }

    static synchronized void clear() {
        layout = null;
    }

    /** The preview still on show at {@code nowMs}, or null. */
    static synchronized KynthosLayout current(long nowMs) {
        if (layout == null) return null;
        if (nowMs - at > LIFE_MS) {
            layout = null;
            return null;
        }
        return layout;
    }

    /** True while a live preview from the phone is on show (the TV tells phones, so the Studio can say it ended). */
    static boolean active(long nowMs) {
        return current(nowMs) != null;
    }

    private static android.os.Handler ender;
    private static Runnable ending;

    /** Pushes the wall once the preview has run out, so phones read "no preview" instead of waiting for a change. */
    static synchronized void scheduleEnd(android.content.Context c) {
        android.content.Context app = c.getApplicationContext();
        if (ender == null) ender = new android.os.Handler(android.os.Looper.getMainLooper());
        if (ending != null) ender.removeCallbacks(ending);
        ending = () -> {
            if (!active(System.currentTimeMillis())) WallSync.push(app);
        };
        ender.postDelayed(ending, LIFE_MS + 1_500L);
    }

    /** The layout to draw: a live preview if there is one, otherwise the saved wall's. */
    static KynthosLayout effective(KynthosWall wall, long nowMs) {
        KynthosLayout p = current(nowMs);
        return p != null ? p : wall.layout;
    }
}
