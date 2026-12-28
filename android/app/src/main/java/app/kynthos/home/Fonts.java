package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Build;

import com.google.gson.JsonObject;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The TV's fonts (round 65): eight bundled families, six pairs, and an override per element. A font is looked up
 * by role: the element's own override, else the chosen pair (title or body face), else Bai Jamjuree. A wall
 * widget can name its own family, which beats everything. Names and the lookup are pure (tested); loading a
 * Typeface needs the app's resources and assets. Bai Jamjuree and JetBrains Mono are font resources; the other
 * six ship as static or variable TTFs in {@code assets/fonts} (SIL OFL, licences in {@code assets/licenses}).
 */
final class Fonts {
    static final String DEFAULT_FAMILY = "Bai Jamjuree";
    static final List<String> FAMILIES = Arrays.asList("Bai Jamjuree", "Fraunces", "Outfit", "Bebas Neue", "Nunito",
            "Caveat", "Pixelify Sans", "JetBrains Mono");
    /** The four roles an element can be. */
    static final List<String> ROLES = Arrays.asList("clock", "title", "body", "note");
    static final String FROM_PAIR = "pair";

    /** A pair: key, face for clock and titles, face for the rest, label. */
    static final String[][] PAIRS = {
            {"kynthos", "Bai Jamjuree", "Bai Jamjuree", "Kynthos (today)"},
            {"editorial", "Fraunces", "Outfit", "Editorial"},
            {"poster", "Bebas Neue", "Outfit", "Poster"},
            {"soft", "Nunito", "Nunito", "Soft and round"},
            {"hand", "Caveat", "Nunito", "Handwritten"},
            {"retro", "Pixelify Sans", "JetBrains Mono", "Retro pixel"},
    };

    private static final String PREFS = "kynthos_fonts";
    private static final Map<String, Typeface> CACHE = new HashMap<>();
    /** True in the TV's own screens: KynthosUi.font then follows the body face of the chosen pair. */
    private static volatile boolean tvActive;
    private static volatile String tvBody = DEFAULT_FAMILY;

    private Fonts() {}

    static String[] pairOf(String key) {
        for (String[] p : PAIRS) if (p[0].equals(key)) return p;
        return PAIRS[0];
    }

    static int pairIndex(String key) {
        for (int i = 0; i < PAIRS.length; i++) if (PAIRS[i][0].equals(key)) return i;
        return 0;
    }

    /** The family for a role, as the prototype's fam(): override, else the pair, else Bai Jamjuree. */
    static String family(String pairKey, Map<String, String> overrides, String role) {
        String[] p = pairOf(pairKey);
        String over = overrides == null ? null : overrides.get(role);
        if (over != null && !FROM_PAIR.equals(over) && FAMILIES.contains(over)) return over;
        switch (role == null ? "" : role) {
            case "clock": case "title": case "note": return p[1];
            case "body": return p[2];
            default: return DEFAULT_FAMILY;
        }
    }

    /** A widget's font field is a role or a family; the family to draw it in. */
    static String widgetFamily(String widgetFont, String pairKey, Map<String, String> overrides) {
        if (widgetFont != null && FAMILIES.contains(widgetFont)) return widgetFont;
        if (widgetFont != null && ROLES.contains(widgetFont)) return family(pairKey, overrides, widgetFont);
        return DEFAULT_FAMILY;
    }

    /** The saved choice: pair key and overrides ("pair" or a family) for each role. */
    static final class Choice {
        final String pair;
        final Map<String, String> overrides;

        Choice(String pair, Map<String, String> overrides) {
            this.pair = pair;
            this.overrides = overrides;
        }

        String family(String role) {
            return Fonts.family(pair, overrides, role);
        }

        String widget(String widgetFont) {
            return widgetFamily(widgetFont, pair, overrides);
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("pair", pair);
            for (String r : ROLES) o.addProperty("fo_" + r, overrides.containsKey(r) ? overrides.get(r) : FROM_PAIR);
            return o;
        }
    }

    static Choice defaults() {
        Map<String, String> m = new HashMap<>();
        for (String r : ROLES) m.put(r, "note".equals(r) ? "Caveat" : FROM_PAIR);
        return new Choice("kynthos", m);
    }

