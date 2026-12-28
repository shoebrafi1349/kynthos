package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * "Start from" replaces the whole wall layout (round 67), so the TV keeps the layout it replaced for
 * {@link #LIFE_MS}: the Wall Studio's Undo sends {@code wall.layout.undo} and the TV puts it back, with the template
 * name it had. One level only (the newest replacement); a second "Start from" overwrites it. The snapshot tells
 * phones when an undo is possible ({@code tv.undoUntil}). Time is passed in so the rule is tested.
 */
final class LayoutUndo {
    static final long LIFE_MS = 10 * 60_000L;
    static final String KIND = "wall.layout.undo";
    private static final String PREFS = "kynthos_layout_undo";
    private static final String KEY = "saved";

    private LayoutUndo() {}

    /** A layout that was replaced, the style it carried, and when. */
    static final class Saved {
        final KynthosLayout layout;
        final String style;
        final long at;

        Saved(KynthosLayout layout, String style, long at) {
            this.layout = layout;
            this.style = style;
            this.at = at;
        }
    }

    static boolean fresh(long savedAt, long nowMs) {
        return savedAt > 0 && nowMs >= savedAt && nowMs - savedAt <= LIFE_MS;
    }

    static String encode(Saved s) {
        JsonObject o = new JsonObject();
        o.add("layout", s.layout.toJson());
        o.addProperty("style", s.style);
        o.addProperty("at", s.at);
        return o.toString();
    }

    /** The saved replacement, or null when the text is not one. */
    static Saved decode(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            KynthosLayout l = KynthosLayout.parse(o.getAsJsonObject("layout"));
            if (l == null) return null;
            String style = o.has("style") && o.get("style").isJsonPrimitive() ? o.get("style").getAsString() : "";
            return new Saved(l, ScreensaverSettings.STYLES.contains(style) ? style : ScreensaverSettings.CUSTOM,
                    o.has("at") ? o.get("at").getAsLong() : 0L);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Remembers the wall's layout (and style) before it is replaced. */
    static void keep(Context c, KynthosWall wall, long nowMs) {
        prefs(c).edit().putString(KEY, encode(new Saved(wall.layout, wall.settings.style, nowMs))).apply();
    }

    /** The layout that can still be brought back, or null; it stays until {@link #take} or it expires. */
    static Saved peek(Context c, long nowMs) {
        Saved s = decode(prefs(c).getString(KEY, ""));
        return s != null && fresh(s.at, nowMs) ? s : null;
    }

    /** The layout to put back (and forgets it), or null when there is none or it is too old. */
    static Saved take(Context c, long nowMs) {
        Saved s = peek(c, nowMs);
        prefs(c).edit().remove(KEY).apply();
        return s;
    }

    /** When the undo runs out (epoch ms), or 0 when there is nothing to undo. */
    static long until(Context c, long nowMs) {
        Saved s = peek(c, nowMs);
        return s == null ? 0L : s.at + LIFE_MS;
    }
}
