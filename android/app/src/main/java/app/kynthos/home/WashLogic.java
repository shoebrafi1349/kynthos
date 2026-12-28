package app.kynthos.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Pure palette-choice logic for the TV colour wash (round 30, frame E).
 * Eight palettes with three exact colours each; picks the next palette at random,
 * never repeating the current palette twice in a row.
 */
final class WashLogic {
    static final class Palette {
        final String name;
        final int c1;
        final int c2;
        final int c3;

        Palette(String name, int c1, int c2, int c3) {
            this.name = name;
            this.c1 = c1;
            this.c2 = c2;
            this.c3 = c3;
        }

        int[] colors() {
            return new int[]{c1, c2, c3};
        }
    }

    static final List<String> PALETTE_NAMES = Collections.unmodifiableList(Arrays.asList(
            "ember", "neon", "aurora", "dusk", "ocean", "rose", "forest", "sunset"
    ));

    private static final Map<String, Palette> PALETTES = new HashMap<>();

    static {
        // Exact colours from round-30-tv-clean-homes.html
        PALETTES.put("ember", new Palette("ember", 0xFFF5A524, 0xFFE2263F, 0xFF7A3CFF));
        PALETTES.put("neon", new Palette("neon", 0xFF8A5CFF, 0xFF18D6C4, 0xFFFF4FA3));
        PALETTES.put("aurora", new Palette("aurora", 0xFF22D3A0, 0xFF2A7BFF, 0xFF8A5CFF));
        PALETTES.put("dusk", new Palette("dusk", 0xFFFF7A45, 0xFF7A3CFF, 0xFFFF3D71));
        PALETTES.put("ocean", new Palette("ocean", 0xFF1FB6FF, 0xFF2A5BD7, 0xFF18D6C4));
        PALETTES.put("rose", new Palette("rose", 0xFFFF5C8A, 0xFFC13CFF, 0xFFFFB347));
        PALETTES.put("forest", new Palette("forest", 0xFF3DDC84, 0xFF0E8F6A, 0xFFC9D83A));
        PALETTES.put("sunset", new Palette("sunset", 0xFFFF9D2E, 0xFFFF4D6D, 0xFF5B4BFF));
    }

    private WashLogic() {}

    static Palette palette(String name) {
        if (name == null) return PALETTES.get("ember");
        Palette p = PALETTES.get(name.toLowerCase());
        return p != null ? p : PALETTES.get("ember");
    }

    static boolean hasPalette(String name) {
        if (name == null) return false;
        return PALETTES.containsKey(name.toLowerCase());
    }

    static String displayName(String name) {
        if (name == null || name.isEmpty() || "random".equalsIgnoreCase(name)) return "Random";
        String lower = name.toLowerCase();
        if (!PALETTES.containsKey(lower)) return "Random";
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    /**
     * Picks the next palette at random from the other 7 palettes.
     * Never returns the current palette twice in a row.
     */
    static String nextPalette(String current, Random rng) {
        List<String> pool = new ArrayList<>(PALETTE_NAMES.size() - 1);
        for (String name : PALETTE_NAMES) {
            if (!name.equalsIgnoreCase(current)) {
                pool.add(name);
            }
        }
        if (pool.isEmpty()) return PALETTE_NAMES.get(0);
        return pool.get(rng.nextInt(pool.size()));
    }

    /** Blends two 32-bit ARGB colours using fraction t (0.0 to 1.0). Pure math, no Android Color. */
    static int blendColor(int from, int to, float t) {
        float f = Math.max(0f, Math.min(1f, t));
        int a = Math.round(((from >>> 24) & 0xFF) * (1f - f) + ((to >>> 24) & 0xFF) * f);
        int r = Math.round(((from >>> 16) & 0xFF) * (1f - f) + ((to >>> 16) & 0xFF) * f);
        int g = Math.round(((from >>> 8) & 0xFF) * (1f - f) + ((to >>> 8) & 0xFF) * f);
        int b = Math.round((from & 0xFF) * (1f - f) + (to & 0xFF) * f);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
