package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What the TV shares about itself that the phone's Wall Studio and TV tab read (round 67 contract): the album with
 * its refs, the saved sketches, the notes and dates, the games the TV knows, the screen and the input it shows, and
 * the TV's inputs. Pure (Gson only), so it is tested. Every part may be missing (an older TV): the lists come back
 * empty and the texts empty, never null.
 */
final class StudioSnapshot {
    static final class Photo {
        final String ref;
        final String by;
        final long at;

        Photo(String ref, String by, long at) {
            this.ref = ref;
            this.by = by;
            this.at = at;
        }
    }

    static final class Sketch {
        final String id;
        final String name;
        final long at;

        Sketch(String id, String name, long at) {
            this.id = id;
            this.name = name;
            this.at = at;
        }
    }

    static final class Game {
        final String key;
        final String title;
        /** "38h played · last played yesterday" when the TV shares it, else "". */
        final String line;

        Game(String key, String title, String line) {
            this.key = key;
            this.title = title;
            this.line = line;
        }
    }

    static final class Input {
        final String id;
        final String label;
        final String type;

        Input(String id, String label, String type) {
            this.id = id;
            this.label = label;
            this.type = type;
        }

        boolean isHdmi() {
            return type.toLowerCase(Locale.ROOT).contains("hdmi") || label.toLowerCase(Locale.ROOT).contains("hdmi");
        }
    }

    final List<Photo> album;
    final List<Sketch> sketches;
    final List<KynthosWall.Note> notes;
    final List<KynthosWall.Reminder> reminders;
    final List<Game> games;
    /** The name of the screen the TV shows ("Family home", "Netflix"), or "". */
    final String screen;
    /** The package of the app the TV shows ({@code tv.screenPkg}), or "" (an older TV, or Kynthos itself). */
    final String screenPkg;
    /** The TV's current input id ("kynthos", "hdmi1", ...) or "" when it did not say. */
    final String inputId;
    final String inputLabel;
    final boolean inputIsHdmi1;
    final List<Input> inputs;
    /** The custom name of HDMI 1, or "". */
    final String hdmi1Name;
    /** What the TV shares for the wall's live values: weather items, or empty. */
    final List<String> weather;
    /** True when the wall the TV shared carried a layout the phone can edit. */
    final boolean layoutKnown;
    /** True while the TV shows a layout preview from a phone ({@code tv.preview}). */
    final boolean previewActive;
    /** When "Start from" can still be undone (epoch ms, {@code tv.undoUntil}); 0 when it cannot. */
    final long undoUntilMs;
    /** {@code tv.hasHdmi}: 1 yes, 0 no, -1 the TV did not say. */
    final int hasHdmi;

    private StudioSnapshot(List<Photo> album, List<Sketch> sketches, List<KynthosWall.Note> notes,
                              List<KynthosWall.Reminder> reminders, List<Game> games, String screen, String inputId,
                              String inputLabel, boolean inputIsHdmi1, List<Input> inputs, String hdmi1Name,
                              List<String> weather, boolean layoutKnown, boolean previewActive, long undoUntilMs,
                              int hasHdmi, String screenPkg) {
        this.album = Collections.unmodifiableList(album);
        this.sketches = Collections.unmodifiableList(sketches);
        this.notes = Collections.unmodifiableList(notes);
        this.reminders = Collections.unmodifiableList(reminders);
        this.games = Collections.unmodifiableList(games);
        this.screen = screen;
        this.screenPkg = screenPkg;
        this.inputId = inputId;
        this.inputLabel = inputLabel;
        this.inputIsHdmi1 = inputIsHdmi1;
        this.inputs = Collections.unmodifiableList(inputs);
        this.hdmi1Name = hdmi1Name;
        this.weather = Collections.unmodifiableList(weather);
        this.layoutKnown = layoutKnown;
        this.previewActive = previewActive;
        this.undoUntilMs = undoUntilMs;
        this.hasHdmi = hasHdmi;
    }

    /** The same snapshot without one note (round 68: the phone shows a delete at once, before the TV confirms). */
    StudioSnapshot withoutNote(long id) {
        List<KynthosWall.Note> next = new ArrayList<>();
        for (KynthosWall.Note n : notes) if (n.id != id) next.add(n);
        return copy(album, next, reminders);
    }

    StudioSnapshot withoutReminder(long id) {
        List<KynthosWall.Reminder> next = new ArrayList<>();
        for (KynthosWall.Reminder r : reminders) if (r.id != id) next.add(r);
        return copy(album, notes, next);
    }

    StudioSnapshot withoutPhoto(String ref) {
        List<Photo> next = new ArrayList<>();
        for (Photo p : album) if (!p.ref.equals(ref)) next.add(p);
        return copy(next, notes, reminders);
    }

    private StudioSnapshot copy(List<Photo> album, List<KynthosWall.Note> notes, List<KynthosWall.Reminder> reminders) {
        return new StudioSnapshot(new ArrayList<>(album), new ArrayList<>(sketches), new ArrayList<>(notes),
                new ArrayList<>(reminders), new ArrayList<>(games), screen, inputId, inputLabel, inputIsHdmi1,
                new ArrayList<>(inputs), hdmi1Name, new ArrayList<>(weather), layoutKnown, previewActive, undoUntilMs,
                hasHdmi, screenPkg);
    }

