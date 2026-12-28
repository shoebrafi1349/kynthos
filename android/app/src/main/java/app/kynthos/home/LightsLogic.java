package app.kynthos.home;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The pure rules of the round 97 Lights page (colour maths, effect and part wording, night window, request bodies).
 * No Android classes, so all of it is unit tested.
 */
final class LightsLogic {
    private LightsLogic() {}

    private static final int DAY = 1440;
    private static final String DOT = " · ";

    // ---------------------------------------------------------------- colour

    /** hue 0..359 (wraps), saturation and value 0..100 (clamped) as "#rrggbb". */
    static String hsvToHex(int hue, int sat, int val) {
        float h = ((hue % 360) + 360) % 360;
        float s = clamp(sat, 0, 100) / 100f;
        float v = clamp(val, 0, 100) / 100f;
        int[] rgb = new int[3];
        float[] offsets = {5f, 3f, 1f};
        for (int i = 0; i < 3; i++) {
            float k = (offsets[i] + h / 60f) % 6f;
            float f = v - v * s * Math.max(0f, Math.min(Math.min(k, 4f - k), 1f));
            rgb[i] = Math.round(f * 255f);
        }
        return String.format(Locale.US, "#%02x%02x%02x", rgb[0], rgb[1], rgb[2]);
    }

    /** {hue 0..359, saturation 0..100, value 0..100} of "#rrggbb" (with or without #); null when it is not a colour. */
    static int[] hexToHsv(String hex) {
        if (hex == null) return null;
        String t = hex.trim();
        if (t.startsWith("#")) t = t.substring(1);
        if (!t.matches("[0-9a-fA-F]{6}")) return null;
        int n = Integer.parseInt(t, 16);
        float r = ((n >> 16) & 255) / 255f;
        float g = ((n >> 8) & 255) / 255f;
        float b = (n & 255) / 255f;
        float mx = Math.max(r, Math.max(g, b));
        float mn = Math.min(r, Math.min(g, b));
        float d = mx - mn;
        float h = 0f;
        if (d > 0f) {
            if (mx == r) h = ((g - b) / d) % 6f;
            else if (mx == g) h = (b - r) / d + 2f;
            else h = (r - g) / d + 4f;
            h *= 60f;
            if (h < 0f) h += 360f;
        }
        int hue = Math.round(h) % 360;
        return new int[] {hue, Math.round(mx == 0f ? 0f : d / mx * 100f), Math.round(mx * 100f)};
    }

    /** "light blue", "soft pink", "white": a name for the colour, for the small line beside "Colour". */
    static String colourName(int hue, int sat) {
        if (sat < 12) return "white";
        int h = ((hue % 360) + 360) % 360;
        int[] limits = {15, 40, 65, 160, 190, 215, 250, 285, 330, 361};
        String[] names = {"red", "orange", "yellow", "green", "teal", "light blue", "blue", "purple", "pink", "red"};
        String name = "red";
        for (int i = 0; i < limits.length; i++) {
            if (h < limits[i]) {
                name = names[i];
                break;
            }
        }
        return sat < 45 ? "soft " + name : name;
    }

    /** The colour the PC reported as {h, s, v}: its HSV numbers, else the hex, else the ice blue default. */
    static int[] hsvOf(KynthosHardware.Lights l) {
        if (l != null && l.hue != null && l.saturation != null && l.value != null) {
            return new int[] {l.hue, l.saturation, l.value};
        }
        int[] fromHex = l == null ? null : hexToHsv(l.color);
        return fromHex != null ? fromHex : new int[] {199, 50, 100};
    }

    // ---------------------------------------------------------------- effects

    private static KynthosHardware.Effect legacy(String id, String name, boolean usesColour) {
        KynthosHardware.Effect e = new KynthosHardware.Effect();
        e.id = id;
        e.name = name;
        e.parts = Arrays.asList("gpu", "board");
        e.fallbacks = new HashMap<>();
        e.uses_colour = usesColour;
        return e;
    }

