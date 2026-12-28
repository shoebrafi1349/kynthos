package app.kynthos.home;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure helpers for Lights phase 1: slot counts, normalising looks across effects,
 * schedule and day formatting, 24-hour timeline segments, mode labels, and request
 * bodies. No Android dependencies so every rule is unit tested.
 */
final class LightsPlusLogic {
    static final int MAX_NAME = 28;
    private static final String DOT = " · ";
    private static final String[] DAY_NAMES = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    private static final String[] SLOT_PALETTE = {
            "#3B82F6", "#FF6B35", "#4CD6A0", "#B026FF", "#F2B84B", "#38BDF8", "#F7C59F", "#FF2D55"
    };

    private LightsPlusLogic() {}

    // ---------------------------------------------------------------- Effects & slots

    private static LightsModels.EffectInfo fx(String id, String name, int min, int max, boolean speed, String... styles) {
        LightsModels.EffectInfo e = new LightsModels.EffectInfo();
        e.id = id;
        e.name = name;
        e.slots_min = min;
        e.slots_max = max;
        e.has_speed = speed;
        e.styles = styles.length == 0 ? Collections.<String>emptyList() : Arrays.asList(styles);
        return e;
    }

    /** The 10 contract effects in order, used as fallback when a list is absent. */
    static List<LightsModels.EffectInfo> defaultEffects() {
        return Arrays.asList(
                fx("still", "Still", 1, 1, false),
                fx("breathe", "Breathe", 1, 2, true),
                fx("flash", "Flash", 1, 1, true),
                fx("double_flash", "Double flash", 1, 1, true),
                fx("colour_cycle", "Colour cycle", 0, 0, true),
                fx("wave", "Wave", 0, 0, true, "1", "2", "3", "4"),
                fx("random", "Random", 0, 0, true),
                fx("gradient", "Gradient", 2, 4, false),
                fx("colour_shift", "Colour shift", 2, 8, true),
                fx("dazzle", "Dazzle", 2, 8, true)
        );
    }

    static List<LightsModels.EffectInfo> effectsOrDefault(List<LightsModels.EffectInfo> effects) {
        return effects != null && !effects.isEmpty() ? effects : defaultEffects();
    }

    static LightsModels.EffectInfo findEffect(List<LightsModels.EffectInfo> effects, String id) {
        List<LightsModels.EffectInfo> list = effectsOrDefault(effects);
        if (id != null) {
            for (LightsModels.EffectInfo e : list) {
                if (e != null && e.id != null && e.id.equalsIgnoreCase(id)) return e;
            }
        }
        return list.get(0);
    }

    static int clampSlotCount(LightsModels.EffectInfo effect, int count) {
        if (effect == null) return Math.max(0, count);
        int lo = Math.max(0, effect.slots_min);
        int hi = Math.max(lo, effect.slots_max);
        return Math.max(lo, Math.min(hi, count));
    }

    static String slotLabel(LightsModels.EffectInfo effect) {
        if (effect == null || effect.slots_max <= 0) return "Its own colours";
        if (effect.slots_min == effect.slots_max) {
            return effect.slots_min == 1 ? "1 colour" : effect.slots_min + " colours";
        }
        return effect.slots_min + " to " + effect.slots_max + " colours";
    }

    static boolean hasStyles(LightsModels.EffectInfo effect) {
        return effect != null && effect.styles != null && !effect.styles.isEmpty();
    }

    // ---------------------------------------------------------------- Look normalisation

    static String normalizeHex(String hex, String fallback) {
        if (hex != null) {
            String t = hex.trim();
            if (!t.startsWith("#")) t = "#" + t;
            if (t.matches("#[0-9a-fA-F]{6}")) return t.toUpperCase(Locale.US);
        }
        return fallback;
    }

    static LightsModels.Look defaultLook(List<LightsModels.LightsPartInfo> parts) {
        LightsModels.Look look = new LightsModels.Look();
        look.effect = "still";
        look.brightness = 80;
        look.speed = 50;
        look.wave_style = null;
        look.parts = new LinkedHashMap<>();
        List<LightsModels.LightsPartInfo> vis = visibleParts(parts);
        if (vis.isEmpty()) {
            LightsModels.PartLook pl = new LightsModels.PartLook();
            pl.on = true;
            pl.colors = new ArrayList<>(Collections.singletonList("#3B82F6"));
            look.parts.put("default", pl);
        } else {
            for (LightsModels.LightsPartInfo p : vis) {
                LightsModels.PartLook pl = new LightsModels.PartLook();
                pl.on = true;
                pl.colors = new ArrayList<>(Collections.singletonList("#3B82F6"));
                look.parts.put(p.id, pl);
            }
        }
        return look;
    }

