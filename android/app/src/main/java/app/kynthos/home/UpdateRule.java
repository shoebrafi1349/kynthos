package app.kynthos.home;

/**
 * When a Kynthos update is offered on its own. "Later" only hides that version until the app is
 * started again (the choice is held in memory, never saved), so a postponed update is asked about
 * again on the next start. Plain Java so it can be unit tested.
 */
final class UpdateRule {
    private UpdateRule() {}

    /** The version code the person put off in this run of the app; 0 for none. */
    private static volatile long postponedThisRun;

    static void postpone(long versionCode) {
        postponedThisRun = versionCode;
    }

    static long postponed() {
        return postponedThisRun;
    }

    /** True when {@code offered} is newer than what is installed and was not put off in this run. */
    static boolean shouldOffer(long offered, long installed, long postponed) {
        return offered > installed && offered > postponed;
    }

    /** Checks on its own at most this often. */
    static final long CHECK_EVERY_MS = 10 * 60 * 1000L;

    /** True when the last check was long enough ago (or never: 0). */
    static boolean isCheckDue(long nowMs, long lastCheckMs) {
        return nowMs - lastCheckMs >= CHECK_EVERY_MS;
    }

    private static final double MB = 1048576.0;
    /** Under this many elapsed milliseconds no speed is known yet. */
    private static final long MIN_ELAPSED_MS = 500;
    /** Waits shorter than this many seconds are told in seconds, longer ones in minutes. */
    private static final long SECONDS_UNTIL_MINUTES = 90;

    /** 0 to 1: how much of the update is here. The expected size stands in until the PC states the total. */
    static double fraction(long done, long total, long expected) {
        long t = total > 0 ? total : expected;
        return t <= 0 ? 0 : Math.min(1, Math.max(0, done) / (double) t);
    }

    /** "18 of 41 MB · about 20 s": the progress line; "starting" until a speed is known. */
    static String progressLine(long done, long total, long expected, long elapsedMs) {
        long t = total > 0 ? total : expected;
        String size = t > 0
                ? String.format(java.util.Locale.US, "%d of %d MB", Math.round(done / MB), Math.round(t / MB))
                : String.format(java.util.Locale.US, "%d MB", Math.round(done / MB));
        if (done <= 0 || t <= 0 || elapsedMs < MIN_ELAPSED_MS) return size + " · starting";
        long left = Math.round((t - done) / (done / (double) elapsedMs) / 1000.0);
        String eta = left < SECONDS_UNTIL_MINUTES
                ? "about " + Math.max(1, left) + " s"
                : "about " + Math.round(left / 60.0) + " min";
        return size + " · " + eta;
    }
}
