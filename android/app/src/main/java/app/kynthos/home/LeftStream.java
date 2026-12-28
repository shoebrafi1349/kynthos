package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/** Remembers when this phone last left a stream, so the Play tab can say how long ago that was. */
public final class LeftStream {
    private static final String FILE = "kynthos_left_stream";

    private LeftStream() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** The stream of {@code appUuid} left the screen now. */
    public static void mark(Context c, String appUuid) {
        if (appUuid == null || appUuid.isEmpty()) return;
        prefs(c).edit().putString("app", appUuid).putLong("at", System.currentTimeMillis()).apply();
    }

    /** When this phone left {@code appUuid}, or 0 when it was not the last one it left. */
    static long leftAt(Context c, String appUuid) {
        SharedPreferences p = prefs(c);
        return appUuid != null && appUuid.equals(p.getString("app", null)) ? p.getLong("at", 0) : 0;
    }
}
