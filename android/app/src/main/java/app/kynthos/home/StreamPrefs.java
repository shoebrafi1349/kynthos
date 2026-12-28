package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The in-stream tools' own settings (stats pill, hold Select, the first-stream hint). Bitrate
 * choices live in StreamQuality. Part 2 (touch gamepad, keys, skins, macros) keeps its per-game
 * settings in its own store and does not need to touch this one.
 */
final class StreamPrefs {
    private static final String PREFS = "kynthos_stream_tools";
    private static final String KEY_PILL = "pill";
    private static final String KEY_PILL_BIG = "pill_expanded";
    private static final String KEY_HOLD_SELECT = "hold_select";
    private static final String KEY_HOLD_MS = "hold_select_ms";
    private static final String KEY_HINT = "hint_seen_v1";
    private static final String KEY_TV_STATS = "tv_stats";
    private static final String KEY_TV_WARN = "tv_warn";
    private static final String KEY_TOOLS_OPENED = "tv_tools_opened";
    private static final String KEY_RECONNECT = "reconnect";
    private static final String KEY_RECONNECT_MESSAGE = "reconnect_message";
    private static final String KEY_CUSTOM_REFRESH = "custom_refresh_rate";
    private static final String KEY_UNLOCK_FPS = "unlock_fps";

    static final int HOLD_DEFAULT_MS = 700;
    /** The hold times the More screen offers. */
    static final int[] HOLD_CHOICES_MS = {500, 700, 1000};

    private StreamPrefs() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Off by default: the game stays the whole screen until the person asks. */
    static boolean pill(Context c) {
        return p(c).getBoolean(KEY_PILL, false);
    }

    static void setPill(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_PILL, on).apply();
    }

    static boolean pillExpanded(Context c) {
        return p(c).getBoolean(KEY_PILL_BIG, false);
    }

    static void setPillExpanded(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_PILL_BIG, on).apply();
    }

    static boolean holdSelect(Context c) {
        return p(c).getBoolean(KEY_HOLD_SELECT, true);
    }

    static void setHoldSelect(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_HOLD_SELECT, on).apply();
    }

    static int holdMs(Context c) {
        return p(c).getInt(KEY_HOLD_MS, HOLD_DEFAULT_MS);
    }

    static void setHoldMs(Context c, int ms) {
        p(c).edit().putInt(KEY_HOLD_MS, ms).apply();
    }

    /** TV "Show stats": the stats badge stays on screen. Off by default; it still appears when a stream struggles. */
    static boolean tvStats(Context c) {
        return p(c).getBoolean(KEY_TV_STATS, false);
    }

    static void setTvStats(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_TV_STATS, on).apply();
    }

    /** TV "Warn when stream struggles": the badge and the choppy toast appear by themselves. On by default. */
    static boolean tvWarn(Context c) {
        return p(c).getBoolean(KEY_TV_WARN, true);
    }

    static void setTvWarn(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_TV_WARN, on).apply();
    }

    /** The TV hint is shown on every stream start until the tools were opened once. */
    static boolean toolsOpened(Context c) {
        return p(c).getBoolean(KEY_TOOLS_OPENED, false);
    }

    static void setToolsOpened(Context c) {
        p(c).edit().putBoolean(KEY_TOOLS_OPENED, true).apply();
    }

    /** "Reconnect automatically": on by default. See Reconnect. */
    static boolean reconnect(Context c) {
        return p(c).getBoolean(KEY_RECONNECT, true);
    }

    static void setReconnect(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_RECONNECT, on).apply();
    }

    /** "Show a message while reconnecting": on by default. */
    static boolean reconnectMessage(Context c) {
        return p(c).getBoolean(KEY_RECONNECT_MESSAGE, true);
    }

    static void setReconnectMessage(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_RECONNECT_MESSAGE, on).apply();
    }

    static boolean hintSeen(Context c) {
        return p(c).getBoolean(KEY_HINT, false);
    }

    static void setHintSeen(Context c) {
        p(c).edit().putBoolean(KEY_HINT, true).apply();
    }

    /** The Custom page's optional refresh rate as typed ("" = automatic). */
    static String customRefresh(Context c) {
        return p(c).getString(KEY_CUSTOM_REFRESH, "");
    }

    static void setCustomRefresh(Context c, String text) {
        p(c).edit().putString(KEY_CUSTOM_REFRESH, text).apply();
    }

    /** "Unlock all frame rates" on the Custom page: the chips list every rate the screen supports. */
    static boolean unlockFps(Context c) {
        return p(c).getBoolean(KEY_UNLOCK_FPS, false);
    }

    static void setUnlockFps(Context c, boolean on) {
        p(c).edit().putBoolean(KEY_UNLOCK_FPS, on).apply();
    }
}
