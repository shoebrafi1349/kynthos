package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Keeps the phone's "show the sketch" setting on the TV (round 53): the accessibility service saves what a
 * {@code board.visibility} message says, and the Family home reads it and listens for changes. One process,
 * so a plain static listener is enough (as SketchStore's live listener).
 */
final class SketchVisibility {
    private static final String PREFS = "kynthos_sketch";
    private static volatile Runnable listener;

    private SketchVisibility() {}

    static SketchShow load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return SketchShow.of(p.getString("mode", SketchShow.ALWAYS), p.getLong("from", 0), p.getLong("until", 0));
    }

    static void save(Context c, SketchShow s) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("mode", s.mode).putLong("from", s.from).putLong("until", s.until).apply();
        Runnable l = listener;
        // Made when needed, so parse() stays usable in plain unit tests.
        if (l != null) new Handler(Looper.getMainLooper()).post(l);
    }

    /** The message's data as sent by the PC ({mode, from?, until?}); anything unreadable means always. */
    static SketchShow parse(JsonObject data) {
        if (data == null) return SketchShow.always();
        return SketchShow.of(str(data, "mode"), num(data, "from"), num(data, "until"));
    }

    static void setListener(Runnable l) {
        listener = l;
    }

    static void clearListener(Runnable l) {
        if (listener == l) listener = null;
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static long num(JsonObject o, String k) {
        JsonElement e = o.get(k);
        try {
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : 0L;
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }
}
