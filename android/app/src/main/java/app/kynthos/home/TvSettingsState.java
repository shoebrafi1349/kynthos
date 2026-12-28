package app.kynthos.home;

import android.app.Activity;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The TV's settings and wall as the phone last read them (round 65, 67): the TV shares its wall with the PC after
 * every change, and the shared copy carries every TV setting under {@code tv}. The phone's TV settings page, the
 * Fonts page and the Wall Studio all start from this and send changes with {@code tv.settings.set},
 * {@code wall.layout.preview} and {@code wall.layout.set}. It also keeps what the TV shared besides the settings
 * (album, sketches, games, screen, inputs: {@link StudioSnapshot}) and when it was shared, so a page can say
 * "can't read the TV" or "updated 3 min ago" instead of showing invented values.
 */
final class TvSettingsState {
    final Map<String, String> values = new HashMap<>();
    final KynthosWall wall;
    /** The TV's lists (home rows, hidden apps and games, games with their own quality) and its version; may be empty. */
    final JsonObject lists;
    /** False when the TV has not shared anything yet (the page greys the rows and says so). */
    final boolean known;
    /** What the TV shared besides the settings; empty while {@link #known} is false. */
    final StudioSnapshot snap;
    /** When the TV shared this copy (the PC's stamp), 0 when never. */
    final long atMs;
    /** The TV's own tv object (inputs, screen...), for the Studio's live values. */
    final JsonObject tv;

    TvSettingsState(Map<String, String> values, KynthosWall wall, boolean known) {
        this(values, wall, known, new JsonObject());
    }

    TvSettingsState(Map<String, String> values, KynthosWall wall, boolean known, JsonObject lists) {
        this(values, wall, known, lists, StudioSnapshot.empty(), 0, new JsonObject());
    }

    TvSettingsState(Map<String, String> values, KynthosWall wall, boolean known, JsonObject lists,
                       StudioSnapshot snap, long atMs, JsonObject tv) {
        this.values.putAll(values);
        this.wall = wall;
        this.lists = lists;
        this.known = known;
        this.snap = snap;
        this.atMs = atMs;
        this.tv = tv;
    }

    /** The same state with another snapshot (a delete the phone shows before the TV confirms it, or takes back). */
    TvSettingsState withSnap(StudioSnapshot next) {
        return new TvSettingsState(values, wall, known, lists, next, atMs, tv);
    }

    static TvSettingsState unknown() {
        return new TvSettingsState(new HashMap<>(), KynthosWall.empty(), false);
    }

    /** The value of a row, or the app's own default while the TV has not said (never an invented sample). */
    String get(String key) {
        String v = values.get(key);
        if (v != null) return v;
        String d = defaultFor(key);
        if (d != null) return d;
        if (TvSettings.isFontKey(key)) return "note".equals(key.substring(3)) ? "Caveat" : Fonts.FROM_PAIR;
        TvSettings.Row r = TvSettings.row(key);
        if (r == null) return "";
        switch (r.type) {
            case BOOL: return "false";
            case CHOICE: return r.opts[0][0];
            case RANGE: return Integer.toString(r.min);
            case THEME: return "E1";
            case FONTS: return "kynthos";
            default: return "";
        }
    }

    /** What a fresh TV starts with, from the same defaults the TV's own stores use; null for rows without one. */
    static String defaultFor(String key) {
        ScreensaverSettings s = ScreensaverSettings.defaults();
        switch (key) {
            case "on": return Boolean.toString(s.on);
            case "tpl": return s.style;
            case "after": return Integer.toString(s.afterMin);
            case "dim": return Integer.toString(s.dim);
            case "night": return Boolean.toString(s.night);
            case "off": return Integer.toString(s.offHours);
            case "music": return s.music;
            case "theme": return "E1";
            case "icon": return "pad";
            case "iconColour": return "follow";
            case "pair": return "kynthos";
            case "clockSize": return "1.3";
            case "corners": return "rounded";
            case "ring": return "double";
            case "homeKind": return "family";
            case "wp": return "wash";
            case "wpDim": return Integer.toString(Math.round(WallpaperStore.DEFAULT_DIM * 100));
            case "wpBlur": return Integer.toString(Math.round(WallpaperStore.DEFAULT_BLUR * 100));
            case "protect": return "true";
            case "quality": return "BALANCED";
            default: return null;
        }
    }

    boolean on(String key) {
        return "true".equals(get(key));
    }

    Fonts.Choice fonts() {
        Fonts.Choice c = Fonts.defaults();
        c = Fonts.with(c, "pair", get("pair"));
        for (String role : Fonts.ROLES) c = Fonts.with(c, "fo_" + role, get("fo_" + role));
        return c;
    }