    /** Checks one setting key ({@code pair} or {@code fo_<role>}) and returns the choice with it applied. */
    static Choice with(Choice c, String key, String value) {
        Map<String, String> m = new HashMap<>(c.overrides);
        String pair = c.pair;
        if ("pair".equals(key)) {
            for (String[] p : PAIRS) if (p[0].equals(value)) pair = value;
        } else if (key != null && key.startsWith("fo_") && ROLES.contains(key.substring(3))
                && (FROM_PAIR.equals(value) || FAMILIES.contains(value))) {
            m.put(key.substring(3), value);
        }
        return new Choice(pair, m);
    }

    static Choice fromJson(JsonObject o) {
        Choice c = defaults();
        if (o == null) return c;
        for (Map.Entry<String, com.google.gson.JsonElement> e : o.entrySet()) {
            if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isString()) {
                c = with(c, e.getKey(), e.getValue().getAsString());
            }
        }
        return c;
    }

    // ------------------------------------------------------------ storage and typefaces

    static Choice load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Choice ch = defaults();
        ch = with(ch, "pair", p.getString("pair", "kynthos"));
        for (String r : ROLES) ch = with(ch, "fo_" + r, p.getString("fo_" + r, ch.overrides.get(r)));
        return ch;
    }

    static void save(Context c, String key, String value) {
        Choice next = with(load(c), key, value);
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        e.putString("pair", next.pair);
        for (String r : ROLES) e.putString("fo_" + r, next.overrides.get(r));
        e.apply();
        refreshTv(c);
    }

    /** Makes KynthosUi.font follow the body face on this TV (called by the TV's screens when they start and on change). */
    static void enableForTv(Context c) {
        tvActive = true;
        refreshTv(c);
    }

    private static void refreshTv(Context c) {
        tvBody = load(c).family("body");
    }

    /** The TV-wide body face for a non-mono weight, or null when this is not a TV screen or the default is chosen. */
    static Typeface tvOverride(Context c, boolean mono, boolean bold) {
        if (!tvActive || mono || DEFAULT_FAMILY.equals(tvBody)) return null;
        return typeface(c, tvBody, bold);
    }

    /**
     * The face for a role on the TV: the chosen family, but with the default pair the screen keeps the exact weight it
     * always had ({@code original}), so nothing changes until a font is picked.
     */
    static Typeface roleFace(Context c, String role, KynthosUi.Weight original) {
        String family = load(c).family(role);
        if (DEFAULT_FAMILY.equals(family)) return KynthosUi.fontResource(c, original);
        return typeface(c, family, original == KynthosUi.Weight.SEMIBOLD || original == KynthosUi.Weight.BOLD);
    }

    /** The Typeface for a family; {@code bold} picks the heavier weight (semibold 600 on the variable fonts). */
    static synchronized Typeface typeface(Context c, String family, boolean bold) {
        String key = family + (bold ? "|b" : "|r");
        Typeface t = CACHE.get(key);
        if (t != null) return t;
        t = loadFace(c.getApplicationContext(), family, bold);
        CACHE.put(key, t);
        return t;
    }

    private static Typeface loadFace(Context c, String family, boolean bold) {
        try {
            switch (family) {
                case "Bai Jamjuree": return KynthosUi.fontResource(c, bold ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR);
                case "JetBrains Mono": return KynthosUi.fontResource(c, KynthosUi.Weight.MONO);
                case "Fraunces": return asset(c, "fraunces.ttf", bold ? 700 : 400);
                case "Outfit": return asset(c, "outfit.ttf", bold ? 600 : 400);
                case "Bebas Neue": return asset(c, "bebas_neue.ttf", 400);
                case "Nunito": return asset(c, "nunito.ttf", bold ? 800 : 400);
                case "Caveat": return asset(c, "caveat.ttf", bold ? 700 : 600);
                case "Pixelify Sans": return asset(c, "pixelify_sans.ttf", bold ? 600 : 400);
                default: return Typeface.DEFAULT;
            }
        } catch (RuntimeException e) {
            return Typeface.DEFAULT;
        }
    }

    private static Typeface asset(Context c, String file, int weight) {
        if (Build.VERSION.SDK_INT >= 26) {
            Typeface t = new Typeface.Builder(c.getAssets(), "fonts/" + file)
                    .setFontVariationSettings("'wght' " + weight).setWeight(weight).build();
            if (t != null) return t;
        }
        return Typeface.createFromAsset(c.getAssets(), "fonts/" + file);
    }
}
