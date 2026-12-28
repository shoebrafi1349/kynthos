package app.kynthos.home;

/**
 * The play check for a game that is paused on the PC with its virtual screen gone (round-18 guard).
 * Pure logic: whether to ask, the words, and the wait for the PC to let the old session go.
 */
final class ScreenGuard {
    private ScreenGuard() {}

    static final String TEXT = "The game is paused on your PC, but its screen is gone, so it cannot continue here. "
            + "Start it again? Anything you had not saved in the game is lost.";
    static final String START_AGAIN = "Start again";
    static final String CANCEL = "Cancel";
    static final String EYEBROW = "Game paused";

    /** How long the PC may take to let the old session go, and how often to look. */
    static final long WAIT_MS = 25_000; // the PC polls the host every 10 s
    static final long POLL_MS = 1_000;

    /**
     * Lets one question or "Start again" run at a time. An entry that was never released (a dialog
     * lost some odd way) expires after {@link #STALE_MS}, so a launch is never blocked for long.
     */
    static final class Gate {
        static final long STALE_MS = 120_000;
        private final java.util.concurrent.atomic.AtomicLong enteredAt = new java.util.concurrent.atomic.AtomicLong(-1);

        /** True when the caller now holds the gate. */
        boolean tryEnter(long nowMs) {
            long was = enteredAt.get();
            if (was >= 0 && nowMs - was < STALE_MS) return false;
            return enteredAt.compareAndSet(was, nowMs);
        }

        void exit() {
            enteredAt.set(-1);
        }
    }

    /** True only for this game, paused with its screen gone, and not the Desktop. Anything else: carry on. */
    static boolean decide(KynthosApi.CurrentSession session, String gameApolloUuid, boolean isDesktop) {
        if (session == null || isDesktop) return false;
        if (isBlank(gameApolloUuid) || isBlank(session.app_uuid)) return false;
        if (!session.app_uuid.equalsIgnoreCase(gameApolloUuid)) return false;
        return Boolean.TRUE.equals(session.screen_lost);
    }

    static String title(String game) {
        return (isBlank(game) ? "The game" : KynthosText.spokenTitle(game)) + " lost its screen";
    }

    static String closingLine(String game) {
        return "Closing " + (isBlank(game) ? "the game" : KynthosText.spokenTitle(game))
                + ", then starting it fresh. About 20 seconds.";
    }

    interface Fetcher {
        KynthosApi.CurrentSession fetch() throws Exception;
    }

    interface Clock {
        long now();

        void sleep(long ms) throws InterruptedException;
    }

    /**
     * Polls until the PC reports no session, or a different app, or the time is up. A failed look
     * counts as "not yet". True when the old session is gone.
     */
    static boolean waitUntilGone(Fetcher fetcher, String appUuid, Clock clock, long timeoutMs, long pollMs) {
        long start = clock.now();
        while (clock.now() - start < timeoutMs) {
            if (isGone(fetcher, appUuid)) return true;
            try {
                clock.sleep(pollMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static boolean isGone(Fetcher fetcher, String appUuid) {
        try {
            KynthosApi.CurrentSession s = fetcher.fetch();
            return s == null || isBlank(s.app_uuid) || !s.app_uuid.equalsIgnoreCase(appUuid);
        } catch (Exception e) {
            return false;
        }
    }

    /** The real clock. */
    static final Clock SYSTEM = new Clock() {
        @Override public long now() { return System.currentTimeMillis(); }

        @Override public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
    };

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
