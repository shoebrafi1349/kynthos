package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;

import app.kynthos.home.KynthosPalettes.Palette;

/**
 * The phone's theme (round-3-phone.html, Settings): one of the eight icon
 * themes, E1 Neon crimson by default, or a custom accent on E1's surfaces.
 * This phone only; the app icon follows the E themes. Sets the KynthosUi and
 * KynthosViews tokens, so it must run before an activity builds its views.
 */
final class PhoneTheme {
    private static final String PREFS = "kynthos_phone";
    private static final String KEY_THEME = "theme";
    private static final String KEY_CUSTOM = "custom_accent";
    private static final String KEY_STYLE_V79 = "theme_style_v79";
    private static final String KEY_ACCENT_PALETTE = "accent_palette";
    static final String CUSTOM = "custom";

    /** Accents offered for a custom theme. */
    static final int[] CUSTOM_ACCENTS = {
            Color.parseColor("#FF7A00"), Color.parseColor("#00C2A8"), Color.parseColor("#FFD23F"), Color.parseColor("#7CFF6B"),
    };

    static final Palette[] PALETTES = KynthosPalettes.PALETTES;

    private static String applied;

    private PhoneTheme() {}

    static boolean isV79(Context c) {
        return prefs(c).getBoolean(KEY_STYLE_V79, true);
    }

    static void setV79(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(KEY_STYLE_V79, enabled).apply();
    }

    static Palette palette(Context c) {
        return KynthosPalettes.find(prefs(c).getString(KEY_ACCENT_PALETTE, "ice"));
    }

    static void choosePalette(Activity a, String key) {
        prefs(a).edit().putString(KEY_ACCENT_PALETTE, key).apply();
        KynthosLook.syncIcon(a);
        applied = null;
        ensure(a);
        a.recreate();
    }

    static String key(Context c) {
        return prefs(c).getString(KEY_THEME, "E1");
    }

    static int customAccent(Context c) {
        return prefs(c).getInt(KEY_CUSTOM, CUSTOM_ACCENTS[0]);
    }

    /** True while the Kynthos look (round 131) is on; the old look and the TV keep their own drawing. */
    static boolean look() {
        return v79Applied();
    }

    /** The colours in use (the first set while the old look is on). */
    static Palette current() {
        if (applied != null && applied.startsWith("tv:")) return KynthosPalettes.find(applied.substring(3));
        return KynthosPalettes.find(look() ? applied.substring(4) : null);
    }

    /** True while the round 79 tokens are the ones applied (the pages then paint a still, faint wash). */
    static boolean v79Applied() {
        return applied != null && applied.startsWith("v79:");
    }

    static boolean isS24() {
        return Build.MODEL != null && Build.MODEL.contains("S928");
    }

    static int slotOffset(int slotIndex, int slotWidth) {
        return KynthosPalettes.slotOffset(slotIndex, slotWidth);
    }

    /** Applies the saved theme once per process, or again after it changed. */
    static void ensure(Context c) {
        boolean v79 = isV79(c);
        if (KynthosTv.isTv(c)) {
            // The TV has its own theme setting; the screens it shares with the phone take their colours from it.
            Palette pal = KynthosLook.load(c).theme().palette;
            String want = "tv:" + pal.key;
            if (want.equals(applied)) return;
            applied = want;
            applyPair(pal);
        } else if (v79) {
            Palette pal = palette(c);
            String want = "v79:" + pal.key;
            if (want.equals(applied)) return;
            applied = want;
            applyPair(pal);
        } else {
            String key = key(c);
            String want = "legacy:" + (CUSTOM.equals(key) ? CUSTOM + customAccent(c) : key);
            if (want.equals(applied)) return;
            applied = want;
            KynthosLook.Theme t = KynthosLook.oldTheme(CUSTOM.equals(key) ? "E1" : key);
            int accent = CUSTOM.equals(key) ? customAccent(c) : t.accent;
            int deep = CUSTOM.equals(key) ? mix(accent, Color.BLACK, 0.2f) : t.accentDeep;
            apply(t.page, t.surface, KynthosBlocks.OLD_LINE, accent, deep);
            KynthosUi.ON_ACCENT = Color.WHITE;
            KynthosUi.DAY = accent;
            KynthosUi.DAY_INK = Color.WHITE;
            KynthosUi.CONTROL = Color.argb(31, 255, 255, 255);
            KynthosBlocks.GLASS = KynthosBlocks.OLD_GLASS;
            KynthosBlocks.LINE = KynthosBlocks.OLD_LINE;
            KynthosBlocks.SHEET = KynthosBlocks.OLD_SHEET;
            KynthosUi.TEXT = Color.parseColor("#F3F1F6");
            KynthosUi.MUTED = Color.parseColor("#A29EAE");
            KynthosUi.RADIUS_OUTER = 14;
            KynthosUi.RADIUS_INNER = 10;
        }
    }