    static LightsModels.Look copyLook(LightsModels.Look src) {
        LightsModels.Look out = new LightsModels.Look();
        if (src == null) {
            out.effect = "still";
            out.brightness = 80;
            out.speed = 50;
            out.parts = new LinkedHashMap<>();
            return out;
        }
        out.effect = src.effect;
        out.brightness = clampPercent(src.brightness);
        out.speed = clampPercent(src.speed);
        out.wave_style = src.wave_style;
        out.parts = new LinkedHashMap<>();
        if (src.parts != null) {
            for (Map.Entry<String, LightsModels.PartLook> e : src.parts.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                LightsModels.PartLook pl = new LightsModels.PartLook();
                pl.on = e.getValue().on;
                pl.colors = new ArrayList<>();
                if (e.getValue().colors != null) {
                    for (String c : e.getValue().colors) {
                        String norm = normalizeHex(c, null);
                        if (norm != null) pl.colors.add(norm);
                    }
                }
                out.parts.put(e.getKey(), pl);
            }
        }
        return out;
    }

    /**
     * Returns a deep copy of {@code current} adjusted to satisfy {@code target}'s slot counts and wave styles.
     */
    static LightsModels.Look normalizeLookForEffect(
            LightsModels.Look current,
            LightsModels.EffectInfo target,
            List<LightsModels.LightsPartInfo> knownParts) {
        LightsModels.Look out = current == null ? defaultLook(knownParts) : copyLook(current);
        LightsModels.EffectInfo fx = target == null ? defaultEffects().get(0) : target;
        out.effect = fx.id;
        out.brightness = clampPercent(out.brightness);
        out.speed = clampPercent(out.speed);
        if (hasStyles(fx)) {
            if (out.wave_style == null || !fx.styles.contains(out.wave_style)) {
                out.wave_style = fx.styles.get(0);
            }
        } else {
            out.wave_style = null;
        }

        if (out.parts == null) out.parts = new LinkedHashMap<>();
        if (out.parts.isEmpty()) {
            List<LightsModels.LightsPartInfo> vis = visibleParts(knownParts);
            if (vis.isEmpty()) {
                LightsModels.PartLook pl = new LightsModels.PartLook();
                pl.on = true;
                pl.colors = new ArrayList<>();
                out.parts.put("default", pl);
            } else {
                for (LightsModels.LightsPartInfo p : vis) {
                    LightsModels.PartLook pl = new LightsModels.PartLook();
                    pl.on = true;
                    pl.colors = new ArrayList<>();
                    out.parts.put(p.id, pl);
                }
            }
        }

        for (LightsModels.PartLook pl : out.parts.values()) {
            pl.colors = normalizeColors(pl.colors, fx.slots_min, fx.slots_max);
        }
        return out;
    }

    static List<String> normalizeColors(List<String> colors, int slotsMin, int slotsMax) {
        int min = Math.max(0, slotsMin);
        int max = Math.max(min, slotsMax);
        if (max == 0) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        if (colors != null) {
            for (String c : colors) {
                String norm = normalizeHex(c, null);
                if (norm != null) out.add(norm);
                if (out.size() >= max) break;
            }
        }
        int paletteIdx = 0;
        while (out.size() < min) {
            String candidate = SLOT_PALETTE[paletteIdx % SLOT_PALETTE.length];
            paletteIdx++;
            if (!out.contains(candidate) || paletteIdx > SLOT_PALETTE.length) {
                out.add(candidate);
            }
        }
        return out;
    }

    /** Resolves settings for {@code partId}, falling back to the first listed part per contract. */
    static LightsModels.PartLook partLookFor(LightsModels.Look look, String partId) {
        if (look == null || look.parts == null || look.parts.isEmpty()) {
            LightsModels.PartLook def = new LightsModels.PartLook();
            def.on = true;
            def.colors = new ArrayList<>(Collections.singletonList("#3B82F6"));
            return def;
        }
        if (partId != null && look.parts.containsKey(partId)) {
            LightsModels.PartLook exact = look.parts.get(partId);
            if (exact != null) return exact;
        }
        return look.parts.values().iterator().next();
    }

    static String firstColorOf(LightsModels.Look look, String fallbackHex) {
        LightsModels.PartLook pl = partLookFor(look, null);
        if (pl.colors != null && !pl.colors.isEmpty()) {
            return normalizeHex(pl.colors.get(0), fallbackHex);
        }
        return fallbackHex;
    }

