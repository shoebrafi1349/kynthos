package app.kynthos.home;

import android.content.Context;

/**
 * "Stream quality for this game" (hold OK on a game): Smooth 8, Balanced 15, Sharp 20 Mb/s or the
 * default, kept per game under the game's host app uuid. It is a bitrate ceiling inside the stream
 * plan's step (it never raises the start).
 */
final class GameQuality {
    private static final String PREFS = "kynthos_game_quality";
    static final int SHARP_KBPS = 20_000;

    /** The four choices, in the order the sheet lists them; 0 means "Use the default". */
    static final int[] CHOICES = {StreamQuality.SMOOTH_KBPS, StreamQuality.BALANCED_KBPS, SHARP_KBPS, 0};

    private GameQuality() {}

    static String label(int kbps) {
        if (kbps == StreamQuality.SMOOTH_KBPS) return "Smooth";
        if (kbps == StreamQuality.BALANCED_KBPS) return "Balanced";
        if (kbps == SHARP_KBPS) return "Sharp";
        return kbps > 0 ? "Custom" : "Use the default";
    }

    /** The sheet's line for a choice, e.g. "Smooth 8"; any other bitrate reads "Custom (12 Mb/s)". */
    static String choiceText(int kbps) {
        if (kbps <= 0) return label(0);
        if (kbps == StreamQuality.SMOOTH_KBPS || kbps == StreamQuality.BALANCED_KBPS || kbps == SHARP_KBPS) {
            return label(kbps) + " " + (kbps / 1000);
        }
        return "Custom (" + Math.round(kbps / 1000f) + " Mb/s)";
    }

    /** The key a game is kept under: its host app uuid, or its library key when it has none. */
    static String keyFor(String appUuid, String gameKey) {
        if (appUuid != null && !appUuid.isEmpty()) return appUuid;
        return gameKey == null ? "" : gameKey;
    }

    /**
     * The one key both the sheet (write) and the stream start (read) use. The stream only knows the
     * host app uuid, so the library key is never part of it; a game with no uuid has no saved choice.
     */
    static String keyForGame(String appUuid) {
        return keyFor(appUuid, null);
    }

    /**
     * The bitrate to start with: this game's choice is a ceiling inside the plan's step
     * ({@code usual}): it can lower the bitrate but never lift it above the step.
     */
    static int start(int usual, int gameKbps) {
        if (gameKbps <= 0) return usual;
        return Math.min(usual, StreamQuality.clamp(gameKbps));
    }

    static int get(Context c, String key) {
        if (key == null || key.isEmpty()) return 0;
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(key, 0);
    }

    /** Every game with a quality of its own: key to kb/s, in the order they were saved. */
    static java.util.Map<String, Integer> all(Context c) {
        java.util.Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, ?> e : c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
            if (e.getValue() instanceof Integer && (Integer) e.getValue() > 0) out.put(e.getKey(), (Integer) e.getValue());
        }
        return out;
    }

    /** The next choice one step left (-1) or right (+1) among Smooth, Balanced and Sharp; the ends stay put. */
    static int step(int kbps, int dir) {
        int[] c = {StreamQuality.SMOOTH_KBPS, StreamQuality.BALANCED_KBPS, SHARP_KBPS};
        int at = 1;
        for (int i = 0; i < c.length; i++) if (c[i] == kbps) at = i;
        return c[Math.max(0, Math.min(c.length - 1, at + dir))];
    }

    /** How many games have a quality of their own (TV Settings, Streaming, Per-game quality). */
    static int count(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().size();
    }

    /** Saves the choice; 0 (use the default) forgets it. */
    static void set(Context c, String key, int kbps) {
        if (key == null || key.isEmpty()) return;
        android.content.SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (kbps <= 0) e.remove(key);
        else e.putInt(key, kbps);
        e.apply();
    }
}
