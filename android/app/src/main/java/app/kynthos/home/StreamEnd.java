package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Remembers that a stream ended on this device, so the launcher that comes back to the front can refresh
 * the Tonight row at once (TonightRow.refreshIfDue(true)). The stream window marks, the launcher takes.
 */
final class StreamEnd {
    private static final String PREFS = "kynthos_stream_end";
    private static final String KEY_ENDED = "ended_ms";
    private static final String KEY_TAKEN = "taken_ms";

    private StreamEnd() { }

    /** A stream just ended. */
    static void mark(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_ENDED, System.currentTimeMillis()).apply();
    }

    /** True once per ended stream: the launcher asks this on every return to the front. */
    static boolean take(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long ended = p.getLong(KEY_ENDED, 0L);
        long taken = p.getLong(KEY_TAKEN, 0L);
        if (!isPending(ended, taken)) return false;
        p.edit().putLong(KEY_TAKEN, ended).apply();
        return true;
    }

    /** An end is pending when one was marked and has not been taken yet. */
    static boolean isPending(long endedMs, long takenMs) {
        return endedMs > 0L && endedMs != takenMs;
    }
}