    static List<String> previewColors(LightsModels.Look look) {
        List<String> out = new ArrayList<>();
        if (look == null || look.parts == null) return out;
        for (LightsModels.PartLook pl : look.parts.values()) {
            if (pl == null || !pl.on || pl.colors == null) continue;
            for (String c : pl.colors) {
                String norm = normalizeHex(c, null);
                if (norm != null && !out.contains(norm)) out.add(norm);
                if (out.size() >= 6) return out;
            }
        }
        return out;
    }

    static boolean isAllPartsOff(LightsModels.Look look) {
        if (look == null || look.parts == null || look.parts.isEmpty()) return false;
        for (LightsModels.PartLook pl : look.parts.values()) {
            if (pl != null && pl.on) return false;
        }
        return true;
    }

    static boolean isManualSource(LightsModels.LightsState state) {
        if (state == null) return false;
        if (!isBlank(state.source)) return "manual".equalsIgnoreCase(state.source.trim());
        return state.manual != null;
    }

    static LightsModels.Look lookToRestore(LightsModels.LightsState state, LightsModels.Look fallbackLook) {
        if (fallbackLook != null) return copyLook(fallbackLook);
        if (state == null) return null;
        if (state.now != null) return copyLook(state.now);
        if (state.manual != null) return copyLook(state.manual);
        return null;
    }

    static LightsModels.Look solidLookForPreview(LightsModels.LightsState state, String hex) {
        String clean = normalizeHex(hex, "#3B82F6");
        LightsModels.Look look = defaultLook(state == null ? null : state.parts);
        if (state != null && state.now != null && state.now.brightness > 0) {
            look.brightness = clampPercent(state.now.brightness);
        }
        for (LightsModels.PartLook pl : look.parts.values()) {
            pl.on = true;
            pl.colors = new ArrayList<>(Collections.singletonList(clean));
        }
        return look;
    }

    // ---------------------------------------------------------------- Names, parts & summaries

    static String truncateName(String name) {
        if (name == null) return "";
        String t = name.trim();
        return t.length() > MAX_NAME ? t.substring(0, MAX_NAME).trim() : t;
    }

    static boolean isBuiltInOff(LightsModels.Profile profile) {
        if (profile == null || !profile.built_in) return false;
        return "off".equalsIgnoreCase(profile.id) || "off".equalsIgnoreCase(profile.name);
    }

    static String lookSummary(LightsModels.Look look, List<LightsModels.EffectInfo> effects) {
        if (look == null) return "Off";
        if (isAllPartsOff(look)) return "All lights off";
        LightsModels.EffectInfo fx = findEffect(effects, look.effect);
        String name = fx.name != null ? fx.name : "Still";
        return name + DOT + clampPercent(look.brightness) + "%";
    }

    static String partKindLabel(String kind) {
        if (kind == null) return "Light device";
        switch (kind.toLowerCase(Locale.US)) {
            case "gpu": return "Graphics card";
            case "header": return "Motherboard header";
            case "onboard": return "Onboard lights";
            default: return "Light device";
        }
    }

    static String partDisplayName(LightsModels.LightsPartInfo part) {
        if (part == null) return "";
        if (!isBlank(part.name)) return part.name.trim();
        if (!isBlank(part.default_name)) return part.default_name.trim();
        return partKindLabel(part.kind);
    }

    static List<LightsModels.LightsPartInfo> visibleParts(List<LightsModels.LightsPartInfo> parts) {
        if (parts == null) return Collections.emptyList();
        List<LightsModels.LightsPartInfo> out = new ArrayList<>();
        for (LightsModels.LightsPartInfo p : parts) {
            if (p != null && !p.hidden) out.add(p);
        }
        return out;
    }

    static List<LightsModels.LightsPartInfo> hiddenParts(List<LightsModels.LightsPartInfo> parts) {
        if (parts == null) return Collections.emptyList();
        List<LightsModels.LightsPartInfo> out = new ArrayList<>();
        for (LightsModels.LightsPartInfo p : parts) {
            if (p != null && p.hidden) out.add(p);
        }
        return out;
    }

    // ---------------------------------------------------------------- Schedules & daylight