    /** The effects the PC lists, or the three the first phone app knew when an older PC lists none. */
    static List<KynthosHardware.Effect> effectsOf(KynthosHardware.Lights l) {
        if (l != null && l.effects != null && !l.effects.isEmpty()) return l.effects;
        return Arrays.asList(legacy("still", "Still", true), legacy("breathe", "Breathe", true),
                legacy("rainbow", "Rainbow", false));
    }

    static KynthosHardware.Effect currentEffect(KynthosHardware.Lights l) {
        List<KynthosHardware.Effect> all = effectsOf(l);
        String want = l == null ? null : (l.effect_id != null ? l.effect_id : l.effect);
        if (want != null) {
            for (KynthosHardware.Effect e : all) if (e.id != null && e.id.equalsIgnoreCase(want)) return e;
        }
        return all.get(0);
    }

    private static boolean isGpu(KynthosHardware.Part p) {
        return "gpu".equals(p.kind);
    }

    private static boolean runs(KynthosHardware.Effect e, String partId) {
        return e.parts != null && e.parts.contains(partId);
    }

    /** "every part", "graphics card only" or "board and fans only": who can run this effect with its own hardware. */
    static String partsLabel(KynthosHardware.Effect e, List<KynthosHardware.Part> parts) {
        if (e == null) return "";
        if (parts == null || parts.isEmpty()) {
            return e.parts != null && e.parts.size() >= 2 ? "every part" : "";
        }
        boolean gpu = false;
        boolean board = false;
        boolean gpuRuns = false;
        boolean boardRuns = false;
        for (KynthosHardware.Part p : parts) {
            if (!p.present) continue;
            if (isGpu(p)) {
                gpu = true;
                gpuRuns |= runs(e, p.id);
            } else {
                board = true;
                boardRuns |= runs(e, p.id);
            }
        }
        if ((!gpu || gpuRuns) && (!board || boardRuns)) return "every part";
        return gpuRuns ? "graphics card only" : "board and fans only";
    }

    private static String effectName(String id, List<KynthosHardware.Effect> all) {
        if (all != null) for (KynthosHardware.Effect x : all) if (x.id != null && x.id.equals(id)) return x.name;
        return id;
    }

