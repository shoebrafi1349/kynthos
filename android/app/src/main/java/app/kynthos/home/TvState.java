package app.kynthos.home;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The TV's live state for phones at home (volume, now playing, what is on screen). The TV puts it to the PC's
 * {@code /tv/state} when it changes and the phone reads it with a GET; the PC keeps it in memory only.
 * This class holds the pure parts: building the body, reading the answer, and deciding when to send.
 */
final class TvState {
    /** A state older than this is not shown (the TV sends at least every {@link #KEEPALIVE_MS} while it is on). */
    static final long FRESH_MS = 100_000;
    static final long KEEPALIVE_MS = 45_000;
    static final int SCREEN_MAX = 60;

    private TvState() {}

    /** The body for {@code PUT /tv/state}: on, volume, the track and the screen's name, all short plain texts. */
    static JsonObject build(int[] volume, String title, String artist, String screen) {
        JsonObject d = TvPlaying.stateData(true, "",
                volume == null ? -1 : volume[0], volume == null ? 0 : volume[1], title, artist);
        String s = TvPlaying.cleanNow(screen);
        if (!s.isEmpty()) d.addProperty("screen", s.length() > SCREEN_MAX ? s.substring(0, SCREEN_MAX) : s);
        return d;
    }

    /** Round 66: the body with the TV's current input ("hdmi1" or "kynthos") and the custom name of HDMI 1. */
    static JsonObject build(int[] volume, String title, String artist, String screen, String input, String hdmi1Name) {
        JsonObject d = build(volume, title, artist, screen);
        if (TvInputLogic.isTarget(input)) d.addProperty("input", input);
        String n = TvInputLogic.cleanName(hdmi1Name);
        if (!n.isEmpty()) d.addProperty("hdmi1Name", n);
        return d;
    }

    /** The TV's current input in a {@code GET /tv/state} answer: "hdmi1", "kynthos", or "" when unknown or stale. */
    static String input(JsonObject answer, long nowMs) {
        JsonObject state = freshState(answer, nowMs);
        if (state == null || !state.has("input") || !state.get("input").isJsonPrimitive()) return "";
        String v = state.get("input").getAsString();
        return TvInputLogic.isTarget(v) ? v : "";
    }

    /** The custom name of HDMI 1 in a {@code GET /tv/state} answer, or "" for the plain name. */
    static String hdmi1Name(JsonObject answer, long nowMs) {
        JsonObject state = freshState(answer, nowMs);
        if (state == null || !state.has("hdmi1Name") || !state.get("hdmi1Name").isJsonPrimitive()) return "";
        return TvInputLogic.cleanName(state.get("hdmi1Name").getAsString());
    }

    /** The volume and track in a {@code GET /tv/state} answer; null when the TV has not shared one or it is stale. */
    static TvPlaying now(JsonObject answer, long nowMs) {
        JsonObject state = freshState(answer, nowMs);
        return state == null ? null : TvPlaying.nowOf(state);
    }

    /** The name of what is on the TV's screen, or "" when unknown or stale. */
    static String screen(JsonObject answer, long nowMs) {
        JsonObject state = freshState(answer, nowMs);
        if (state == null || !state.has("screen") || !state.get("screen").isJsonPrimitive()) return "";
        return TvPlaying.cleanNow(state.get("screen").getAsString());
    }

    private static JsonObject freshState(JsonObject answer, long nowMs) {
        if (answer == null) return null;
        JsonElement s = answer.get("state");
        JsonElement at = answer.get("at");
        if (s == null || !s.isJsonObject() || at == null || !at.isJsonPrimitive()) return null;
        long when = parseAt(at.getAsString());
        if (when <= 0 || nowMs - when > FRESH_MS || when - nowMs > FRESH_MS) return null;
        return s.getAsJsonObject();
    }

    /** Milliseconds for an RFC 3339 time as the PC writes it ({@code 2026-11-13T09:30:00.123456+00:00}); 0 when unreadable. */
    static long parseAt(String text) {
        if (text == null || text.length() < 19) return 0;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(text.substring(0, 19)).getTime();
        } catch (ParseException e) {
            return 0;
        }
    }

    /** Send when the state changed, or when the last send is old enough that phones would call it stale. */
    static boolean shouldSend(String lastJson, long lastAtMs, String json, long nowMs) {
        return lastJson == null || !lastJson.equals(json) || nowMs - lastAtMs >= KEEPALIVE_MS;
    }
}