    static String dayChipsText(List<Integer> days) {
        if (days == null || days.isEmpty()) return "No days";
        Set<Integer> unique = new TreeSet<>();
        for (Integer d : days) {
            if (d != null && d >= 0 && d <= 6) unique.add(d);
        }
        if (unique.isEmpty()) return "No days";
        if (unique.size() == 7) return "Every day";
        if (unique.equals(new TreeSet<>(Arrays.asList(0, 1, 2, 3, 4)))) return "Weekdays";
        if (unique.equals(new TreeSet<>(Arrays.asList(5, 6)))) return "Weekends";
        StringBuilder sb = new StringBuilder();
        for (int d : unique) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(DAY_NAMES[d]);
        }
        return sb.toString();
    }

    static String scheduleTimeEndpointText(String endpoint, LightsModels.Daylight daylight) {
        if ("sunset".equalsIgnoreCase(endpoint)) {
            String t = daylight != null ? LightsLogic.formatTime(daylight.sunset) : "";
            return t.isEmpty() ? "At sunset" : "At sunset (" + t + ")";
        }
        if ("sunrise".equalsIgnoreCase(endpoint)) {
            String t = daylight != null ? LightsLogic.formatTime(daylight.sunrise) : "";
            return t.isEmpty() ? "At sunrise" : "At sunrise (" + t + ")";
        }
        String formatted = LightsLogic.formatTime(endpoint);
        return formatted.isEmpty() ? "Pick a time" : formatted;
    }

    static String profileName(String profileId, List<LightsModels.Profile> profiles) {
        if (profileId == null || profileId.trim().isEmpty()) return "Lights off";
        if (profiles != null) {
            for (LightsModels.Profile p : profiles) {
                if (p != null && profileId.equals(p.id)) {
                    return isBlank(p.name) ? "Profile" : p.name.trim();
                }
            }
        }
        return "Profile";
    }

    static String scheduleSummaryText(
            LightsModels.Schedule s,
            List<LightsModels.Profile> profiles,
            LightsModels.Daylight daylight) {
        if (s == null) return "";
        String days = dayChipsText(s.days);
        String start = scheduleTimeEndpointText(s.start, daylight);
        String end = scheduleTimeEndpointText(s.end, daylight);
        String target = profileName(s.profile_id, profiles);
        return days + DOT + start + " to " + end + DOT + target;
    }

    static int resolveScheduleMinutes(String endpoint, LightsModels.Daylight daylight) {
        if (endpoint == null) return -1;
        if ("sunset".equalsIgnoreCase(endpoint)) {
            return daylight == null ? -1 : LightsLogic.minutes(daylight.sunset);
        }
        if ("sunrise".equalsIgnoreCase(endpoint)) {
            return daylight == null ? -1 : LightsLogic.minutes(daylight.sunrise);
        }
        return LightsLogic.minutes(endpoint);
    }

    /** 24-hour segments [startFrac, endFrac, ...] for one schedule, resolving sunset/sunrise when known. */
    static float[] scheduleSegments(LightsModels.Schedule s, LightsModels.Daylight daylight) {
        if (s == null) return new float[0];
        int a = resolveScheduleMinutes(s.start, daylight);
        int b = resolveScheduleMinutes(s.end, daylight);
        if (a < 0 || b < 0 || a == b) return new float[0];
        if (a < b) return new float[] {a / 1440f, b / 1440f};
        return new float[] {a / 1440f, 1f, 0f, b / 1440f};
    }

    /**
     * Collects 24-hour bar segments for {@code today0To6} (0=Mon..6=Sun), including the post-midnight
     * portion of schedules that started the previous day.
     */
    static float[] timelineSegmentsForDay(
            List<LightsModels.Schedule> schedules,
            int today0To6,
            LightsModels.Daylight daylight) {
        if (schedules == null || schedules.isEmpty() || today0To6 < 0 || today0To6 > 6) return new float[0];
        int yesterday = (today0To6 + 6) % 7;
        List<Float> segs = new ArrayList<>();
        for (LightsModels.Schedule s : schedules) {
            if (s == null || s.days == null) continue;
            int a = resolveScheduleMinutes(s.start, daylight);
            int b = resolveScheduleMinutes(s.end, daylight);
            if (a < 0 || b < 0 || a == b) continue;
            if (a < b) {
                if (s.days.contains(today0To6)) {
                    segs.add(a / 1440f);
                    segs.add(b / 1440f);
                }
            } else {
                if (s.days.contains(today0To6)) {
                    segs.add(a / 1440f);
                    segs.add(1f);
                }
                if (s.days.contains(yesterday)) {
                    segs.add(0f);
                    segs.add(b / 1440f);
                }
            }
        }
        float[] out = new float[segs.size()];
        for (int i = 0; i < segs.size(); i++) out[i] = segs.get(i);
        return out;
    }

    /** Returns schedule ids after swapping {@code fromIndex} with {@code toIndex}, or empty if invalid. */
    static List<String> reorderScheduleIds(List<LightsModels.Schedule> schedules, int fromIndex, int toIndex) {
        if (schedules == null || fromIndex < 0 || toIndex < 0
                || fromIndex >= schedules.size() || toIndex >= schedules.size() || fromIndex == toIndex) {
            return Collections.emptyList();
        }
        List<String> ids = new ArrayList<>();
        for (LightsModels.Schedule s : schedules) {
            if (s == null || isBlank(s.id)) return Collections.emptyList();
            ids.add(s.id);
        }
        Collections.swap(ids, fromIndex, toIndex);
        return ids;
    }

    // ---------------------------------------------------------------- Games & signals

    static String effectiveGameMode(KynthosApi.LibraryEntry game) {
        if (game == null) return "auto";
        if (!isBlank(game.light_mode)) {
            String m = game.light_mode.trim().toLowerCase(Locale.US);
            if ("auto".equals(m) || "custom".equals(m) || "profile".equals(m) || "off".equals(m)) return m;
        }
        return game.lights_enabled ? "auto" : "off";
    }

    static String gameModeLabel(String mode) {
        if (mode == null) return "From art";
        switch (mode.toLowerCase(Locale.US)) {
            case "custom": return "My colour";
            case "profile": return "Profile";
            case "off": return "Off";
            default: return "From art";
        }
    }

    static String gameModeSubtitle(KynthosApi.LibraryEntry game, List<LightsModels.Profile> profiles) {
        String mode = effectiveGameMode(game);
        switch (mode) {
            case "custom":
                String hex = game != null ? normalizeHex(game.light_color, null) : null;
                return hex != null ? "My colour" + DOT + hex : "My colour";
            case "profile":
                String prof = game != null ? profileName(game.light_profile_id, profiles) : "Profile";
                return "Profile" + DOT + prof;
            case "off":
                return "Lights stay off";
            default:
                return "Takes colour from cover art";
        }
    }

    static String signalDescription(String signalId) {
        if (signalId == null) return "Flashes briefly, then goes back to normal.";
        switch (signalId) {
            case "download_done": return "Flashes when a game download finishes";
            case "pc_hot": return "Flashes if your CPU or GPU gets too hot";
            case "stream_joined": return "Flashes when someone joins your stream";
            default: return "Flashes briefly, then returns to normal";
        }
    }

    // ---------------------------------------------------------------- Request bodies

    static Map<String, Object> lightsSetBody(LightsModels.Look look, Boolean on) {
        Map<String, Object> m = new HashMap<>();
        if (look != null) m.put("look", look);
        if (on != null) m.put("on", on);
        return m;
    }

    static Map<String, Object> profileBody(String name, LightsModels.Look look) {
        Map<String, Object> m = new HashMap<>();
        if (name != null) m.put("name", truncateName(name));
        if (look != null) m.put("look", look);
        return m;
    }

    static Map<String, Object> scheduleBody(LightsModels.Schedule s) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", truncateName(s.name));
        m.put("days", s.days == null ? Collections.emptyList() : s.days);
        m.put("start", s.start);
        m.put("end", s.end);
        m.put("profile_id", s.profile_id);
        return m;
    }

    static Map<String, Object> scheduleOrderBody(List<String> ids) {
        Map<String, Object> m = new HashMap<>();
        m.put("ids", ids == null ? Collections.emptyList() : ids);
        return m;
    }

    static Map<String, Object> gameLightsBody(String mode, String color, String profileId) {
        Map<String, Object> m = new HashMap<>();
        m.put("mode", mode);
        if (color != null) m.put("color", color);
        if (profileId != null) m.put("profile_id", profileId);
        return m;
    }

    static Map<String, Object> partBody(String name, Boolean hidden) {
        Map<String, Object> m = new HashMap<>();
        if (name != null) m.put("name", truncateName(name));
        if (hidden != null) m.put("hidden", hidden);
        return m;
    }

    static String citySearchPath(String query) {
        String q = query == null ? "" : query.trim();
        try {
            return "/pc/lights/cities?q=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return "/pc/lights/cities?q=";
        }
    }

    static String encodePathSegment(String segment) {
        if (segment == null) return "";
        try {
            return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return segment;
        }
    }

    static int clampPercent(int v) {
        return Math.max(0, Math.min(100, v));
    }

    static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
