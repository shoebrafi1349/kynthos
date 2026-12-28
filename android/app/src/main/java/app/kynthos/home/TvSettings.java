package app.kynthos.home;

import android.content.Context;
import android.provider.Settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Every TV setting in one list (round 65): eight sections, each a flat list of rows, no screen opens another
 * screen. The schema below is the single source: the TV's Settings screen, the phone's "TV settings" page and the
 * {@code tv.settings.set} event all read it, so a row exists once and shows the same value on both. The schema and
 * the checking of values are pure (unit tested); {@link #get} and {@link #set} reach the real stores the rows
 * stand for (KynthosLook, the Family wall, fonts, stream quality, comfort...). Values travel as strings.
 */
final class TvSettings {
    enum Type { BOOL, CHOICE, RANGE, THEME, FONTS, STUDIO, LIST, INFO, ACTION }

    /** One row. {@code opts} is {value, label} pairs for CHOICE; {@code numeric} says the value is sent as a number. */
    static final class Row {
        final String key;
        final String label;
        final Type type;
        final String sub;
        final String[][] opts;
        final boolean numeric;
        final int min;
        final int max;
        final int step;
        final String unit;
        final String act;

        Row(String key, String label, Type type, String sub, String[][] opts, boolean numeric, int min, int max,
            int step, String unit, String act) {
            this.key = key;
            this.label = label;
            this.type = type;
            this.sub = sub;
            this.opts = opts;
            this.numeric = numeric;
            this.min = min;
            this.max = max;
            this.step = step;
            this.unit = unit;
            this.act = act;
        }

        /** True for a row whose value the phone can change inline (switches, choices, sliders). */
        boolean isValue() {
            return type == Type.BOOL || type == Type.CHOICE || type == Type.RANGE || type == Type.THEME;
        }

        int optionIndex(String value) {
            if (opts == null) return 0;
            for (int i = 0; i < opts.length; i++) if (opts[i][0].equals(value)) return i;
            return 0;
        }

        String optionLabel(String value) {
            if (opts == null) return value;
            for (String[] o : opts) if (o[0].equals(value)) return o[1];
            // "Start from" says Custom once the layout was changed from its template (round 67).
            if (ScreensaverSettings.CUSTOM.equals(value)) return "Custom";
            return value;
        }

        boolean hasOption(String value) {
            if (opts == null) return false;
            for (String[] o : opts) if (o[0].equals(value)) return true;
            return false;
        }
    }

    static final class Section {
        final String key;
        final String name;
        final List<Row> rows;

        Section(String key, String name, Row... rows) {
            this.key = key;
            this.name = name;
            this.rows = Collections.unmodifiableList(Arrays.asList(rows));
        }
    }

    private static Row bool(String k, String label, String sub) {
        return new Row(k, label, Type.BOOL, sub, null, false, 0, 0, 0, null, null);
    }

    private static Row choice(String k, String label, String sub, boolean numeric, String... pairs) {
        String[][] o = new String[pairs.length / 2][];
        for (int i = 0; i < o.length; i++) o[i] = new String[]{pairs[i * 2], pairs[i * 2 + 1]};
        return new Row(k, label, Type.CHOICE, sub, o, numeric, 0, 0, 0, null, null);
    }

    private static Row range(String k, String label, int min, int max, int step) {
        return new Row(k, label, Type.RANGE, null, null, true, min, max, step, "%", null);
    }

    private static Row plain(String k, String label, Type t, String sub, String act) {
        return new Row(k, label, t, sub, null, false, 0, 0, 0, null, act);
    }

    static final List<Section> SECTIONS = Collections.unmodifiableList(Arrays.asList(
            new Section("saver", "Screensaver",
                    bool("on", "Kynthos screensaver", "shows after the TV sits idle"),
                    plain("layout", "Wall layout", Type.STUDIO, "add, move and resize widgets", null),
                    choice("tpl", "Start from", "replaces the layout", false, "wall", "Family wall", "gallery", "Gallery",
                            "spotlight", "Spotlight", "photos", "Photos", "music", "Music", "clock", "Clock"),
                    choice("after", "Start after", null, true, "5", "5 min", "10", "10 min", "20", "20 min", "30", "30 min"),
                    choice("every", "Slideshow interval", "photo and game slideshows", true, "10", "10 s", "20", "20 s",
                            "60", "1 min", "300", "5 min"),
                    range("dim", "Dim", 0, 80, 10),
                    bool("night", "Darker at night", "11 pm to 6 am, 20% darker"),
                    choice("off", "Turn the TV off after", null, true, "0", "Never", "1", "1 h", "2", "2 h", "4", "4 h"),
                    choice("music", "When music plays", null, false, "switch", "Music look", "keep", "Keep my wall",
                            "add", "Wall + player")),
            new Section("look", "Look and fonts",
                    plain("theme", "Colours", Type.THEME, "day for what you press, night for what is chosen", null),
                    choice("icon", "App icon", "where Kynthos shows itself on the TV", false, "pad", "Controller", "blocks", "Blocks",
                            "valley", "Valley", "world", "World"),
                    choice("iconColour", "Icon colours", null, false, "follow", "Follow the colours", "ice", "Gold and ice",
                            "violet", "Sunflower and violet", "mint", "Mint and berry", "ember", "Sky and ember",
                            "rose", "Rose and fern", "gold", "Lime and plum", "crimson", "Crimson and frost",
                            "mono", "Coral and lagoon"),
                    plain("pair", "Fonts", Type.FONTS, "for titles and text", null),
                    choice("clockSize", "Home clock size", null, false, "1", "Normal", "1.2", "1.2x", "1.3", "1.3x",
                            "1.4", "1.4x"),
                    choice("corners", "Card corners", null, false, "sharp", "Sharp", "rounded", "Rounded", "pill", "Pill"),
                    choice("ring", "Focus ring", null, false, "double", "Double", "glow", "Colour", "grow", "Grow only")),
            new Section("home", "Home",
                    choice("homeKind", "Home screen", "hold Home still switches", false, "family", "Family", "games", "Games"),
                    bool("h24", "24-hour clock", "home, screensaver and quick panel"),
                    choice("wp", "Wallpaper", null, false, "game", "Game art", "wash", "Colour wash", "photo", "A photo",
                            "mountain", "Mountain"),
                    range("wpDim", "Wallpaper dim", 0, 80, 10),
                    range("wpBlur", "Wallpaper blur", 0, 100, 10),
                    bool("hints", "Key hints", "the line at the bottom")),
            new Section("comfort", "Comfort",
                    bool("protect", "Protect the screen", "moves bright parts a little"),
                    bool("motion", "Reduce motion", "fades instead of zooms"),
                    bool("margins", "Safe margins", "if the edges are cut off"),
                    bool("sounds", "Navigation sounds", null)),
            new Section("apps", "Apps and rows",
                    plain("rows", "Rows", Type.LIST, "app rows: show, hide and order", null),
                    plain("hidden", "Hidden apps and games", Type.LIST, "OK shows one again", null),
                    plain("backup", "Back up layout to the PC", Type.ACTION, null, "Back up"),
                    plain("restore", "Restore layout from the PC", Type.ACTION, null, "Restore")),
            new Section("stream", "Streaming",
                    choice("quality", "Stream quality", "Very poor, Poor, OK or Good", false, "VERY_POOR", "Very poor",
                            "POOR", "Poor", "OK", "OK", "GOOD", "Good"),
                    bool("autoq", "Fix choppy streams by itself", null),
                    bool("stats", "Show stream stats", null),
                    bool("warn", "Warn when the stream struggles", null),
                    plain("pergame", "Per-game quality", Type.LIST, "left and right change it, OK uses the default", null)),
            new Section("tv", "This TV",
                    choice("guard", "Volume guard", "the volume it starts at", true, "0", "Off", "25", "25", "30", "30",
                            "35", "35", "40", "40"),
                    choice("sleep", "Sleep timer", null, true, "0", "Off", "15", "15 min", "30", "30 min", "60", "1 h",
                            "90", "1.5 h", "120", "2 h"),
                    bool("adb", "Wireless debugging", null),
                    plain("city", "Weather city", Type.ACTION, null, "Change"),
                    plain("android", "Android settings", Type.ACTION, null, "Open")),
            new Section("kynthos", "Kynthos",
                    plain("update", "Update Kynthos", Type.ACTION, null, "Check"),
                    plain("paired", "Paired as", Type.INFO, null, null),
                    plain("support", "Support Kynthos", Type.ACTION, null, "Show the codes"),
                    plain("about", "About", Type.INFO, null, null))));

    /** The theme keys (KynthosLook.THEMES, kept here so the pure checks never load Android colours). */
    static final String[] THEME_KEYS = {"E1", "E2", "E3", "E4", "E5", "E6", "E7", "E8"};

    private TvSettings() {}

    static Row row(String key) {
        for (Section s : SECTIONS) for (Row r : s.rows) if (r.key.equals(key)) return r;
        return null;
    }

    /** The name of the section a row is in ("Apps and rows"), or "" for an unknown key. */
    static String sectionNameOf(String key) {
        for (Section s : SECTIONS) for (Row r : s.rows) if (r.key.equals(key)) return s.name;
        return "";
    }

    /** The font element keys a phone may also send ({@code fo_clock}...). */
    static boolean isFontKey(String key) {
        return key != null && key.startsWith("fo_") && Fonts.ROLES.contains(key.substring(3));
    }

    // ------------------------------------------------------------ checking (pure)

    /**
     * The value to store for {@code key}, or null when it is not acceptable: a switch must be true or false, a
     * choice one of its options, a range a number (clamped to its limits and rounded to its step), a theme one of
     * E1 to E8, and the font keys a bundled family.
     */
    static String clean(String key, String raw) {
        if (raw == null) return null;
        // The HDMI 1 name (round 66) is a free text kept by TvInput; an empty one goes back to "HDMI 1".
        if ("hdmi1Name".equals(key)) return TvInputLogic.cleanName(raw);
        if (isFontKey(key)) return Fonts.FROM_PAIR.equals(raw) || Fonts.FAMILIES.contains(raw) ? raw : null;
        Row r = row(key);
        if (r == null) return null;
        switch (r.type) {
            case BOOL:
                return "true".equals(raw) || "false".equals(raw) ? raw : null;
            case CHOICE:
                for (String[] o : r.opts) if (o[0].equals(raw)) return raw;
                return null;
            case RANGE:
                try {
                    int v = (int) Math.round(Double.parseDouble(raw));
                    v = Math.max(r.min, Math.min(r.max, v));
                    if (r.step > 1) v = Math.round(v / (float) r.step) * r.step;
                    return Integer.toString(Math.max(r.min, Math.min(r.max, v)));
                } catch (NumberFormatException e) {
                    return null;
                }
            case THEME:
                for (String t : THEME_KEYS) if (t.equals(raw)) return raw;
                return null;
            case FONTS:
                for (String[] p : Fonts.PAIRS) if (p[0].equals(raw)) return raw;
                return null;
            default:
                return null;
        }
    }

    /** A JSON value as the string {@link #clean} expects: true as "true", 10.0 as "10". */
    static String text(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return Boolean.toString(p.getAsBoolean());
        if (p.isNumber()) {
            double d = p.getAsDouble();
            return d == Math.rint(d) && Math.abs(d) < 1e9 ? Long.toString((long) d) : Double.toString(d);
        }
        return p.getAsString();
    }

    /** The value as JSON: a boolean, a number for numeric rows, or text. */
    static JsonElement json(Row r, String value) {
        if (r.type == Type.BOOL) return new JsonPrimitive("true".equals(value));
        if (r.type == Type.RANGE || (r.type == Type.CHOICE && r.numeric)) {
            try {
                return new JsonPrimitive(Double.parseDouble(value) == Math.rint(Double.parseDouble(value))
                        ? (Number) Long.valueOf((long) Double.parseDouble(value)) : (Number) Double.valueOf(value));
            } catch (NumberFormatException e) {
                return new JsonPrimitive(value);
            }
        }
        return new JsonPrimitive(value);
    }

    /** The next value of a choice or range one step left (-1) or right (+1), or the same value at the end. */
    static String step(Row r, String current, int dir) {
        if (r.type == Type.RANGE) {
            int v;
            try {
                v = Integer.parseInt(current);
            } catch (NumberFormatException e) {
                v = r.min;
            }
            return Integer.toString(Math.max(r.min, Math.min(r.max, v + dir * r.step)));
        }
        if (r.type == Type.CHOICE) {
            // A value that is not a choice ("Custom") moves to the first or the last one, never to the second.
            if (!r.hasOption(current)) return dir >= 0 ? r.opts[0][0] : r.opts[r.opts.length - 1][0];
            int i = Math.max(0, Math.min(r.opts.length - 1, r.optionIndex(current) + dir));
            return r.opts[i][0];
        }
        if (r.type == Type.THEME) {
            int n = THEME_KEYS.length, at = 0;
            for (int i = 0; i < n; i++) if (THEME_KEYS[i].equals(current)) at = i;
            return THEME_KEYS[(at + dir + n) % n];
        }
        if (r.type == Type.FONTS) {
            int n = Fonts.PAIRS.length;
            return Fonts.PAIRS[(Fonts.pairIndex(current) + dir + n) % n][0];
        }
        return current;
    }

    // ------------------------------------------------------------ change listeners

    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    /** Told (on the calling thread) after a setting changed; the launcher redraws what depends on it. */
    static void addListener(Runnable l) {
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    static void removeListener(Runnable l) {
        LISTENERS.remove(l);
    }

    /** Tells the listeners something changed outside {@link #set} (a job from the phone, a restored layout). */
    static void notifyChanged() {
        fire();
    }

    private static void fire() {
        for (Runnable l : LISTENERS) l.run();
    }

    // ------------------------------------------------------------ the real stores

    /**
     * The current value of a row, as a string; "" for rows that are actions or lists. A slider's value is always one
     * of its steps (a Dim of 15 or a Wallpaper dim of 11 read as the nearest step), so the phone and the TV agree.
     */
    static String get(Context c, String key) {
        String v = getRaw(c, key);
        Row r = row(key);
        if (r != null && r.type == Type.RANGE) {
            String snapped = clean(key, v);
            if (snapped != null) return snapped;
        }
        return v;
    }

    private static String getRaw(Context c, String key) {
        if (isFontKey(key)) return Fonts.load(c).overrides.get(key.substring(3));
        KynthosLook look = KynthosLook.load(c);
        ScreensaverSettings s = WallStore.load(c).settings;
        switch (key) {
            case "on": return Boolean.toString(s.on);
            case "tpl": return s.style;
            case "after": return Integer.toString(s.afterMin);
            case "every": return Integer.toString(s.everySec);
            case "dim": return Integer.toString(s.dim);
            case "night": return Boolean.toString(s.night);
            case "off": return Integer.toString(s.offHours);
            case "music": return s.music;
            case "theme": return look.theme;
            case "icon": return KynthosLook.iconDesign(c);
            case "iconColour": return KynthosLook.iconColour(c).isEmpty() ? "follow" : KynthosLook.iconColour(c);
            case "pair": return Fonts.load(c).pair;
            case "clockSize": return look.clockSize;
            case "corners": return look.corners;
            case "ring": return look.ring;
            case "homeKind": return HomeChoice.initial(HomeChoice.load(c));
            case "h24": return Boolean.toString(look.clock24);
            case "wp": return WallpaperStore.load(c).type;
            case "wpDim": return Integer.toString(Math.round(WallpaperStore.load(c).dim * 100));
            case "wpBlur": return Integer.toString(Math.round(WallpaperStore.load(c).blur * 100));
            case "hints": return Boolean.toString(FamilyHints.enabled(c));
            case "protect": return Boolean.toString(look.protectScreen);
            case "motion": return Boolean.toString(look.reduceMotion);
            case "margins": return Boolean.toString(look.safeMargins);
            case "sounds": return Boolean.toString(look.navSounds);
            case "quality": return StreamChoice.preset(c, StreamPlan.Network.TV).name();
            case "autoq": return Boolean.toString(StreamQuality.isAuto(c));
            case "stats": return Boolean.toString(StreamPrefs.tvStats(c));
            case "warn": return Boolean.toString(StreamPrefs.tvWarn(c));
            case "guard": return Integer.toString(VolumeGuard.level(c));
            case "sleep": return nearestSleep(SleepTimer.minutesLeft(SleepTimer.load(c), System.currentTimeMillis()));
            case "adb": return Boolean.toString(adbOn(c));
            default: return "";
        }
    }

    private static String nearestSleep(int minutesLeft) {
        if (minutesLeft <= 0) return "0";
        Row r = row("sleep");
        for (String[] o : r.opts) {
            if (Integer.parseInt(o[0]) >= minutesLeft) return o[0];
        }
        return r.opts[r.opts.length - 1][0];
    }

    private static boolean adbOn(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), "adb_wifi_enabled", 0) == 1;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Checks and stores one value; true when it was accepted. Fires the change listeners once. */
    static boolean set(Context c, String key, String raw) {
        String v = clean(key, raw);
        if (v == null || !available(c, key, v)) return false;
        write(c, key, v);
        fire();
        WallSync.push(c); // phones see a change made on the TV itself (round 67)
        return true;
    }

    /** Applies a {@code tv.settings.set} message: every key it knows, each checked; the rest is ignored. */
    static int apply(Context c, JsonObject data) {
        if (data == null) return 0;
        int n = 0;
        for (String key : data.keySet()) {
            String v = clean(key, text(data.get(key)));
            if (v == null || !available(c, key, v)) continue;
            write(c, key, v);
            n++;
        }
        if (n > 0) fire();
        return n;
    }

    /** Every row's value as JSON (what the phone's page reads back), under the same keys the event carries. */
    static JsonObject snapshot(Context c) {
        JsonObject o = new JsonObject();
        for (Section s : SECTIONS) {
            for (Row r : s.rows) {
                if (!r.isValue() && r.type != Type.FONTS) continue;
                String v = get(c, r.key);
                if (r.type == Type.FONTS) o.addProperty("pair", v);
                else o.add(r.key, json(r, v));
            }
        }
        for (String role : Fonts.ROLES) o.addProperty("fo_" + role, get(c, "fo_" + role));
        o.addProperty("hdmi1Name", TvInput.name(c));
        o.addProperty("sleepLeft", sleepLeft(c));
        o.addProperty("wpPhoto", WallpaperStore.getPhotoFile(c).isFile());
        o.addProperty("saverSet", ScreensaverSetup.isSet(c));
        o.add("lists", TvOps.shared(c));
        return o;
    }

    /** Puts the wallpaper's dim and blur on their 10 percent steps once (an older build could leave 11 or 15). */
    static void snapWallpaperOnce(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("kynthos_tv", Context.MODE_PRIVATE);
        if (p.getBoolean("wp_snapped_r67", false)) return;
        WallpaperStore.Choice o = WallpaperStore.load(c);
        float dim = Integer.parseInt(clean("wpDim", Integer.toString(Math.round(o.dim * 100)))) / 100f;
        float blur = Integer.parseInt(clean("wpBlur", Integer.toString(Math.round(o.blur * 100)))) / 100f;
        if (Math.abs(dim - o.dim) > 0.001f || Math.abs(blur - o.blur) > 0.001f) {
            WallpaperStore.save(c, new WallpaperStore.Choice(o.type, o.palette, dim, blur));
        }
        p.edit().putBoolean("wp_snapped_r67", true).apply();
    }

    /** Minutes left on the sleep timer, 0 when it is off (shown as "12 min left" on both screens). */
    static int sleepLeft(Context c) {
        return SleepTimer.minutesLeft(SleepTimer.load(c), System.currentTimeMillis());
    }

    /** "12 min left", "1 h 5 min left"; "" when the timer is off. */
    static String sleepLeftText(int minutes) {
        if (minutes <= 0) return "";
        if (minutes < 60) return minutes + " min left";
        int h = minutes / 60, m = minutes % 60;
        return m == 0 ? h + " h left" : h + " h " + m + " min left";
    }

    /** Who this device is paired as on the PC, and with which PC; "Not paired yet" before pairing. */
    static String pairedAs(Context c) {
        KynthosConfig config = KynthosConfig.load(c);
        if (config == null) return "Not paired yet";
        String pc = config.name == null || config.name.trim().isEmpty() ? "" : " on " + config.name.trim();
        return DeviceName.get(c) + pc;
    }

    /**
     * Whether {@code value} can be set on this TV now: Wallpaper "A photo" needs a photo to show (the phone sends one
     * from the Wallpaper card first). Everything else always can.
     */
    static boolean available(Context c, String key, String value) {
        return !("wp".equals(key) && WallpaperStore.TYPE_PHOTO.equals(value)
                && !WallpaperStore.getPhotoFile(c).isFile());
    }

    /** As {@link #step}, skipping a choice this TV cannot take yet (Wallpaper "A photo" without a photo). */
    static String stepFor(Context c, Row r, String current, int dir) {
        String next = step(r, current, dir);
        if (r.type == Type.CHOICE && !available(c, r.key, next) && !next.equals(current)) {
            String after = step(r, next, dir);
            return available(c, r.key, after) ? after : current;
        }
        return next;
    }

    private static void writeSaver(Context c, String saverKey, JsonElement value) {
        JsonObject d = new JsonObject();
        d.add(saverKey, value);
        WallStore.apply(c, "screensaver.set", d, System.currentTimeMillis());
    }

    private static void write(Context c, String key, String v) {
        if (isFontKey(key)) {
            Fonts.save(c, key, v);
            return;
        }
        boolean on = "true".equals(v);
        if ("hdmi1Name".equals(key)) {
            JsonObject d = new JsonObject();
            d.addProperty("name", v);
            TvInput.apply(c, d);
            return;
        }
        switch (key) {
            case "on": ScreensaverSetting.set(c, on); return;
            case "tpl": {
                // The layout it replaces can be brought back for ten minutes (the Studio's Undo, wall.layout.undo).
                LayoutUndo.keep(c, WallStore.load(c), System.currentTimeMillis());
                KynthosLayout t = KynthosLayout.template(v);
                JsonObject d = t.toJson();
                d.addProperty("from", v);
                WallStore.apply(c, KynthosWall.LAYOUT_SET, d, System.currentTimeMillis());
                return;
            }
            case "after":
                writeSaver(c, "after", new JsonPrimitive(Integer.parseInt(v)));
                ScreensaverSetup.trySetTimeout(c, Integer.parseInt(v)); // applies at once, not at the next minute check
                return;
            case "every": writeSaver(c, "every", new JsonPrimitive(Integer.parseInt(v))); return;
            case "dim": writeSaver(c, "dim", new JsonPrimitive(Integer.parseInt(v))); return;
            case "night": writeSaver(c, "night", new JsonPrimitive(on)); return;
            case "off": writeSaver(c, "off", new JsonPrimitive(Integer.parseInt(v))); return;
            case "music": writeSaver(c, "music", new JsonPrimitive(v)); return;
            case "pair": Fonts.save(c, "pair", v); return;
            case "icon": KynthosLook.chooseIcon(c, v, KynthosLook.iconColour(c)); return;
            case "iconColour": KynthosLook.chooseIcon(c, KynthosLook.iconDesign(c), "follow".equals(v) ? "" : v); return;
            case "homeKind": HomeChoice.save(c, v); return;
            case "wp": {
                WallpaperStore.Choice o = WallpaperStore.load(c);
                WallpaperStore.save(c, new WallpaperStore.Choice(v, o.palette, o.dim, o.blur));
                return;
            }
            case "wpDim": {
                WallpaperStore.Choice o = WallpaperStore.load(c);
                WallpaperStore.save(c, new WallpaperStore.Choice(o.type, o.palette, Integer.parseInt(v) / 100f, o.blur));
                return;
            }
            case "wpBlur": {
                WallpaperStore.Choice o = WallpaperStore.load(c);
                WallpaperStore.save(c, new WallpaperStore.Choice(o.type, o.palette, o.dim, Integer.parseInt(v) / 100f));
                return;
            }
            case "hints": FamilyHints.setEnabled(c, on); return;
            case "quality": StreamChoice.choose(c, StreamPlan.Network.TV, StreamPlan.Preset.valueOf(v)); return;
            case "autoq": StreamQuality.setAuto(c, on); return;
            case "stats": StreamPrefs.setTvStats(c, on); return;
            case "warn": StreamPrefs.setTvWarn(c, on); return;
            case "guard": VolumeGuard.save(c, Integer.parseInt(v)); return;
            case "sleep": {
                int min = Integer.parseInt(v);
                long end = min <= 0 ? 0 : System.currentTimeMillis() + min * 60_000L;
                SleepTimer.save(c, end);
                if (HomeKeyService.isRunning()) HomeKeyService.scheduleSleep(end);
                return;
            }
            case "adb": TvTools.run(c, on ? TvEvent.TOOL_ADB_ON : TvEvent.TOOL_ADB_OFF); return;
            default: break;
        }
        writeLook(c, key, v, on);
    }

    /** The rows kept in KynthosLook (one file on the TV). */
    private static void writeLook(Context c, String key, String v, boolean on) {
        KynthosLook look = KynthosLook.load(c);
        switch (key) {
            case "theme":
                look.theme = v;
                break;
            case "clockSize": look.clockSize = v; break;
            case "corners": look.corners = v; break;
            case "ring": look.ring = v; break;
            case "h24":
                // One switch for the home clock, the screensaver and the quick panel.
                look.clock24 = on;
                writeSaver(c, "h24", new JsonPrimitive(on));
                KynthosClock.follow(c);
                break;
            case "protect": look.protectScreen = on; break;
            case "motion": look.reduceMotion = on; break;
            case "margins": look.safeMargins = on; break;
            case "sounds": look.navSounds = on; break;
            default: return;
        }
        look.save();
    }

    /** The rows of every section a search finds (label, sub text or section name), for the phone's search box. */
    static List<Row> search(String query) {
        List<Row> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase();
        for (Section s : SECTIONS) {
            for (Row r : s.rows) {
                if (q.isEmpty() || (r.label + " " + (r.sub == null ? "" : r.sub) + " " + s.name).toLowerCase().contains(q)) out.add(r);
            }
        }
        return out;
    }
}
