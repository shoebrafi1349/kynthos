package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/**
 * The TV's look (round-3-launcher.html screen 5): wallpaper source with
 * blur, brightness and dim; the theme (E1 to E8, kynthos-icon-options-8.html);
 * clock font; card corners; focus ring. Kept on this device only: themes do
 * not sync between the PC, phone and TV.
 */
final class KynthosLook {
    private static final String PREFS = "kynthos_look";

    /** A theme: its key and name, and the TV colours taken from its icon. */
    static final class Theme {
        final String key;
        final String name;
        final int page;
        final int surface;
        final int accent;
        final int accentDeep;
        final KynthosPalettes.Palette palette;

        Theme(String key, String name, String page, String surface, String accent, String accentDeep) {
            this.key = key;
            this.name = name;
            this.page = Color.parseColor(page);
            this.surface = Color.parseColor(surface);
            this.accent = Color.parseColor(accent);
            this.accentDeep = Color.parseColor(accentDeep);
            this.palette = KynthosPalettes.PALETTES[0];
        }

        Theme(String key, KynthosPalettes.Palette p) {
            this.key = key;
            name = p.name;
            page = p.page;
            surface = p.card;
            accent = p.accent;
            accentDeep = p.accentDeep;
            palette = p;
        }
    }

    /** The eight colour pairs (round 131), under the keys the TV has always saved. */
    static final Theme[] THEMES = new Theme[KynthosPalettes.PALETTES.length];

    static {
        for (int i = 0; i < THEMES.length; i++) THEMES[i] = new Theme("E" + (i + 1), KynthosPalettes.PALETTES[i]);
    }

    /** The themes before round 131: only the phone's "old look" still uses them. */
    static final Theme[] OLD_THEMES = {
            new Theme("E1", "Neon crimson", "#070609", "#131116", "#FF2D55", "#D11A35"),
            new Theme("E2", "Neon violet", "#050507", "#17161E", "#B026FF", "#7A1BD6"),
            new Theme("E3", "Red sun, violet eye", "#050507", "#18151C", "#B026FF", "#A00A20"),
            new Theme("E4", "Violet sun, red eye", "#050507", "#17161E", "#FF2D55", "#60519B"),
            new Theme("E5", "Magenta", "#060307", "#1A0C1A", "#FF4FD8", "#B0127F"),
            new Theme("E6", "Ultraviolet", "#050507", "#14131E", "#52E8FF", "#60519B"),
            new Theme("E7", "Infrared", "#050505", "#1E0507", "#FF2D55", "#B0081E"),
            new Theme("E8", "Synthwave", "#050507", "#16101E", "#52E8FF", "#7A1BD6"),
    };

    static final String[] WALLPAPERS = {"game", "picture", "slideshow"};
    static final String[] WALLPAPER_NAMES = {"Selected game", "My picture", "Slideshow"};
    static final String[] CLOCK_FONTS = {"bai", "script", "pixel"};
    static final String[] CLOCK_FONT_NAMES = {"Bai Jamjuree", "Script", "Pixel"};
    static final String[] CORNERS = {"sharp", "rounded", "pill"};
    static final String[] CORNER_NAMES = {"Sharp", "Rounded", "Pill"};
    static final String[] RINGS = {"double", "glow", "grow"};
    static final String[] RING_NAMES = {"Double border", "Colour", "Grow only"};
    /** How big the clock is, against the mock-up's (1.2x to 1.4x). */
    static final String[] CLOCK_SIZES = {"1", "1.2", "1.3", "1.4"};
    static final String[] CLOCK_SIZE_NAMES = {"Normal", "1.2×", "1.3×", "1.4×"};

