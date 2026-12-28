package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The free-form Wall layout (round 65): a background and up to {@link #MAX_WIDGETS} widgets, each a box in
 * percent of the screen. It replaces the six fixed screensaver styles, which survive as {@link #template}s.
 * Immutable. {@link #parse} accepts anything a phone sends and returns only values the editor can show: unknown
 * widget types are dropped, boxes are clamped onto the screen, texts are capped, and only the known
 * type-specific keys are kept. The same JSON is stored on the TV as {@code layout} beside {@code settings}.
 */
final class KynthosLayout {
    static final int VERSION = 1;
    static final int MAX_WIDGETS = 40;
    static final int MAX_BYTES = 16 * 1024;
    static final int TEXT_MAX = 80;

    static final List<String> BACKGROUNDS = Arrays.asList("lamp", "game", "photo", "wash", "cover", "black");
    static final List<String> TYPES = Arrays.asList("clock", "date", "weather", "np", "slides", "photo", "sketch",
            "note", "reminder", "spot", "text", "pc");
    /** The font roles a widget can name instead of a family. */
    static final List<String> ROLES = Arrays.asList("clock", "title", "body", "note");
    static final List<String> TEMPLATES = Arrays.asList("wall", "gallery", "spotlight", "photos", "music", "clock");

    static final double MIN_W = 5;
    static final double MIN_H = 4;
    static final int MIN_OP = 20;
    static final int MAX_TILT = 8;

    /** One widget. {@code extra} holds only the known keys of its type (align, style, src, trans, fit, ...). */
    static final class Widget {
        final String id;
        final String type;
        final double x;
        final double y;
        final double w;
        final double h;
        final String font;
        final String color;
        final int op;
        final boolean shadow;
        final int tilt;
        final JsonObject extra;

        Widget(String id, String type, double x, double y, double w, double h, String font, String color,
               int op, boolean shadow, int tilt, JsonObject extra) {
            this.id = id;
            this.type = type;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.font = font;
            this.color = color;
            this.op = op;
            this.shadow = shadow;
            this.tilt = tilt;
            this.extra = extra;
        }

        String str(String key, String fallback) {
            JsonElement e = extra.get(key);
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : fallback;
        }

        int num(String key, int fallback) {
            JsonElement e = extra.get(key);
            try {
                return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsInt() : fallback;
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }

        Widget withBox(double nx, double ny, double nw, double nh) {
            return clampWidget(new Widget(id, type, nx, ny, nw, nh, font, color, op, shadow, tilt, extra));
        }

        Widget with(String key, JsonElement value) {
            JsonObject e = extra.deepCopy();
            e.add(key, value);
            return clampWidget(new Widget(id, type, x, y, w, h, font, color, op, shadow, tilt, e));
        }

        Widget withFont(String f) {
            return clampWidget(new Widget(id, type, x, y, w, h, f, color, op, shadow, tilt, extra));
        }

        Widget withColor(String c) {
            return clampWidget(new Widget(id, type, x, y, w, h, font, c, op, shadow, tilt, extra));
        }

        Widget withOp(int o) {
            return clampWidget(new Widget(id, type, x, y, w, h, font, color, o, shadow, tilt, extra));
        }

        Widget withShadow(boolean s) {
            return new Widget(id, type, x, y, w, h, font, color, op, s, tilt, extra);
        }

        Widget withTilt(int t) {
            return clampWidget(new Widget(id, type, x, y, w, h, font, color, op, shadow, t, extra));
        }

        Widget withId(String newId) {
            return new Widget(newId, type, x, y, w, h, font, color, op, shadow, tilt, extra);
        }
    }

    final String bg;
    final List<Widget> widgets;
    /** Round 67: the album photo the "photo" background shows (a ref), or null for the newest. */
    final String bgPhoto;
    /** Round 67: the game the "game" background shows (a game key), or null for the most recent. */
    final String bgGame;

    KynthosLayout(String bg, List<Widget> widgets) {
        this(bg, widgets, null, null);
    }

    KynthosLayout(String bg, List<Widget> widgets, String bgPhoto, String bgGame) {
        this.bg = BACKGROUNDS.contains(bg) ? bg : "lamp";
        this.widgets = Collections.unmodifiableList(new ArrayList<>(widgets));
        this.bgPhoto = bgPhoto == null || bgPhoto.isEmpty() ? null : bgPhoto;
        this.bgGame = bgGame == null || bgGame.isEmpty() ? null : bgGame;
    }

    // ------------------------------------------------------------ edits (each returns a new layout)

    KynthosLayout withBg(String b) {
        return new KynthosLayout(b, widgets, bgPhoto, bgGame);
    }

    KynthosLayout withBgPhoto(String ref) {
        return new KynthosLayout(bg, widgets, ref, bgGame);
    }

    KynthosLayout withBgGame(String key) {
        return new KynthosLayout(bg, widgets, bgPhoto, key);
    }

    /** The same layout with its widgets replaced. */
    KynthosLayout withWidgets(List<Widget> next) {
        return new KynthosLayout(bg, next, bgPhoto, bgGame);
    }

    KynthosLayout add(Widget w) {
        if (widgets.size() >= MAX_WIDGETS) return this;
        List<Widget> next = new ArrayList<>(widgets);
        next.add(w);
        return new KynthosLayout(bg, next, bgPhoto, bgGame);
    }

    KynthosLayout replace(Widget w) {
        List<Widget> next = new ArrayList<>(widgets);
        for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(w.id)) next.set(i, w);
        return new KynthosLayout(bg, next, bgPhoto, bgGame);
    }

    KynthosLayout remove(String id) {
        List<Widget> next = new ArrayList<>();
        for (Widget w : widgets) if (!w.id.equals(id)) next.add(w);
        return new KynthosLayout(bg, next, bgPhoto, bgGame);
    }

    /** Moves the widget to the front (top of the stack) or the back. */
    KynthosLayout reorder(String id, boolean toFront) {
        Widget hit = find(id);
        if (hit == null) return this;
        List<Widget> next = new ArrayList<>(widgets);
        next.remove(hit);
        if (toFront) next.add(hit);
        else next.add(0, hit);
        return new KynthosLayout(bg, next, bgPhoto, bgGame);
    }

    Widget find(String id) {
        for (Widget w : widgets) if (w.id.equals(id)) return w;
        return null;
    }

    boolean has(String type) {
        for (Widget w : widgets) if (w.type.equals(type)) return true;
        return false;
    }

    /** An id no widget in this layout uses yet. */
    String nextId() {
        int n = widgets.size() + 1;
        while (find("w" + n) != null) n++;
        return "w" + n;
    }

    // ------------------------------------------------------------ defaults and templates

    /** The size, font role and look a new widget of {@code type} starts with (the prototype's TYPES table). */
    static Widget create(String id, String type, double x, double y, double w, double h, JsonObject extra) {
        String font = "clock".equals(type) ? "clock" : "note".equals(type) ? "note"
                : "spot".equals(type) || "text".equals(type) ? "title" : "body";
        return clampWidget(new Widget(id, type, x, y, w, h, font, "#ffffff", 100, true, 0,
                extra == null ? new JsonObject() : extra));
    }

    /** Default size of a new widget: {w, h}. */
    static double[] defaultSize(String type) {
        switch (type) {
            case "clock": return new double[]{30, 18};
            case "date": case "weather": return new double[]{30, 6};
            case "np": return new double[]{34, 10};
            case "slides": return new double[]{40, 48};
            case "photo": return new double[]{20, 30};
            case "sketch": return new double[]{28, 30};
            case "note": case "reminder": return new double[]{15, 20};
            case "spot": return new double[]{50, 44};
            case "text": return new double[]{34, 9};
            default: return new double[]{28, 5};
        }
    }

    /** A new widget of {@code type} dropped in the middle of the wall. */
    KynthosLayout addCentered(String type) {
        double[] s = defaultSize(type);
        JsonObject extra = new JsonObject();
        if ("note".equals(type)) extra.addProperty("tint", "#ffe58a");
        return add(create(nextId(), type, 50 - s[0] / 2, 50 - s[1] / 2, s[0], s[1], extra));
    }

    private static JsonObject ex(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String v = kv[i + 1];
            if (v.matches("-?\\d+")) o.addProperty(kv[i], Integer.parseInt(v));
            else o.addProperty(kv[i], v);
        }
        return o;
    }

    private static Widget tpl(int n, String type, double x, double y, double w, double h, int tilt, boolean shadow, JsonObject extra) {
        Widget base = create("w" + n, type, x, y, w, h, extra);
        return clampWidget(new Widget(base.id, type, x, y, w, h, base.font, base.color, 100, shadow, tilt, extra));
    }

    /** The starting layout for one of the six old styles (the prototype's TEMPLATES). Unknown names give "wall". */
    static KynthosLayout template(String name) {
        List<Widget> ws = new ArrayList<>();
        String bg;
        switch (name == null ? "" : name) {
            case "gallery":
                bg = "game";
                ws.add(tpl(1, "clock", 62, 8, 33, 20, 0, true, ex()));
                ws.add(tpl(2, "date", 62, 28, 33, 5.5, 0, true, ex("align", "right")));
                ws.add(tpl(3, "weather", 62, 34, 33, 5, 0, true, ex("align", "right")));
                ws.add(tpl(4, "np", 5, 8, 34, 10, 0, true, ex()));
                ws.add(tpl(5, "sketch", 6, 58, 22, 28, -3, true, ex()));
                ws.add(tpl(6, "sketch", 30, 62, 18, 24, 4, true, ex("sk", "1")));
                break;
            case "spotlight":
                bg = "black";
                ws.add(tpl(1, "spot", 0, 0, 100, 100, 0, false, ex("g", "0")));
                ws.add(tpl(2, "clock", 76, 6, 20, 12, 0, true, ex()));
                break;
            case "photos":
                bg = "black";
                ws.add(tpl(1, "slides", 0, 0, 100, 100, 0, false, ex("src", "album", "trans", "zoom")));
                ws.add(tpl(2, "clock", 68, 70, 28, 17, 0, true, ex()));
                ws.add(tpl(3, "date", 68, 87, 28, 5, 0, true, ex("align", "right")));
                break;
            case "music":
                bg = "cover";
                ws.add(tpl(1, "np", 8, 18, 84, 64, 0, true, ex("style", "big")));
                break;
            case "clock":
                bg = "black";
                ws.add(tpl(1, "clock", 30, 36, 40, 22, 0, true, ex("align", "mid")));
                ws.add(tpl(2, "date", 30, 58, 40, 5, 0, true, ex("align", "mid")));
                break;
            default:
                bg = "lamp";
                ws.add(tpl(1, "clock", 63, 6, 32, 19, 0, true, ex()));
                ws.add(tpl(2, "date", 63, 25, 32, 5.5, 0, true, ex("align", "right")));
                ws.add(tpl(3, "weather", 63, 31, 32, 5, 0, true, ex("align", "right")));
                ws.add(tpl(4, "note", 6, 10, 15, 21, -4, true, ex("note", "0", "tint", "#ffe58a")));
                ws.add(tpl(5, "sketch", 24, 8, 25, 30, 3, true, ex("sk", "0")));
                ws.add(tpl(6, "photo", 7, 50, 19, 34, -3, true, ex("img", "0")));
                ws.add(tpl(7, "reminder", 30, 52, 15, 21, 4, true, ex()));
                ws.add(tpl(8, "photo", 49, 44, 19, 34, 3, true, ex("img", "2")));
                ws.add(tpl(9, "note", 72, 58, 14, 19, 5, true, ex("note", "1", "tint", "#ffb3c7")));
                break;
        }
        return new KynthosLayout(bg, ws);
    }

    /** The template an old wall with no layout gets, from its saved {@code style}. */
    static KynthosLayout migrate(String oldStyle) {
        return template(TEMPLATES.contains(oldStyle) ? oldStyle : "wall");
    }

    /**
     * The slideshow step in milliseconds: the first Slideshow widget's own {@code every} (10, 20, 60 or 300 seconds)
     * when it has one, else the screensaver's. Never under 5 seconds.
     */
    static long stepMsFor(KynthosLayout l, long saverEveryMs) {
        for (Widget w : l.widgets) {
            if ("slides".equals(w.type) && w.num("every", 0) > 0) return Math.max(5_000L, w.num("every", 0) * 1000L);
        }
        return Math.max(5_000L, saverEveryMs);
    }

    /** The picked refs that are still there, in the order picked; when none were picked (or none are left), all of them. */
    static List<String> slideRefs(List<String> pick, List<String> all) {
        List<String> out = new ArrayList<>();
        if (pick != null) for (String r : pick) if (all.contains(r) && !out.contains(r)) out.add(r);
        return out.isEmpty() ? all : out;
    }

    /** The keys that point at content (not at the look): they are left out when two layouts are compared. */
    private static final String[] CONTENT_KEYS = {"img", "sk", "note", "g", "ref", "noteId", "game", "rem", "hidePast",
            "pick", "every"};

    /**
     * True when two layouts have the same background, the same widgets in the same boxes and with the same look,
     * whatever content those widgets point at. Used to tell a template that was only given real photos and notes
     * from one the person changed ("Custom").
     */
    static boolean sameShape(KynthosLayout a, KynthosLayout b) {
        if (a == null || b == null || !a.bg.equals(b.bg) || a.widgets.size() != b.widgets.size()) return false;
        for (int i = 0; i < a.widgets.size(); i++) {
            Widget x = a.widgets.get(i), y = b.widgets.get(i);
            if (!x.id.equals(y.id) || !x.type.equals(y.type) || x.x != y.x || x.y != y.y || x.w != y.w || x.h != y.h
                    || !x.font.equals(y.font) || !x.color.equals(y.color) || x.op != y.op || x.shadow != y.shadow
                    || x.tilt != y.tilt || !lookExtras(x).equals(lookExtras(y))) {
                return false;
            }
        }
        return true;
    }

    private static JsonObject lookExtras(Widget w) {
        JsonObject o = w.extra.deepCopy();
        for (String k : CONTENT_KEYS) o.remove(k);
        return o;
    }

    /** The layout the TV shows while music plays and the rule is "Music look". */
    static KynthosLayout musicLook() {
        return template("music");
    }

    /**
     * What the TV draws while a song {@code playing}: the Music look ("switch"), the wall as it is ("keep"), or the
     * wall plus a player in the bottom left unless the layout already has one ("add").
     */
    static KynthosLayout forMusic(KynthosLayout l, String rule, boolean playing) {
        if (!playing || rule == null) return l;
        switch (rule) {
            case "switch":
                return musicLook();
            case "add":
                if (l.has("np")) return l;
                return l.add(create("auto", "np", 5, 86, 32, 9, null));
            default:
                return l;
        }
    }

    // ------------------------------------------------------------ clamping

    static double clamp(double v, double lo, double hi) {
        if (Double.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    /** The box kept on the screen (at least half of it) with a sensible size; op, tilt and texts in range. */
    static Widget clampWidget(Widget w) {
        double nw = clamp(w.w, MIN_W, 100);
        double nh = clamp(w.h, MIN_H, 100);
        double nx = clamp(w.x, -nw * 0.5, 100 - nw * 0.5);
        double ny = clamp(w.y, -nh * 0.5, 100 - nh * 0.5);
        int op = (int) clamp(w.op, MIN_OP, 100);
        int tilt = (int) clamp(w.tilt, -MAX_TILT, MAX_TILT);
        return new Widget(w.id, w.type, nx, ny, nw, nh, w.font, w.color, op, w.shadow, tilt, w.extra);
    }

    // ------------------------------------------------------------ JSON

    private static final String[] STRING_KEYS = {"align", "style", "src", "trans", "fit", "frame", "tint", "text"};
    /** Old index keys (before round 67): still read, and rewritten by LayoutMigrate. */
    private static final String[] INT_KEYS = {"img", "note", "g"};
    /** Round 67: references to content by name or id. */
    static final int REF_MAX = 80;
    static final int GAME_KEY_MAX = 120;
    static final int MAX_PICK = 100;
    static final int ID_MAX = 1_000_000_000;
    static final int[] EVERY_SEC = {10, 20, 60, 300};

    static boolean validFont(String f) {
        return f != null && (ROLES.contains(f) || Fonts.FAMILIES.contains(f));
    }

    static boolean validColor(String c) {
        return c != null && ("accent".equals(c) || c.matches("#[0-9a-fA-F]{6}"));
    }

    /**
     * Reads a layout from a phone message or the stored file. Null when {@code json} is not a layout object at
     * all; otherwise a clean layout (bad widgets skipped, the rest clamped).
     */
    static KynthosLayout parse(JsonObject o) {
        if (o == null) return null;
        List<Widget> out = new ArrayList<>();
        JsonElement arr = o.get("widgets");
        String bg = str(o, "bg");
        if (arr != null && arr.isJsonArray()) {
            List<String> seen = new ArrayList<>();
            for (JsonElement e : arr.getAsJsonArray()) {
                if (out.size() >= MAX_WIDGETS) break;
                if (!e.isJsonObject()) continue;
                Widget w = parseWidget(e.getAsJsonObject(), out.size() + 1);
                if (w == null || seen.contains(w.id)) continue;
                seen.add(w.id);
                out.add(w);
            }
        }
        return new KynthosLayout(bg, out, TvEventsLogic.capText(str(o, "bgPhoto"), REF_MAX),
                TvEventsLogic.capText(str(o, "bgGame"), GAME_KEY_MAX));
    }

    /** Parses stored or received text; null when it is not JSON, not an object, or over {@link #MAX_BYTES}. */
    static KynthosLayout parse(String json) {
        if (json == null || json.length() > MAX_BYTES) return null;
        try {
            JsonElement e = JsonParser.parseString(json);
            return e.isJsonObject() ? parse(e.getAsJsonObject()) : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Widget parseWidget(JsonObject o, int index) {
        String type = str(o, "type");
        if (type == null || !TYPES.contains(type)) return null;
        String id = TvEventsLogic.capText(str(o, "id"), 12);
        if (id == null || !id.matches("[A-Za-z0-9_-]+")) id = "w" + index;
        String font = str(o, "font");
        if (!validFont(font)) font = create("x", type, 0, 0, 10, 10, null).font;
        String color = str(o, "color");
        if (!validColor(color)) color = "#ffffff";
        JsonElement sh = o.get("sh");
        boolean shadow = sh == null || !sh.isJsonPrimitive() || !sh.getAsJsonPrimitive().isBoolean() || sh.getAsBoolean();
        JsonObject extra = new JsonObject();
        for (String k : STRING_KEYS) {
            String v = str(o, k);
            if (v == null) continue;
            String capped = "text".equals(k) ? TvEventsLogic.capText(v, TEXT_MAX) : TvEventsLogic.capText(v, 20);
            if (capped != null && !("tint".equals(k) && !validColor(capped))) extra.addProperty(k, capped);
        }
        for (String k : INT_KEYS) {
            Double d = num(o, k);
            if (d != null) extra.addProperty(k, (int) clamp(Math.round(d), 0, 99));
        }
        readRefs(o, extra);
        Double x = num(o, "x"), y = num(o, "y"), w = num(o, "w"), h = num(o, "h"), op = num(o, "op"), tilt = num(o, "tilt");
        double[] d = defaultSize(type);
        return clampWidget(new Widget(id, type, x == null ? 0 : x, y == null ? 0 : y, w == null ? d[0] : w,
                h == null ? d[1] : h, font, color, op == null ? 100 : (int) Math.round(op), shadow,
                tilt == null ? 0 : (int) Math.round(tilt), extra));
    }

    /** The round 67 reference keys of a widget: ref, sk, game, rem, noteId, pick, every, hidePast. */
    private static void readRefs(JsonObject o, JsonObject extra) {
        String ref = TvEventsLogic.capText(str(o, "ref"), REF_MAX);
        if (ref != null) extra.addProperty("ref", ref);
        String game = TvEventsLogic.capText(str(o, "game"), GAME_KEY_MAX);
        if (game != null) extra.addProperty("game", game);
        // A sketch is its saved file's name; before round 67 it was an index (a number), still read.
        JsonElement sk = o.get("sk");
        if (sk != null && sk.isJsonPrimitive()) {
            if (sk.getAsJsonPrimitive().isString()) {
                String id = TvEventsLogic.capText(sk.getAsString(), REF_MAX);
                if (id != null) extra.addProperty("sk", id);
            } else {
                Double d = num(o, "sk");
                if (d != null) extra.addProperty("sk", (int) clamp(Math.round(d), 0, 99));
            }
        }
        Double noteId = num(o, "noteId");
        if (noteId != null) extra.addProperty("noteId", (long) clamp(Math.round(noteId), 0, ID_MAX));
        // A reminder is "next" or the id of one.
        JsonElement rem = o.get("rem");
        if (rem != null && rem.isJsonPrimitive()) {
            if (rem.getAsJsonPrimitive().isString()) {
                String v = rem.getAsString();
                if ("next".equals(v)) extra.addProperty("rem", "next");
                else if (v.matches("[0-9]{1,9}")) extra.addProperty("rem", Long.parseLong(v));
            } else {
                Double d = num(o, "rem");
                if (d != null) extra.addProperty("rem", (long) clamp(Math.round(d), 0, ID_MAX));
            }
        }
        JsonElement hide = o.get("hidePast");
        if (hide != null && hide.isJsonPrimitive() && hide.getAsJsonPrimitive().isBoolean()) {
            extra.addProperty("hidePast", hide.getAsBoolean());
        }
        Double every = num(o, "every");
        if (every != null) {
            for (int e : EVERY_SEC) if (e == Math.round(every)) extra.addProperty("every", e);
        }
        JsonElement pick = o.get("pick");
        if (pick != null && pick.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement e : pick.getAsJsonArray()) {
                if (out.size() >= MAX_PICK) break;
                if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) continue;
                String r = TvEventsLogic.capText(e.getAsString(), REF_MAX);
                if (r != null) out.add(r);
            }
            extra.add("pick", out);
        }
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("v", VERSION);
        o.addProperty("bg", bg);
        if (bgPhoto != null) o.addProperty("bgPhoto", bgPhoto);
        if (bgGame != null) o.addProperty("bgGame", bgGame);
        JsonArray arr = new JsonArray();
        for (Widget w : widgets) {
            JsonObject j = new JsonObject();
            j.addProperty("id", w.id);
            j.addProperty("type", w.type);
            j.addProperty("x", round(w.x));
            j.addProperty("y", round(w.y));
            j.addProperty("w", round(w.w));
            j.addProperty("h", round(w.h));
            j.addProperty("font", w.font);
            j.addProperty("color", w.color);
            j.addProperty("op", w.op);
            j.addProperty("sh", w.shadow);
            if (w.tilt != 0) j.addProperty("tilt", w.tilt);
            for (String k : w.extra.keySet()) j.add(k, w.extra.get(k));
            arr.add(j);
        }
        o.add("widgets", arr);
        return o;
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static Double num(JsonObject o, String k) {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return null;
        try {
            double d = e.getAsDouble();
            return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