    static StudioSnapshot empty() {
        return new StudioSnapshot(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), "", "", "", false, new ArrayList<>(), "", new ArrayList<>(), false, false, 0, -1, "");
    }

    private static boolean hasSketch(List<Sketch> list, String id) {
        for (Sketch k : list) if (k.id.equals(id)) return true;
        return false;
    }

    /** Reads the object under {@code wall} in the PC's answer; null or garbage gives {@link #empty}. */
    static StudioSnapshot parse(JsonObject wall) {
        if (wall == null) return empty();
        KynthosWall base = KynthosWall.fromJson(wall.toString());
        JsonObject tv = obj(wall, "tv");
        List<Photo> album = new ArrayList<>();
        for (JsonObject j : items(wall, "album")) {
            String ref = KynthosWall.safeRef(str(j, "ref"));
            if (ref != null) album.add(new Photo(ref, KynthosWall.name(str(j, "by")), lng(j, "at")));
        }
        List<Sketch> sketches = new ArrayList<>();
        for (JsonObject j : items(wall, "sketches")) {
            String id = KynthosWall.safeRef(str(j, "id"));
            if (id != null && !hasSketch(sketches, id)) sketches.add(new Sketch(id, orEmpty(str(j, "name")), lng(j, "at")));
        }
        List<Game> games = new ArrayList<>();
        for (JsonObject j : items(wall, "games")) {
            String key = TvEventsLogic.capText(str(j, "key"), 80);
            if (key == null || games.size() >= 40) continue;
            String title = TvEventsLogic.capText(str(j, "title"), 60);
            String line = TvEventsLogic.capText(str(j, "line"), 80);
            games.add(new Game(key, title == null ? key : title, line == null ? "" : line));
        }
        JsonObject input = obj(tv, "input");
        if (input == null) input = obj(wall, "input");
        List<Input> inputs = new ArrayList<>();
        for (JsonObject j : items(tv != null && tv.has("inputs") ? tv : wall, "inputs")) {
            String id = TvEventsLogic.capText(str(j, "id"), 100);
            if (id == null) continue;
            String label = TvEventsLogic.capText(str(j, "label"), 40);
            inputs.add(new Input(id, label == null ? id : label, orEmpty(str(j, "type"))));
        }
        String screen = tv != null && str(tv, "screen") != null ? str(tv, "screen") : orEmpty(str(wall, "screen"));
        JsonElement le = wall.get("layout");
        boolean layoutKnown = le != null && le.isJsonObject();
        JsonElement hh = tv == null ? null : tv.get("hasHdmi");
        int hasHdmi = hh != null && hh.isJsonPrimitive() && hh.getAsJsonPrimitive().isBoolean() ? (hh.getAsBoolean() ? 1 : 0) : -1;
        return new StudioSnapshot(album.isEmpty() ? fromBase(base) : album, sketches, base.notes, base.reminders,
                games, TvEventsLogic.capText(screen, 60) == null ? "" : TvEventsLogic.capText(screen, 60),
                input == null ? "" : orEmpty(str(input, "id")), input == null ? "" : orEmpty(str(input, "label")),
                input != null && bool(input, "isHdmi1"), inputs,
                tv == null ? "" : TvInputLogic.cleanName(str(tv, "hdmi1Name")), weather(tv), layoutKnown,
                tv != null && bool(tv, "preview"), tv == null ? 0 : lng(tv, "undoUntil"), hasHdmi, screenPkg(tv));
    }

    /** {@code tv.screenPkg}: only a plain package name counts (the hub's thumbnail rule), else "". */
    private static String screenPkg(JsonObject tv) {
        String p = str(tv, "screenPkg");
        return p != null && TvThumbs.validRef(p) ? p : "";
    }

    private static List<Photo> fromBase(KynthosWall base) {
        List<Photo> out = new ArrayList<>();
        for (KynthosWall.Photo p : base.album) out.add(new Photo(p.ref, p.by, 0));
        return out;
    }

    private static List<String> weather(JsonObject tv) {
        List<String> out = new ArrayList<>();
        if (tv == null || !tv.has("weather")) return out;
        JsonElement e = tv.get("weather");
        if (e.isJsonArray()) {
            for (JsonElement i : e.getAsJsonArray()) {
                if (i.isJsonPrimitive() && out.size() < 4) out.add(cap(i.getAsString()));
            }
        } else if (e.isJsonPrimitive()) {
            for (String part : e.getAsString().split("\\s{2,}|\\s\\u00B7\\s")) if (!part.trim().isEmpty() && out.size() < 4) out.add(cap(part.trim()));
        }
        return out;
    }

    private static String cap(String s) {
        return s.length() > 24 ? s.substring(0, 24) : s;
    }

    // ------------------------------------------------------------ lookups

    Photo photo(String ref) {
        for (Photo p : album) if (p.ref.equals(ref)) return p;
        return null;
    }

    int photoIndex(String ref) {
        for (int i = 0; i < album.size(); i++) if (album.get(i).ref.equals(ref)) return i;
        return -1;
    }

    Sketch sketch(String id) {
        for (Sketch s : sketches) if (s.id.equals(id)) return s;
        return null;
    }

    KynthosWall.Note note(long id) {
        for (KynthosWall.Note n : notes) if (n.id == id) return n;
        return null;
    }

    Game game(String key) {
        for (Game g : games) if (g.key.equals(key)) return g;
        return null;
    }

    boolean hasInputs() {
        return !inputs.isEmpty();
    }

    // ------------------------------------------------------------ json helpers

    private static JsonObject obj(JsonObject o, String k) {
        if (o == null) return null;
        JsonElement e = o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static List<JsonObject> items(JsonObject o, String k) {
        List<JsonObject> out = new ArrayList<>();
        if (o == null) return out;
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonArray()) return out;
        JsonArray a = e.getAsJsonArray();
        for (JsonElement i : a) if (i.isJsonObject()) out.add(i.getAsJsonObject());
        return out;
    }

    private static String str(JsonObject o, String k) {
        if (o == null) return null;
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static long lng(JsonObject o, String k) {
        JsonElement e = o.get(k);
        try {
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : 0L;
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static boolean bool(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
    }
}
