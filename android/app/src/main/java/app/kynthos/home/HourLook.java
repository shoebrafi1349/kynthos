package app.kynthos.home;

/**
 * The Family home's time of day (round 53): the greeting and the lamp's three colours, plus how bright the
 * lamp is. Late night is dimmed. Colours are 0xRRGGBB, as in the approved page's MOOD table.
 */
final class HourLook {
    enum Part { MORNING, AFTERNOON, EVENING, LATE_NIGHT }

    final Part part;
    final String greeting;
    /** Top-right glow, bottom-right glow, bottom-left glow (the page's --a, --b, --c). */
    final int a;
    final int b;
    final int c;
    final float dim;

    private HourLook(Part part, String greeting, int a, int b, int c, float dim) {
        this.part = part;
        this.greeting = greeting;
        this.a = a;
        this.b = b;
        this.c = c;
        this.dim = dim;
    }

    /** The lamp's three colours from the TV's own pair (round 132): day colours by day, both at dusk, night late. */
    int[] lamp(KynthosPalettes.Palette p) {
        switch (part) {
            case MORNING: return new int[]{p.day[2], p.day[1], p.night[3]};
            case AFTERNOON: return new int[]{p.night[2], p.day[2], p.night[3]};
            case EVENING: return new int[]{p.day[2], p.night[2], p.night[3]};
            default: return new int[]{p.night[2], p.night[3], p.night[3]};
        }
    }

    /** Morning 5 to 11, afternoon 12 to 16, evening 17 to 22, late night 23 to 4. */
    static Part partOf(int hour) {
        int h = ((hour % 24) + 24) % 24;
        if (h >= 5 && h < 12) return Part.MORNING;
        if (h >= 12 && h < 17) return Part.AFTERNOON;
        if (h >= 17 && h < 23) return Part.EVENING;
        return Part.LATE_NIGHT;
    }

    static HourLook at(int hour) {
        switch (partOf(hour)) {
            case MORNING:
                return new HourLook(Part.MORNING, "Good morning", 0xFF8A6B, 0xFFD1A3, 0x5A468C, 1f);
            case AFTERNOON:
                return new HourLook(Part.AFTERNOON, "Good afternoon", 0x78AAFF, 0x5ADCC8, 0x3C5AAA, 1f);
            case EVENING:
                return new HourLook(Part.EVENING, "Good evening", 0xF5A524, 0xE2263F, 0x7A3CFF, 1f);
            default:
                return new HourLook(Part.LATE_NIGHT, "Still up?", 0x6056D2, 0x32468C, 0x181846, 0.62f);
        }
    }
}
