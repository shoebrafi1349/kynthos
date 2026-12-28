package app.kynthos.home;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * What a {@code tv.state} says about the TV besides on or off: its volume and the track its Family home player
 * shows. Kept apart from Android so it can be tested. The TV shares this with the PC ({@link TvState}) and the
 * phone reads it back.
 */
final class TvPlaying {
    static final int NOW_TEXT_MAX = 80;

    /** Volume {level, max} (or null) and the track (or ""). */
    final int[] volume;
    final String title;
    final String artist;

    TvPlaying(int[] volume, String title, String artist) {
        this.volume = volume;
        this.title = title;
        this.artist = artist;
    }

    private static JsonObject stateData(boolean on, String foreground) {
        JsonObject d = new JsonObject();
        d.addProperty("state", on ? "on" : "standby");
        d.addProperty("foreground", foreground == null ? "" : foreground);
        return d;
    }

    /** tv.state with what the TV knows besides being on: its volume and the track its Family home player shows. */
    static JsonObject stateData(boolean on, String foreground, int volumeLevel, int volumeMax, String title, String artist) {
        JsonObject d = stateData(on, foreground);
        if (volumeLevel >= 0 && volumeMax > 0) {
            d.addProperty("volume", Math.min(volumeLevel, volumeMax));
            d.addProperty("volume_max", volumeMax);
        }
        String t = cleanNow(title);
        if (!t.isEmpty()) {
            d.addProperty("title", t);
            d.addProperty("artist", cleanNow(artist));
        }
        return d;
    }

    static TvPlaying nowOf(JsonObject data) {
        if (data == null) return new TvPlaying(null, "", "");
        long level = isNumber(data, "volume") ? number(data, "volume") : -1;
        long max = number(data, "volume_max");
        int[] volume = level >= 0 && max > 0 && max <= 1000 ? new int[]{(int) Math.min(level, max), (int) max} : null;
        String title = cleanNow(string(data, "title"));
        return new TvPlaying(volume, title, title.isEmpty() ? "" : cleanNow(string(data, "artist")));
    }

    /** One line of text from the TV: control characters dropped, whitespace squeezed, cut at {@link #NOW_TEXT_MAX}. */
    static String cleanNow(String raw) {
        if (raw == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < raw.length() && b.length() < NOW_TEXT_MAX; i++) {
            char c = raw.charAt(i);
            b.append(Character.isISOControl(c) ? ' ' : c);
        }
        return b.toString().trim().replaceAll("\\s+", " ");
    }

    /** The card's track line: "title · artist", or just the title; "" when nothing plays. */
    static String nowLine(String title, String artist) {
        if (title == null || title.isEmpty()) return "";
        return artist == null || artist.isEmpty() ? title : title + " · " + artist;
    }

    private static String string(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static boolean isNumber(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber();
    }

    private static long number(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : 0L;
    }
}