    /** One sentence for each part that runs a stand-in for this effect, e.g. "The graphics card has no Random, ...". */
    static List<String> fallbackNotes(KynthosHardware.Effect e, List<KynthosHardware.Effect> all, List<KynthosHardware.Part> parts) {
        if (e == null || e.fallbacks == null || e.fallbacks.isEmpty() || parts == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (KynthosHardware.Part p : parts) {
            String fb = e.fallbacks.get(p.id);
            if (fb == null) continue;
            String who = isGpu(p) ? "graphics card" : "board, fans and cooler";
            String others = isGpu(p) ? "The board, fans and cooler" : "The graphics card";
            out.add("The " + who + " has no " + e.name + ", so it uses " + effectName(fb, all)
                    + ", the closest it has. " + others + " run" + (isGpu(p) ? "" : "s") + " " + e.name + ".");
        }
        return out;
    }

    static boolean hasSpeed(KynthosHardware.Effect e) {
        return e != null && e.has_speed;
    }

    static boolean hasWaveStyles(KynthosHardware.Effect e) {
        return e != null && e.styles > 0;
    }

    // ---------------------------------------------------------------- night window

    /** "HH:MM" as minutes since midnight; -1 when it is not a time. */
    static int minutes(String hhmm) {
        if (hhmm == null || !hhmm.matches("\\d{1,2}:\\d{2}")) return -1;
        String[] p = hhmm.split(":");
        int h = Integer.parseInt(p[0]);
        int m = Integer.parseInt(p[1]);
        return h > 23 || m > 59 ? -1 : h * 60 + m;
    }

    static String toHhmm(int minutes) {
        int m = ((minutes % DAY) + DAY) % DAY;
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    /** "11:00 pm", "7:05 am", "midnight"; "" when it is not a time. */
    static String formatTime(String hhmm) {
        int m = minutes(hhmm);
        if (m < 0) return "";
        return formatMinutes(m);
    }

    static String formatMinutes(int minutes) {
        int m = ((minutes % DAY) + DAY) % DAY;
        if (m == 0) return "midnight";
        int h = m / 60;
        int h12 = h % 12 == 0 ? 12 : h % 12;
        return String.format(Locale.US, "%d:%02d %s", h12, m % 60, h < 12 ? "am" : "pm");
    }

    /** Adds delta minutes (may be negative) and wraps around the day. */
    static int stepMinutes(int minutes, int delta) {
        return (((minutes + delta) % DAY) + DAY) % DAY;
    }

    /** True inside the window: from is inclusive, to is exclusive, it may run past midnight, equal means never. */
    static boolean isNightNow(String from, String to, int nowMinutes) {
        int a = minutes(from);
        int b = minutes(to);
        if (a < 0 || b < 0 || a == b) return false;
        return a < b ? nowMinutes >= a && nowMinutes < b : nowMinutes >= a || nowMinutes < b;
    }

    /** The window as fractions of the day for the 24 hour bar: [start, end, start, end ...]. */
    static float[] nightSegments(String from, String to) {
        int a = minutes(from);
        int b = minutes(to);
        if (a < 0 || b < 0 || a == b) return new float[0];
        if (a < b) return new float[] {a / (float) DAY, b / (float) DAY};
        return new float[] {a / (float) DAY, 1f, 0f, b / (float) DAY};
    }

    static String nightSummary(boolean on, String from, String to) {
        if (!on) return "Lights stay on all night";
        if (minutes(from) < 0 || minutes(to) < 0) return "Lights go off at night";
        return "Off from " + formatTime(from) + ", back at " + formatTime(to);
    }

    // ---------------------------------------------------------------- status line

    /** "Breathe . light blue . 80% . off at 11:00 pm", or "Off . switched off". */
    static String heroLine(KynthosHardware.Lights l) {
        if (l == null || !l.on) return "Off" + DOT + "switched off";
        KynthosHardware.Effect e = currentEffect(l);
        int[] hsv = hsvOf(l);
        String colour = !e.uses_colour ? "its own colours" : l.match_game ? "game colour" : colourName(hsv[0], hsv[1]);
        StringBuilder sb = new StringBuilder(e.name == null ? "" : e.name);
        sb.append(DOT).append(colour).append(DOT).append(l.brightness).append('%');
        if (l.off_at_night && minutes(l.night_from) >= 0) sb.append(DOT).append("off at ").append(formatTime(l.night_from));
        return sb.toString();
    }

    // ---------------------------------------------------------------- request bodies

    static Map<String, Object> change(String key, Object value) {
        Map<String, Object> m = new HashMap<>();
        m.put(key, value);
        return m;
    }

    static Map<String, Object> colourChange(int hue, int sat, int val) {
        Map<String, Object> m = new HashMap<>();
        m.put("hue", ((hue % 360) + 360) % 360);
        m.put("saturation", clamp(sat, 0, 100));
        m.put("value", clamp(val, 0, 100));
        return m;
    }

    /** {"gpu_enabled": true}: the part ids from the PC's list name their own switch. */
    static Map<String, Object> partChange(String partId, boolean enabled) {
        return change(partId + "_enabled", enabled);
    }

    static Map<String, Object> nightTimeChange(boolean isFrom, int minutes) {
        return change(isFrom ? "night_from" : "night_to", toHhmm(minutes));
    }

    static int clampSpeed(int v) {
        return clamp(v, 0, 100);
    }

    static int clampBrightness(int v) {
        return clamp(v, 0, 100);
    }

    static int clampWaveStyle(int v, int styles) {
        return clamp(v, 1, Math.max(1, styles));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
