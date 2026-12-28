package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * The games the TV knows by name, most recently played first (round 67): what the Game spotlight, the game
 * slideshow and the "Game art" background can point at, and what the phone's pickers list. Kept in preferences so it
 * is there when the PC is off. A game's key is its library {@code game_key}, the same key the PC's art routes take.
 * The pure parts (cap, shape) are unit tested; {@link #remember} fills it from the library the launcher loaded.
 */
final class GameList {
    static final int MAX = 40;
    private static final String PREFS = "kynthos_games";
    private static final String KEY = "list";
    private static final int TITLE_MAX = 60;

    private GameList() {}

    /** One game. */
    static final class Game {
        final String key;
        final String title;
        /** "38h played · last played yesterday", or "" when not known. */
        final String line;

        Game(String key, String title) {
            this(key, title, "");
        }

        Game(String key, String title, String line) {
            this.key = key;
            this.title = title;
            this.line = line == null ? "" : line;
        }
    }

    /** Games with a key, repeats dropped, at most {@link #MAX}, titles cleaned and capped; the order is kept. */
    static List<Game> clean(List<Game> games) {
        List<Game> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        if (games == null) return out;
        for (Game g : games) {
            if (g == null || g.key == null || g.key.isEmpty() || seen.contains(g.key)) continue;
            if (out.size() >= MAX) break;
            seen.add(g.key);
            String t = TvEventsLogic.capText(g.title, TITLE_MAX);
            String line = TvEventsLogic.capText(g.line, 80);
            out.add(new Game(g.key, t == null ? g.key : t, line == null ? "" : line));
        }
        return out;
    }

    static JsonArray toJson(List<Game> games) {
        JsonArray a = new JsonArray();
        for (Game g : clean(games)) {
            JsonObject j = new JsonObject();
            j.addProperty("key", g.key);
            j.addProperty("title", g.title);
            if (!g.line.isEmpty()) j.addProperty("line", g.line);
            a.add(j);
        }
        return a;
    }

    static List<Game> fromJson(String json) {
        List<Game> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JsonElement e = JsonParser.parseString(json);
            if (!e.isJsonArray()) return out;
            for (JsonElement i : e.getAsJsonArray()) {
                if (!i.isJsonObject()) continue;
                JsonObject o = i.getAsJsonObject();
                String key = o.has("key") && o.get("key").isJsonPrimitive() ? o.get("key").getAsString() : null;
                String title = o.has("title") && o.get("title").isJsonPrimitive() ? o.get("title").getAsString() : null;
                String line = o.has("line") && o.get("line").isJsonPrimitive() ? o.get("line").getAsString() : "";
                out.add(new Game(key, title, line));
            }
        } catch (RuntimeException ex) {
            return new ArrayList<>();
        }
        return clean(out);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static List<Game> load(Context c) {
        return fromJson(prefs(c).getString(KEY, ""));
    }

    static List<String> keys(Context c) {
        List<String> out = new ArrayList<>();
        for (Game g : load(c)) out.add(g.key);
        return out;
    }

    /** Saves the list; when it differs from the saved one the phones are told (the wall is shared again). */
    static void save(Context c, List<Game> games) {
        String json = toJson(games).toString();
        if (json.equals(prefs(c).getString(KEY, ""))) return;
        prefs(c).edit().putString(KEY, json).apply();
        LayoutMigrate.run(c); // a Game spotlight saved as "game 0" now learns which game that is
        WallSync.push(c);
    }

    /** Remembers the library in the order the TV shows it (recently played first). */
    static void remember(Context c, KynthosApi.History history, List<KynthosApi.LibraryEntry> library) {
        if (library == null || library.isEmpty()) return;
        List<Game> games = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : Widgets.recentlyPlayed(history, new ArrayList<>(library))) {
            if (g.game_key == null) continue;
            String line;
            try {
                line = Widgets.statsLine(Widgets.stats(history, g));
            } catch (RuntimeException e) {
                line = "";
            }
            games.add(new Game(g.game_key, g.title == null ? null : KynthosLaunch.cleanName(g), line));
        }
        save(c, games);
    }

    /** The title of a game by key, or null when unknown. */
    static String title(Context c, String key) {
        if (key == null) return null;
        for (Game g : load(c)) if (g.key.equals(key)) return g.title;
        return null;
    }
}
