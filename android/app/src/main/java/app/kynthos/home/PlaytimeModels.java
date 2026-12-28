package app.kynthos.home;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Playtime DTOs and pure JSON parsers matching the PC remote API contract
 * (minutes only). Plain Java plus Gson so parsing is unit tested without Android.
 */
final class PlaytimeModels {
    private static final Gson GSON = new Gson();

    private PlaytimeModels() {}

    /** Response of GET /pc/playtime/summary?range=week|month|last_month. */
    static final class Summary {
        String range;
        long total_minutes;
        long total_stream_minutes;
        List<GameEntry> per_game;
        List<DayEntry> per_day;
    }

    /** One game's entry inside {@link Summary#per_game}, in PC order (minutes descending). */
    static final class GameEntry {
        String game_key;
        String name;
        long minutes;
        long stream_minutes;
    }

    /** One calendar day inside {@link Summary#per_day} ("YYYY-MM-DD", minutes). */
    static final class DayEntry {
        String date;
        long minutes;
        /** Key of the game played longest that day; null on an older PC app or a day without play. */
        String top_game;
    }

    /** Response of GET /pc/playtime/game?key=<game_key>. */
    static final class GameInfo {
        String game_key;
        long minutes_month;
        String last_played;
    }

    /** Parses a summary JSON payload, or returns null when blank or malformed. */
    static Summary parseSummary(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            JsonElement el = GSON.fromJson(json, JsonElement.class);
            if (el == null || !el.isJsonObject()) return null;
            Summary s = GSON.fromJson(el, Summary.class);
            if (s == null) return null;
            s.total_minutes = Math.max(0L, s.total_minutes);
            s.total_stream_minutes = Math.max(0L, s.total_stream_minutes);
            s.per_game = cleanGames(s.per_game);
            s.per_day = cleanDays(s.per_day);
            return s;
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    /** Parses a per-game playtime JSON payload, or returns null when blank or malformed. */
    static GameInfo parseGameInfo(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            JsonElement el = GSON.fromJson(json, JsonElement.class);
            if (el == null || !el.isJsonObject()) return null;
            GameInfo g = GSON.fromJson(el, GameInfo.class);
            if (g == null) return null;
            g.minutes_month = Math.max(0L, g.minutes_month);
            if (g.last_played != null && g.last_played.trim().isEmpty()) {
                g.last_played = null;
            }
            return g;
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    /** Extracts a trimmed string field from a JSON object, or null when absent/non-primitive. */
    static String extractJsonString(String json, String field) {
        if (json == null || json.trim().isEmpty() || field == null) return null;
        try {
            JsonObject obj = GSON.fromJson(json, JsonObject.class);
            if (obj != null && obj.has(field)) {
                JsonElement el = obj.get(field);
                if (el != null && el.isJsonPrimitive()) {
                    return el.getAsString().trim();
                }
            }
        } catch (Exception ignored) {
            // Non-JSON body.
        }
        return null;
    }

    /** Desk play minutes = max(0, total - stream). */
    static long deskMinutes(long totalMinutes, long streamMinutes) {
        return Math.max(0L, Math.max(0L, totalMinutes) - Math.max(0L, streamMinutes));
    }

    /** Desk play minutes for a summary. */
    static long deskMinutes(Summary s) {
        return s == null ? 0L : deskMinutes(s.total_minutes, s.total_stream_minutes);
    }

    /** Desk play minutes for a single game entry. */
    static long deskMinutes(GameEntry g) {
        return g == null ? 0L : deskMinutes(g.minutes, g.stream_minutes);
    }

    private static List<GameEntry> cleanGames(List<GameEntry> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<GameEntry> out = new ArrayList<>(raw.size());
        for (GameEntry g : raw) {
            if (g == null) continue;
            g.minutes = Math.max(0L, g.minutes);
            g.stream_minutes = Math.max(0L, g.stream_minutes);
            out.add(g);
        }
        return out;
    }

    private static List<DayEntry> cleanDays(List<DayEntry> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<DayEntry> out = new ArrayList<>(raw.size());
        for (DayEntry d : raw) {
            if (d == null) continue;
            d.minutes = Math.max(0L, d.minutes);
            out.add(d);
        }
        return out;
    }
}