    /** Every shared colour token from one pair. */
    private static void applyPair(Palette pal) {
        apply(pal.page, pal.card, Color.argb(20, 255, 255, 255), pal.accent, pal.accentDeep);
        KynthosUi.SURFACE_2 = pal.sheet;
        KynthosUi.ACCENT_DIM = (pal.accentDeep & 0x00FFFFFF) | (77 << 24);
        KynthosUi.SHINE = pal.accent;
        KynthosUi.ON_ACCENT = pal.onAccent;
        KynthosUi.DAY = pal.day[1];
        KynthosUi.DAY_INK = pal.dayInk;
        KynthosUi.CONTROL = Color.argb(23, 255, 255, 255);
        KynthosUi.TEXT = Color.parseColor("#F4F4F7");
        KynthosUi.MUTED = Color.parseColor("#B3B2C0");
        KynthosUi.RADIUS_OUTER = 18;
        KynthosUi.RADIUS_INNER = 14;
        KynthosBlocks.GLASS = pal.card;
        KynthosBlocks.LINE = Color.argb(20, 255, 255, 255);
        KynthosBlocks.SHEET = pal.sheet;
    }

    /** Saves an old-look theme for this phone and redraws the screen. */
    static void choose(Activity a, String key, int customAccent) {
        SharedPreferences.Editor e = prefs(a).edit().putString(KEY_THEME, key);
        if (CUSTOM.equals(key)) e.putInt(KEY_CUSTOM, customAccent);
        e.apply();
        ensure(a);
        a.recreate();
    }

    private static void apply(int page, int surface, int border, int accent, int deep) {
        KynthosUi.PAGE = page;
        KynthosUi.SURFACE = surface;
        KynthosUi.SURFACE_2 = mix(surface, Color.WHITE, 0.035f);
        KynthosUi.BORDER = border;
        KynthosUi.ACCENT = accent;
        KynthosUi.ACCENT_DEEP = deep;
        KynthosUi.ACCENT_DIM = (deep & 0x00FFFFFF) | (41 << 24);
        KynthosUi.SHINE = mix(accent, Color.WHITE, 0.3f);
        KynthosUi.HERO_FROM = mix(mix(surface, Color.WHITE, 0.03f), deep, 0.06f);
        KynthosUi.HERO_TO = mix(surface, page, 0.4f);
        KynthosUi.HERO_BORDER = mix(KynthosUi.BORDER, deep, 0.15f);
        KynthosViews.BG = page;
        KynthosViews.SURFACE = surface;
        KynthosViews.BORDER = KynthosUi.BORDER;
        KynthosViews.ACCENT = accent;
    }

    private static void apply(int page, int surface, int accent, int deep) {
        apply(page, surface, KynthosBlocks.LINE, accent, deep);
    }

    /** a moved toward b by t (0 to 1), channel by channel. */
    static int mix(int a, int b, float t) {
        return Color.argb(
                Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t),
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
