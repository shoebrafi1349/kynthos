package app.kynthos.home;

import android.content.Context;
import android.os.SystemClock;

/**
 * Remembers the tile you left (round 19 "remember the last tile"): after Android kills Home to save
 * memory (a long stream), Kynthos opens with the focus on that tile, not the first one. The tile is the
 * focused view's tag ("app:pkg", "cw:key", "hero:play"). A restart of the TV forgets it (uptime goes
 * backwards), and so does a gap of half a day.
 */
final class LastTile {
    private static final String PREFS = "kynthos_last_tile";
    /** Older than this and the user starts at the top again. */
    static final long MAX_AGE_MS = 12 * 3_600_000L;

    private LastTile() {}

    /**
     * Whether a tile saved at {@code savedUptimeMs} (SystemClock.elapsedRealtime then) still counts at
     * {@code nowUptimeMs}. A later clock that is smaller means the TV restarted since.
     */
    static boolean shouldRestore(long savedUptimeMs, long nowUptimeMs) {
        if (savedUptimeMs <= 0 || nowUptimeMs < savedUptimeMs) return false;
        return nowUptimeMs - savedUptimeMs <= MAX_AGE_MS;
    }

    /** Whether this tag is worth remembering: a real tile, not a panel line or the status bar. */
    static boolean worthSaving(Object tag) {
        if (!(tag instanceof String)) return false;
        String t = (String) tag;
        return t.startsWith("app:") || t.startsWith("cw:") || t.startsWith("hero:") || t.startsWith("gm:");
    }

    static void save(Context c, Object tag) {
        if (!worthSaving(tag)) return;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("tag", (String) tag)
                .putLong("at", SystemClock.elapsedRealtime())
                .apply();
    }

    /** The tag to put the focus on after a cold start, or null for the top. */
    static String restore(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String tag = p.getString("tag", null);
        if (tag == null || !shouldRestore(p.getLong("at", 0), SystemClock.elapsedRealtime())) return null;
        return tag;
    }
}
