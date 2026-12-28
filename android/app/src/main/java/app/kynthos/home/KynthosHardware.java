package app.kynthos.home;

import com.google.gson.annotations.SerializedName;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The PC's hardware answer (docs/pc-hardware-api.md, GET /pc/hardware): temperatures, lights and the power
 * plan. Every field the PC cannot read arrives as null, so every reader here treats null as "not shown". Plain Java
 * plus Gson, so the rules below are unit tested.
 */
final class KynthosHardware {
    private KynthosHardware() {}

    static final String OWNER_KYNTHOS = "kynthos";
    static final String OWNER_VENDOR = "vendor";
    static final String EFFECT_STILL = "still";
    static final String EFFECT_BREATHE = "breathe";
    static final String EFFECT_RAINBOW = "rainbow";
    static final String PLAN_QUIET = "quiet";
    static final String PLAN_BALANCED = "balanced";
    static final String PLAN_PERFORMANCE = "performance";
    /** How long Shut down and Restart must be held (the prototype's 1.2 s). */
    static final long HOLD_MS = 1200;

    static final class Cpu {
        String name;
        Double celsius;
        Integer load_percent;
    }

    static final class Gpu {
        String name;
        Double celsius;
        Integer load_percent;
        Integer mem_used_mb;
        Integer mem_total_mb;
    }

    static final class Lights {
        boolean available;
        /** "kynthos", "vendor" or "none". */
        String owner;
        boolean on;
        String color;
        String effect;
        int brightness;
        boolean match_game;
        boolean off_at_night;
        // Round 97 fields (PC build 33f67b6 and later). Boxed so an older PC that lacks them reads as null.
        String effect_id;
        Integer hue;
        Integer saturation;
        Integer value;
        Integer speed;
        Integer wave_style;
        String night_from;
        String night_to;
        Boolean off_while_asleep;
        List<Part> parts;
        List<Effect> effects;
    }

    /** One group of lights the PC can switch on its own: kind is "gpu" or "board". */
    static final class Part {
        String id;
        String name;
        String kind;
        boolean enabled;
        boolean present;
    }

    /** One effect the lights can run (the same list on every PC). */
    static final class Effect {
        String id;
        String name;
        /** Ids of the parts whose hardware runs it; any other part shows its fallback. */
        List<String> parts;
        /** Part id to the effect id that part shows instead. */
        java.util.Map<String, String> fallbacks;
        boolean uses_colour;
        boolean has_speed;
        /** More than 0 means wave_style 1..styles picks a pattern. */
        int styles;
    }

    static final class Power {
        String plan;
        List<String> plans;
        boolean stay_awake_streaming;
    }

    /** The whole answer. */
    static final class Hardware {
        Cpu cpu;
        Gpu gpu;
        Lights lights;
        Power power;
        @SerializedName("is_laptop")
        boolean is_laptop;
    }

    // ---- Rules ----

    /** True when there is any temperature to show. */
    static boolean hasTemps(Hardware h) {
        return h != null && ((h.cpu != null && h.cpu.celsius != null) || (h.gpu != null && h.gpu.celsius != null));
    }

    /** "CPU 44° · GPU 51°", leaving out what the PC could not read; "" when it read neither. */
    static String tempsLine(Hardware h) {
        if (h == null) return "";
        StringBuilder sb = new StringBuilder();
        if (h.cpu != null && h.cpu.celsius != null) sb.append("CPU ").append(Math.round(h.cpu.celsius)).append("°");
        if (h.gpu != null && h.gpu.celsius != null) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("GPU ").append(Math.round(h.gpu.celsius)).append("°");
        }
        return sb.toString();
    }

    /** The small line under "Temperatures" on Home. */
    static String tempsRowSmall(Hardware h) {
        String t = tempsLine(h).replace(" · ", ", ");
        return t.isEmpty() ? "needs the PC on" : t;
    }

    /** The right-hand value of the "Temperatures" row: CPU temperature, or "-" when unreadable. */
    static String cpuTempValue(Hardware h) {
        return h != null && h.cpu != null && h.cpu.celsius != null ? Math.round(h.cpu.celsius) + "°" : "-";
    }

    /** True when a Lights row or button is worth showing at all (a PC with nothing to control hides it). */
    static boolean lightsVisible(Hardware h) {
        return h != null && h.lights != null && h.lights.available;
    }

    /** True when Kynthos does not run the lights yet: the one-time setup comes first. */
    static boolean lightsNeedSetup(Hardware h) {
        return lightsVisible(h) && !OWNER_KYNTHOS.equals(h.lights.owner);
    }

    /** What the bulb button does. */
    enum BulbAction { HIDDEN, SETUP, TOGGLE }

    static BulbAction bulbAction(Hardware h) {
        if (!lightsVisible(h)) return BulbAction.HIDDEN;
        return lightsNeedSetup(h) ? BulbAction.SETUP : BulbAction.TOGGLE;
    }

    /** The light colour as an Android colour (the bulb and the dot), or 0xFF7DD3FC (ice) when none is known. */
    static int colorOf(String hex) {
        if (hex != null && hex.matches("#[0-9a-fA-F]{6}")) return 0xFF000000 | Integer.parseInt(hex.substring(1), 16);
        return 0xFF7DD3FC;
    }

    /** "one-time setup first" / "match the game" / the effect: the small line under the Lights row. */
    static String lightsRowSmall(Hardware h) {
        if (!lightsVisible(h)) return "nothing Kynthos can control on this PC";
        if (lightsNeedSetup(h)) return "one-time setup first";
        if (!h.lights.on) return "off";
        if (h.lights.match_game) return "match the game";
        return effectLabel(h.lights.effect).toLowerCase(Locale.US);
    }

    static String effectLabel(String effect) {
        if (effect == null) return "Still";
        switch (effect.toLowerCase(Locale.US)) {
            case EFFECT_BREATHE: return "Breathe";
            case EFFECT_RAINBOW: return "Rainbow";
            default: return "Still";
        }
    }

    /** The vitals chip for Lights: "Lights", "Lights off" or "Lights: set up"; null when hidden. */
    static String lightsChip(Hardware h) {
        switch (bulbAction(h)) {
            case HIDDEN: return null;
            case SETUP: return "Lights: set up";
            default: return h.lights.on ? "Lights" : "Lights off";
        }
    }

    static String planLabel(String plan) {
        if (plan == null) return "";
        switch (plan.toLowerCase(Locale.US)) {
            case PLAN_QUIET: return "Quiet";
            case PLAN_PERFORMANCE: return "Performance";
            default: return "Balanced";
        }
    }

    /** The plans the power sheet offers: the PC's own list, else the three known ones; empty when it has no plan. */
    static List<String> planIds(Hardware h) {
        if (h == null || h.power == null || h.power.plan == null) return java.util.Collections.emptyList();
        if (h.power.plans != null && !h.power.plans.isEmpty()) return h.power.plans;
        return Arrays.asList(PLAN_QUIET, PLAN_BALANCED, PLAN_PERFORMANCE);
    }

    /** True when the finger has been down long enough for a held press. */
    static boolean holdDone(long downAtMs, long nowMs) {
        return nowMs - downAtMs >= HOLD_MS;
    }

    /** Clamps a brightness to the slider's range (10 to 100). */
    static int clampBrightness(int v) {
        return Math.max(10, Math.min(100, v));
    }

    /** The light colours the page offers. */
    static final String[] SWATCHES = {"#7dd3fc", "#818cf8", "#4cd6a0", "#fbbf24", "#fb7185", "#e0463c", "#f4f4f7", "#c084fc"};
}
