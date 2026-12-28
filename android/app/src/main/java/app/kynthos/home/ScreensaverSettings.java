package app.kynthos.home;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Arrays;
import java.util.List;

/**
 * The screensaver's settings (round 58), edited from the phone and kept on the TV beside the Family wall.
 * Immutable: {@link #merge} returns a new copy. Every field is checked against the choices the phone's editor
 * offers, so a bad or stale message can never leave the saver in a state the editor cannot show.
 *
 * <p>Round 67 removed the keys of the six fixed screensaver styles that nothing reads any more (source, order,
 * transition, fit, clock, place, date, weather, np, pc, sketches, wSk, wPh, wNo, wRe, wallCount): the widgets of
 * the free-form layout carry their own. Old walls and old phone messages that still name them are ignored.
 * {@code musicAuto}, the one on/off key before round 65, is still understood on the way in and becomes
 * {@code music} (see {@link #merge}); it is never written out.
 */
final class ScreensaverSettings {
    /** The six templates, plus "custom" once the layout was changed from the template it started from. */
    static final String CUSTOM = "custom";
    static final List<String> STYLES = Arrays.asList("gallery", "spotlight", "photos", "wall", "music", "clock", CUSTOM);
    /** Round 65: what the wall does while music plays: switch to the Music look, keep the wall, or add the player. */
    static final List<String> MUSIC_RULES = Arrays.asList("switch", "keep", "add");
    static final int[] EVERY_SEC = {10, 20, 60, 300};
    static final int[] AFTER_MIN = {5, 10, 20, 30};
    static final int[] OFF_HOURS = {0, 1, 2, 4};
    static final int DIM_MAX = 80;
    static final int DIM_STEP = 10;
    static final int NIGHT_FROM_HOUR = 23;
    static final int NIGHT_TO_HOUR = 6;
    static final int NIGHT_EXTRA_DIM = 20;

    final boolean on;
    final String style;
    final int everySec;
    final boolean h24;
    final String music;
    final int dim;
    final boolean night;
    final int afterMin;
    final int offHours;

    private ScreensaverSettings(Builder b) {
        on = b.on;
        style = b.style;
        everySec = b.everySec;
        h24 = b.h24;
        music = b.music;
        dim = b.dim;
        night = b.night;
        afterMin = b.afterMin;
        offHours = b.offHours;
    }

    /** The mock-up's starting state (round 58). */
    static ScreensaverSettings defaults() {
        return new Builder().build();
    }

    /** Takes the fields present in {@code data} (checked), keeps the rest. Unreadable input changes nothing. */
    ScreensaverSettings merge(JsonObject data) {
        if (data == null) return this;
        Builder b = new Builder(this);
        b.on = bool(data, "on", b.on);
        b.style = pick(data, "style", STYLES, b.style);
        b.everySec = pickInt(data, "every", EVERY_SEC, b.everySec);
        b.h24 = bool(data, "h24", b.h24);
        // Before round 65 "switch to Music while playing" was one on/off key; an explicit music rule wins over it.
        JsonElement auto = data.get("musicAuto");
        if (!data.has("music") && auto != null && auto.isJsonPrimitive() && auto.getAsJsonPrimitive().isBoolean()) {
            b.music = auto.getAsBoolean() ? "switch" : "keep";
        }
        b.music = pick(data, "music", MUSIC_RULES, b.music);
        b.dim = snapDim(clamp(data, "dim", 0, DIM_MAX, b.dim));
        b.night = bool(data, "night", b.night);
        b.afterMin = pickInt(data, "after", AFTER_MIN, b.afterMin);
        b.offHours = pickInt(data, "off", OFF_HOURS, b.offHours);
        return new ScreensaverSettings(b);
    }

    /** The settings as the phone's editor reads them (same keys {@link #merge} takes). */
    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("on", on);
        o.addProperty("style", style);
        o.addProperty("every", everySec);
        o.addProperty("h24", h24);
        o.addProperty("music", music);
        o.addProperty("dim", dim);
        o.addProperty("night", night);
        o.addProperty("after", afterMin);
        o.addProperty("off", offHours);
        return o;
    }

    /** The same settings with {@code style} (one of {@link #STYLES}) as the template the wall started from. */
    ScreensaverSettings withStyle(String style) {
        if (!STYLES.contains(style)) return this;
        Builder b = new Builder(this);
        b.style = style;
        return new ScreensaverSettings(b);
    }

    /** A dim value rounded to the 10% steps the sliders use (15 becomes 20, 11 becomes 10). */
    static int snapDim(int v) {
        int c = Math.max(0, Math.min(DIM_MAX, v));
        return Math.min(DIM_MAX, Math.round(c / (float) DIM_STEP) * DIM_STEP);
    }

    /** Milliseconds the idle wait lasts before the saver starts. */
    long startAfterMs() {
        return afterMin * 60_000L;
    }

    /** Milliseconds of saver after which the TV is told to switch off, or 0 for never. */
    long turnOffAfterMs() {
        return offHours * 3_600_000L;
    }

    /** The dim percent now: the chosen one, plus {@link #NIGHT_EXTRA_DIM} from 11 pm to 6 am when Darker at night is on. */
    int dimAtHour(int hourOfDay) {
        boolean isNight = hourOfDay >= NIGHT_FROM_HOUR || hourOfDay < NIGHT_TO_HOUR;
        return Math.min(DIM_MAX, night && isNight ? dim + NIGHT_EXTRA_DIM : dim);
    }

    // ------------------------------------------------------------ reading

    private static boolean bool(JsonObject o, String k, boolean old) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : old;
    }

    private static String pick(JsonObject o, String k, List<String> allowed, String old) {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) return old;
        String v = e.getAsString();
        return allowed.contains(v) ? v : old;
    }

    private static int number(JsonObject o, String k, int old) {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) return old;
        try {
            return (int) Math.round(Double.parseDouble(e.getAsString()));
        } catch (NumberFormatException ex) {
            return old;
        }
    }

    private static int pickInt(JsonObject o, String k, int[] allowed, int old) {
        int v = number(o, k, Integer.MIN_VALUE);
        for (int a : allowed) if (a == v) return v;
        return old;
    }

    private static int clamp(JsonObject o, String k, int lo, int hi, int old) {
        int v = number(o, k, Integer.MIN_VALUE);
        return v == Integer.MIN_VALUE ? old : Math.max(lo, Math.min(hi, v));
    }

    private static final class Builder {
        boolean on = true;
        String style = "gallery";
        int everySec = 20;
        boolean h24 = false;
        String music = "add";
        int dim = 30;
        boolean night = true;
        int afterMin = 10;
        int offHours = 2;

        Builder() {}

        Builder(ScreensaverSettings s) {
            on = s.on;
            style = s.style;
            everySec = s.everySec;
            h24 = s.h24;
            music = s.music;
            dim = s.dim;
            night = s.night;
            afterMin = s.afterMin;
            offHours = s.offHours;
        }

        ScreensaverSettings build() {
            return new ScreensaverSettings(this);
        }
    }
}
