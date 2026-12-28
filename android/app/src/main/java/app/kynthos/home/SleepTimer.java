package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The TV sleep timer's saved end time. The timer itself is a Handler inside
 * HomeKeyService, which an app update or a restart wipes, so the end time
 * lives in SharedPreferences and the service arms it again when it starts.
 */
final class SleepTimer {
    static final String PREFS = "kynthos_quick";
    static final String KEY = "sleep_at";

    private SleepTimer() {}

    /** Where the end time is kept; SharedPreferences on the TV, a plain field in tests. */
    interface Store {
        long get();

        void put(long endAt);
    }

    /** What arms the timer; the service's Handler on the TV. */
    interface Arm {
        void at(long endAt);
    }

    /** Whole minutes left (rounded up); 0 when nothing is set or the time has passed. */
    static int minutesLeft(long endAt, long now) {
        long left = endAt - now;
        return endAt <= 0 || left <= 0 ? 0 : (int) Math.ceil(left / 60_000.0);
    }

    /** True when a saved end time is still in the future. */
    static boolean isPending(long endAt, long now) {
        return endAt > 0 && endAt > now;
    }

    private static Store prefsStore(Context c) {
        final SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return new Store() {
            @Override
            public long get() {
                return p.getLong(KEY, 0);
            }

            @Override
            public void put(long endAt) {
                p.edit().putLong(KEY, endAt).apply();
            }
        };
    }

    /** The saved end time, or 0 when none. */
    static long load(Context c) {
        return load(prefsStore(c));
    }

    static long load(Store s) {
        return s.get();
    }

    static void save(Context c, long endAt) {
        save(prefsStore(c), endAt);
    }

    /** Saves the end time; a negative value is kept as 0 (none). */
    static void save(Store s, long endAt) {
        s.put(Math.max(0, endAt));
    }

    /**
     * Called when the service starts: arms the saved timer, or clears the saved end time (and so
     * the tile's "in N min" label) when it has already passed.
     */
    static void rearm(Context c, long now) {
        rearm(prefsStore(c), now, HomeKeyService::scheduleSleep);
    }

    static void rearm(Store s, long now, Arm arm) {
        long at = load(s);
        if (at <= 0) return;
        if (isPending(at, now)) {
            arm.at(at);
        } else {
            s.put(0);
        }
    }
}