    String wallpaper = "game";
    /** 0 to 100; off by default, as the mock-up shows the art sharp. */
    int blur = 0;
    int brightness = 70;
    int dim = 55;
    String theme = "E1";
    String clockFont = "bai";
    String corners = "rounded";
    String ring = "double";
    String clockSize = "1.3";
    /** Comfort (round-14 screen 7): move and dim the still parts of the home screen. */
    boolean protectScreen = true;
    /** Comfort: fades instead of zooms. Also on when the TV's animation scale is 0 (KynthosComfort.reduceMotion). */
    boolean reduceMotion = false;
    /** Comfort: edges kept clear of an overscanned TV. */
    /**
     * Stored under a new name since 2026-11-13: TVs that saved "safe_margins" = true when it defaulted to on kept
     * the inset after the default became off (the home looked pushed in). The old value is ignored on purpose.
     */
    static final String SAFE_MARGINS_KEY = "safe_margins_v2";
    boolean safeMargins = false;
    /** Comfort: soft sounds when moving; off by default. */
    boolean navSounds = false;
    /** Clock: 24 hour instead of the default 12 hour with AM/PM . Not the TV's own setting. */
    boolean clock24 = false;

    private final Context c;

    private KynthosLook(Context c) {
        this.c = c.getApplicationContext();
    }

    static KynthosLook load(Context c) {
        KynthosLook l = new KynthosLook(c);
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        l.wallpaper = p.getString("wallpaper", l.wallpaper);
        l.blur = p.getInt("blur", l.blur);
        l.brightness = p.getInt("brightness", l.brightness);
        l.dim = p.getInt("dim", l.dim);
        l.theme = p.getString("theme", l.theme);
        l.clockFont = p.getString("clock_font", l.clockFont);
        l.corners = p.getString("corners", l.corners);
        l.ring = p.getString("ring", l.ring);
        l.clockSize = p.getString("clock_size", l.clockSize);
        l.protectScreen = p.getBoolean("protect_screen", l.protectScreen);
        l.reduceMotion = p.getBoolean("reduce_motion", l.reduceMotion);
        l.safeMargins = p.getBoolean(SAFE_MARGINS_KEY, l.safeMargins);
        l.navSounds = p.getBoolean("nav_sounds", l.navSounds);
        l.clock24 = p.getBoolean("clock_24", l.clock24);
        return l;
    }

    void save() {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("wallpaper", wallpaper)
                .putInt("blur", blur)
                .putInt("brightness", brightness)
                .putInt("dim", dim)
                .putString("theme", theme)
                .putString("clock_font", clockFont)
                .putString("corners", corners)
                .putString("ring", ring)
                .putString("clock_size", clockSize)
                .putBoolean("protect_screen", protectScreen)
                .putBoolean("reduce_motion", reduceMotion)
                .putBoolean(SAFE_MARGINS_KEY, safeMargins)
                .putBoolean("nav_sounds", navSounds)
                .putBoolean("clock_24", clock24)
                .apply();
    }

    /** Takes every value from {@code o} (a fresh load), so a screen holding this object follows a change made elsewhere. */
    void copyFrom(KynthosLook o) {
        wallpaper = o.wallpaper;
        blur = o.blur;
        brightness = o.brightness;
        dim = o.dim;
        theme = o.theme;
        clockFont = o.clockFont;
        corners = o.corners;
        ring = o.ring;
        clockSize = o.clockSize;
        protectScreen = o.protectScreen;
        reduceMotion = o.reduceMotion;
        safeMargins = o.safeMargins;
        navSounds = o.navSounds;
        clock24 = o.clock24;
    }

    float clockScale() {
        try {
            return Float.parseFloat(clockSize);
        } catch (NumberFormatException e) {
            return 1f;
        }
    }

    Theme theme() {
        return theme(theme);
    }

    /** A theme by key (E1-E8); E1 for anything else. */
    static Theme theme(String key) {
        for (Theme t : THEMES) if (t.key.equals(key)) return t;
        return THEMES[0];
    }

    static Theme oldTheme(String key) {
        for (Theme t : OLD_THEMES) if (t.key.equals(key)) return t;
        return OLD_THEMES[0];
    }

    /** The icon designs of round 131: the controller first, then the three others. */
    static final String[] ICON_DESIGNS = {"pad", "blocks", "valley", "world"};
    private static final String[] ICON_SUFFIX = {"", "Blocks", "Valley", "World"};
    private static final String ICON_PREFS = "kynthos_phone";

    static String iconDesign(Context c) {
        return c.getSharedPreferences(ICON_PREFS, Context.MODE_PRIVATE).getString("icon_design", "pad");
    }

