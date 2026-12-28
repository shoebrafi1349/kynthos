package app.kynthos.home;

/**
 * The phone's colour sets (rounds 122 and 131): every set is two opposite colours, "day" for what you press and "night"
 * for what is chosen, each in four steps (pale, mid, strong, dark), on a dark ground of its own. The keys are the names
 * of the accents of round 79, so a phone keeps the set that matches the accent it had.
 * Pure Java, so plain JVM tests can read it.
 */
final class KynthosPalettes {
    private KynthosPalettes() {}

    static final class Palette {
        final String key;
        final String name;
        /** Pale, mid, strong, dark. */
        final int[] day;
        final int[] night;
        /** What is chosen or lit: the mid night colour. */
        final int accent;
        /** Switches, bars and the mountain's edge: the strong night colour. */
        final int accentDeep;
        /** Words on {@link #accent}. */
        final int onAccent;
        /** Words on a day coloured button. */
        final int dayInk;
        /** The ground: behind everything, a card, a sheet. */
        final int page;
        final int card;
        final int sheet;

        Palette(String key, String name, int[] day, int[] night, int ground, int lift) {
            this.key = key;
            this.name = name;
            this.day = day;
            this.night = night;
            accent = night[1];
            accentDeep = night[2];
            onAccent = night[3];
            dayInk = blend(day[3], 0xFF000000, 0.45f);
            page = blend(ground, 0xFF000000, 0.35f);
            card = blend(ground, lift, 0.55f);
            sheet = blend(lift, 0xFFFFFFFF, 0.045f);
        }
    }

    static final Palette[] PALETTES = {
            new Palette("ice", "Gold and ice", new int[]{0xFFFFF4D6, 0xFFFFC46B, 0xFFF0803C, 0xFF5A2418},
                    new int[]{0xFFF1F9FF, 0xFFA9DCFF, 0xFF5F8CF0, 0xFF182860}, 0xFF04050D, 0xFF141A3C),
            new Palette("violet", "Sunflower and violet", new int[]{0xFFFFFBE0, 0xFFFFE06A, 0xFFF2AE1E, 0xFF5A3A06},
                    new int[]{0xFFF5EFFF, 0xFFCDB5FF, 0xFF8A5CF0, 0xFF321765}, 0xFF08040F, 0xFF23124A),
            new Palette("mint", "Mint and berry", new int[]{0xFFEFFFF7, 0xFFA4F0CB, 0xFF2FB98A, 0xFF0B4A3A},
                    new int[]{0xFFFFF0F3, 0xFFFFAFC0, 0xFFD8436B, 0xFF541029}, 0xFF0C0306, 0xFF380D20),
            new Palette("ember", "Sky and ember", new int[]{0xFFEFFAFF, 0xFFA5DCFF, 0xFF3F94EA, 0xFF123A68},
                    new int[]{0xFFFFF3E6, 0xFFFFC48C, 0xFFE5702C, 0xFF56200F}, 0xFF0C0503, 0xFF37170D),
            new Palette("rose", "Rose and fern", new int[]{0xFFFFF0F5, 0xFFFFB3CB, 0xFFEE5F93, 0xFF5C1533},
                    new int[]{0xFFEFFFF2, 0xFFA9E8B5, 0xFF34A566, 0xFF0D4330}, 0xFF030B07, 0xFF0B2B20),
            new Palette("gold", "Lime and plum", new int[]{0xFFF9FFE2, 0xFFD6EF7C, 0xFF94BF2C, 0xFF33450C},
                    new int[]{0xFFFFF0FB, 0xFFF0B2DE, 0xFFC04A9F, 0xFF4A1245}, 0xFF0B030A, 0xFF320F30),
            new Palette("crimson", "Crimson and frost", new int[]{0xFFFFF0EF, 0xFFFF9F9F, 0xFFE2384F, 0xFF560F1E},
                    new int[]{0xFFECFDFF, 0xFF9FE9F7, 0xFF27A5C9, 0xFF0B3D55}, 0xFF020A0F, 0xFF0A2838),
            new Palette("mono", "Coral and lagoon", new int[]{0xFFFFF0EA, 0xFFFFAB92, 0xFFF2604A, 0xFF5C1A16},
                    new int[]{0xFFE8FFFB, 0xFF93E8DC, 0xFF1FA79C, 0xFF0A3F45}, 0xFF020A0C, 0xFF0A2A30),
    };

    static Palette find(String key) {
        if (key != null) {
            for (Palette p : PALETTES) {
                if (p.key.equals(key)) {
                    return p;
                }
            }
        }
        return PALETTES[0];
    }

    /** The launcher entry for this device: the phone's follows its colours, the TV always shows the first. */
    static String iconKey(boolean tv, String accentKey) {
        if (tv) return "E1";
        for (int i = 0; i < PALETTES.length; i++) {
            if (PALETTES[i].key.equals(accentKey)) return "E" + (i + 1);
        }
        return "E1";
    }

    static int slotOffset(int slotIndex, int slotWidth) {
        return slotIndex * slotWidth;
    }

    /** a moved toward b by t (0 to 1), solid. */
    static int blend(int a, int b, float t) {
        int out = 0xFF;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int x = (a >> shift) & 0xFF;
            int y = (b >> shift) & 0xFF;
            out = (out << 8) | Math.round(x + (y - x) * t);
        }
        return out;
    }
}