    /** True when the Studio has a layout read from the TV it may edit and save. */
    boolean layoutKnown() {
        return known && snap.layoutKnown;
    }

    /** Builds the state from a wall the TV shared (the object under {@code wall} in the PC's answer), or unknown. */
    static TvSettingsState from(JsonObject sharedWall) {
        return from(sharedWall, 0);
    }

    static TvSettingsState from(JsonObject sharedWall, long atMs) {
        if (sharedWall == null) return unknown();
        KynthosWall wall = KynthosWall.fromJson(sharedWall.toString());
        Map<String, String> m = new HashMap<>();
        JsonElement tvEl = sharedWall.get("tv");
        JsonObject tv = tvEl != null && tvEl.isJsonObject() ? tvEl.getAsJsonObject() : new JsonObject();
        boolean known = false;
        for (Map.Entry<String, JsonElement> e : tv.entrySet()) {
            String v = TvSettings.text(e.getValue());
            if (v != null) {
                m.put(e.getKey(), v);
                known = true;
            }
        }
        JsonObject lists = tv.has("lists") && tv.get("lists").isJsonObject() ? tv.getAsJsonObject("lists") : new JsonObject();
        return new TvSettingsState(m, wall, known, lists, StudioSnapshot.parse(sharedWall), atMs, tv);
    }

    /** Reads the TV's shared wall in the background and hands the state to {@code done} on the UI thread. */
    static void load(Activity a, Consumer<TvSettingsState> done) {
        KynthosApi api = TvEvents.api(a);
        KynthosTasks.runQuiet(a, api::tvWall, r -> {
            JsonObject wall = r != null && r.has("wall") && r.get("wall").isJsonObject() ? r.getAsJsonObject("wall") : null;
            long at = r != null && r.has("at") && r.get("at").isJsonPrimitive() ? TvState.parseAt(r.get("at").getAsString()) : 0;
            done.accept(from(wall, at));
        }, () -> done.accept(unknown()));
    }

    /** The objects of one of the TV's lists ("rows", "hidden", "pergame"), in the order the TV shares them. */
    java.util.List<JsonObject> list(String key) {
        java.util.List<JsonObject> out = new java.util.ArrayList<>();
        JsonElement e = lists.get(key);
        if (e == null || !e.isJsonArray()) return out;
        for (JsonElement i : e.getAsJsonArray()) if (i.isJsonObject()) out.add(i.getAsJsonObject());
        return out;
    }

    /** The version the TV runs, or "" while it has not said. */
    String tvVersion() {
        String own = values.get("version");
        if (own != null && !own.isEmpty()) return own;
        JsonElement e = lists.get("version");
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    /** Minutes left on the sleep timer ({@code tv.sleepLeftMin}), or 0 when it is off or the TV did not say. */
    int sleepLeftMin() {
        try {
            return Integer.parseInt(values.getOrDefault("sleepLeftMin", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** True when the TV says it has a wallpaper photo ({@code wpPhoto}); true while it has not said. */
    boolean hasWallpaperPhoto() {
        return !"false".equals(values.get("wpPhoto"));
    }

    /** True when the TV's stored copy of a setting already reads {@code value} (for "is it on the TV yet"). */
    boolean holds(String key, String value) {
        String v = values.get(key);
        return v != null && v.equals(value);
    }

    /** Sends a {@code tv.op} job; {@code failed} runs when the TV could not be reached. */
    static void op(Activity a, JsonObject op, Runnable ok, Runnable failed) {
        TvEvents.send(a, TvOps.KIND, op.toString(), ok, words -> {
            KynthosTasks.toast(a, words == null ? "The TV could not be reached." : words);
            if (failed != null) failed.run();
        });
    }

    /**
     * Sends one setting. {@code ok} runs when the hub accepted it; {@code failed} gets plain words when the TV could
     * not be reached (the caller puts the old value back and says so). No toast here: the caller words the outcome.
     */
    static void send(Activity a, String key, String value, Runnable ok, Consumer<String> failed) {
        TvSettings.Row r = TvSettings.row(key);
        JsonObject d = new JsonObject();
        if (r != null && r.type != TvSettings.Type.FONTS) d.add(key, TvSettings.json(r, value));
        else d.addProperty(key, value);
        TvEvents.send(a, KynthosWall.TV_SETTINGS_SET, d.toString(), ok,
                words -> failed.accept(words == null ? "The TV could not be reached." : words));
    }
}