    /** The icon's own colour set; empty while it follows the app's colours. */
    static String iconColour(Context c) {
        return c.getSharedPreferences(ICON_PREFS, Context.MODE_PRIVATE).getString("icon_colour", "");
    }

    static void chooseIcon(Context c, String design, String colourKey) {
        c.getSharedPreferences(ICON_PREFS, Context.MODE_PRIVATE).edit()
                .putString("icon_design", design).putString("icon_colour", colourKey).apply();
        syncIcon(c);
    }

    /** The picture of an icon: a design in the colours of theme {@code themeKey} (E1 to E8). */
    static int iconPicture(Context c, String themeKey, String design) {
        String base = "ic_kynthos_" + themeKey.toLowerCase(java.util.Locale.US);
        String suffix = "pad".equals(design) ? "" : "_" + design;
        int id = c.getResources().getIdentifier(base + suffix, "mipmap", c.getPackageName());
        return id != 0 ? id : app.kynthos.stream.R.mipmap.ic_kynthos_e1;
    }

    /** The TV's own icon as chosen in Settings, wherever Kynthos draws itself. */
    static int tvIcon(Context c) {
        String own = iconColour(c);
        return iconPicture(c, own.isEmpty() ? load(c).theme().key : KynthosPalettes.iconKey(false, own), iconDesign(c));
    }

    /** The launcher entry to switch on. A TV always keeps the first one: its home screen setting points at it. */
    static String iconAlias(boolean tv, String colourKey, String design, String pickedColourKey) {
        String colour = pickedColourKey == null || pickedColourKey.isEmpty() ? colourKey : pickedColourKey;
        return "Icon" + KynthosPalettes.iconKey(tv, colour) + (tv ? "" : ICON_SUFFIX[indexOf(ICON_DESIGNS, design)]);
    }

    /** Puts the right app icon on, on a phone only while no Kynthos screen shows ({@link AppVisible} calls it then). */
    static void syncIcon(Context c) {
        // Android closes an app whose icon entry is switched off while it is open, so a phone waits until it is left.
        if (!KynthosTv.isTv(c) && AppVisible.now()) return;
        applyIcon(c, iconAlias(KynthosTv.isTv(c), PhoneTheme.palette(c).key, iconDesign(c), iconColour(c)));
    }

    /**
     * Each colour and design has its own launcher entry (activity-alias IconE1 to IconE8World); only the chosen one
     * is on. It goes on before the others go off, so the app is never without an entry.
     */
    private static void applyIcon(Context c, String chosen) {
        switchAlias(c, chosen, true);
        for (Theme t : THEMES) {
            for (String suffix : ICON_SUFFIX) {
                String alias = "Icon" + t.key + suffix;
                if (!alias.equals(chosen)) switchAlias(c, alias, false);
            }
        }
    }

    private static void switchAlias(Context c, String alias, boolean on) {
        android.content.pm.PackageManager pm = c.getPackageManager();
        android.content.ComponentName name = new android.content.ComponentName(c, "app.kynthos.home." + alias);
        int now = pm.getComponentEnabledSetting(name);
        // An entry nobody has switched yet is as the manifest says: only the first one is on.
        boolean isOn = now == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                ? "IconE1".equals(alias) : now == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        if (isOn == on) return;
        pm.setComponentEnabledSetting(name, on ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, android.content.pm.PackageManager.DONT_KILL_APP);
    }

    /** The card corner radius, in percent of the screen's width. */
    float cornerCq() {
        switch (corners) {
            case "sharp": return 0.15f;
            case "pill": return 2.4f;
            default: return 0.9f;
        }
    }

    /** The value after {@code options[current]} moved by delta, kept in range. */
    static String step(String[] options, String current, int delta) {
        int i = indexOf(options, current) + delta;
        return options[Math.max(0, Math.min(options.length - 1, i))];
    }

    static int indexOf(String[] options, String value) {
        for (int i = 0; i < options.length; i++) if (options[i].equals(value)) return i;
        return 0;
    }

    static int clamp(int v) {
        return Math.max(0, Math.min(100, v));
    }
}
