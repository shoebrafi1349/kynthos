package app.kynthos.home;

import com.google.gson.Gson;

/**
 * A game's look on the Games home, as the PC computed it (GET /art/look): an accent colour and an extra
 * scrim. The TV does no colour work: the accent is only the focus glow (logo halo, first pill, shelf glow),
 * the scrim is only extra darkening over the hero so white text keeps 4.5 to 1 contrast.
 */
final class HeroLook {
    /** The PC never asks for more than this much extra darkening. */
    static final float MAX_SCRIM = 0.6f;

    /** Nothing known yet (or the PC could not say): the brand accent, no extra scrim. */
    static final HeroLook NONE = new HeroLook(null, 0f);

    /** "#rrggbb" or null. */
    final String accentHex;
    /** Extra black over the hero, 0 to {@link #MAX_SCRIM}. */
    final float scrim;

    HeroLook(String accentHex, float scrim) {
        this.accentHex = accentHex;
        this.scrim = clampScrim(scrim);
    }

    private static final class Dto {
        String accent;
        Double scrim;
    }

    /** The PC's answer, or NONE when it cannot be read. */
    static HeroLook parse(String json) {
        if (json == null || json.isEmpty()) return NONE;
        try {
            Dto d = new Gson().fromJson(json, Dto.class);
            if (d == null) return NONE;
            String hex = isHex(d.accent) ? d.accent : null;
            return new HeroLook(hex, d.scrim == null ? 0f : d.scrim.floatValue());
        } catch (RuntimeException e) {
            return NONE;
        }
    }

    /** True for exactly "#" and six hex digits. */
    static boolean isHex(String s) {
        if (s == null || s.length() != 7 || s.charAt(0) != '#') return false;
        for (int i = 1; i < 7; i++) {
            if (Character.digit(s.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    /** The accent as an opaque ARGB colour, or {@code fallback} when there is none. */
    int accent(int fallback) {
        if (!isHex(accentHex)) return fallback;
        return 0xFF000000 | (int) Long.parseLong(accentHex.substring(1), 16);
    }

    static float clampScrim(float s) {
        if (Float.isNaN(s) || s < 0f) return 0f;
        return Math.min(s, MAX_SCRIM);
    }

    /** The extra scrim as an alpha byte (0 to 255) for a black overlay. */
    int scrimAlpha() {
        return Math.round(scrim * 255f);
    }

    /** Two stacked black layers of alpha a and b as one: 1 - (1 - a)(1 - b). */
    static float stack(float a, float b) {
        float x = Math.max(0f, Math.min(1f, a));
        float y = Math.max(0f, Math.min(1f, b));
        return 1f - (1f - x) * (1f - y);
    }

    /** A colour with its alpha replaced by {@code a} (0 to 1). */
    static int withAlpha(int argb, float a) {
        int alpha = Math.round(Math.max(0f, Math.min(1f, a)) * 255f);
        return (argb & 0x00FFFFFF) | (alpha << 24);
    }
}
