package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * The pure rules of the phone-to-TV event channel on the TV (docs/pc-services-spec.md, section 1):
 * reading the PC's list of events, the cursor, the length caps (checked again here, whatever the PC
 * did), which layer each event belongs to, the back-off between polls, and the drawing-stroke format.
 *
 * Stroke batch ({@code board.stroke} data), as the TV reads it:
 * {@code {"s": 7, "c": "#FF2D55", "w": 0.012, "e": false, "p": [x0, y0, x1, y1, ...]}}.
 * {@code s} is the stroke number (a batch with the same number as the one before continues that
 * line, a new number starts a new one), {@code c} the colour, {@code w} the pen width as a fraction of
 * the screen width, {@code e} true for the eraser, and {@code p} the points as fractions 0 to 1 of the
 * canvas (the phone's canvas maps onto the 16:9 sketch picture, SketchStore.WIDTH x HEIGHT).
 */
final class TvEventsLogic {
    static final int MESSAGE_MAX = 200;
    static final int ANSWER_MAX = 600;
    static final int TYPED_MAX = 200;
    static final int PHOTO_MAX_BYTES = 4 * 1024 * 1024;
    static final int PHOTO_MAX_IDS = 20;
    /** Points in one stroke batch (the PC allows 2 KB of JSON, which is far fewer). */
    static final int STROKE_MAX_POINTS = 200;
    static final float STROKE_MIN_WIDTH = 0.002f;
    static final float STROKE_MAX_WIDTH = 0.05f;
    static final int STROKE_DEFAULT_COLOR = 0xFFFFFFFF;

    static final long BACKOFF_FIRST_MS = 2_000;
    static final long BACKOFF_MAX_MS = 60_000;
    /** A 429 means the PC holds its most reads for this TV already: wait at least this long. */
    static final long TOO_MANY_MS = 15_000;
    /** A poll that came back faster than this with nothing in it is not a long poll: do not spin. */
    static final long MIN_POLL_GAP_MS = 750;

    private TvEventsLogic() {}

    /**
     * Who added a card: the hub's {@code from} (the name the PC knows the phone by, "My S24 Ultra") beats the
     * {@code by} the phone put in the data, which falls back to its model code ("SM-S928B"). Only an event that has a
     * {@code by} gets one; a copy is returned, the data is never changed.
     */
    static JsonObject withFriendlyBy(JsonObject data, String from) {
        if (data == null || from == null || from.trim().isEmpty() || !data.has("by")) return data;
        JsonObject copy = data.deepCopy();
        copy.addProperty("by", from.trim());
        return copy;
    }

    /** Where an event is drawn: a card on top of everything, the photo slideshow, the sketch picture (off screen), or the typing action. */
    enum Layer { CARD, FULL, SKETCH, TYPE, WALL, STREAM, NONE }

    static final class Event {
        final long id;
        final String kind;
        final JsonObject data;
        /** When this TV read the event (ms); away keys older than their lifetime are dropped by this. */
        final long seenAtMs;
        /** The name of the phone that sent it (the hub's {@code from}), or "" when unknown (round 67). */
        String from = "";

        Event(long id, String kind, JsonObject data) {
            this(id, kind, data, System.currentTimeMillis());
        }

        Event(long id, String kind, JsonObject data, long seenAtMs) {
            this.id = id;
            this.kind = kind;
            this.data = data;
            this.seenAtMs = seenAtMs;
        }
    }

    /**
     * Reads the PC's answer, a JSON list of {id, kind, data}. Anything that is not a list, and any
     * item without a positive numeric id or a kind, is skipped; an unreadable answer gives an empty list.
     */
    static List<Event> parseEvents(String json) {
        List<Event> out = new ArrayList<>();
        if (json == null) return out;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) return out;
            for (JsonElement item : root.getAsJsonArray()) {
                Event e = parseEvent(item);
                if (e != null) out.add(e);
            }
        } catch (RuntimeException ignored) {
            // Malformed answer: nothing to show.
        }
        return out;
    }

    private static Event parseEvent(JsonElement item) {
        try {
            if (item == null || !item.isJsonObject()) return null;
            JsonObject o = item.getAsJsonObject();
            long id = o.get("id").getAsLong();
            String kind = o.get("kind").getAsString();
            if (id <= 0 || kind.isEmpty()) return null;
            JsonElement data = o.get("data");
            Event ev = new Event(id, kind, data != null && data.isJsonObject() ? data.getAsJsonObject() : new JsonObject());
            JsonElement from = o.get("from");
            if (from != null && from.isJsonPrimitive()) {
                String n = capText(from.getAsString(), 30);
                ev.from = n == null ? "" : n;
            }
            return ev;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The cursor to ask with next: the highest id seen. The PC restarts its ids at 1 and turns a
     * cursor that is ahead of its newest id into "from the start" itself, so nothing is reset here.
     */
    static long nextCursor(long cursor, List<Event> events) {
        long next = cursor;
        for (Event e : events) next = Math.max(next, e.id);
        return next;
    }

    static Layer layerOf(String kind) {
        if (kind == null) return Layer.NONE;
        switch (kind) {
            case "message.show":
            case "answer.show":
                return Layer.CARD;
            case "board.stroke":
            case "board.clear":
            case "board.close":
            case TvEvent.BOARD_PICTURE:
                return Layer.SKETCH;
            case "photos.show":
                return Layer.FULL;
            case "type.text":
                return Layer.TYPE;
            case StreamHandoff.STREAM_START:
            case StreamHandoff.STREAM_STOP:
                return Layer.STREAM;
            default:
                return KynthosWall.isWallKind(kind) ? Layer.WALL : Layer.NONE;
        }
    }

    /** The wallpaper choice from a wallpaper.set event (round 45, section 2). */
    static WallpaperStore.Choice parseWallpaperSet(JsonObject data) {
        if (data == null) return new WallpaperStore.Choice("wash", null, WallpaperStore.DEFAULT_DIM, WallpaperStore.DEFAULT_BLUR);
        String type = data.has("type") && data.get("type").isJsonPrimitive()
                ? data.get("type").getAsString() : "wash";
        String palette = data.has("palette") && data.get("palette").isJsonPrimitive()
                ? data.get("palette").getAsString() : null;
        float dim = data.has("dim") && data.get("dim").isJsonPrimitive()
                ? data.get("dim").getAsFloat() : WallpaperStore.DEFAULT_DIM;
        float blur = data.has("blur") && data.get("blur").isJsonPrimitive()
                ? data.get("blur").getAsFloat() : WallpaperStore.DEFAULT_BLUR;
        return new WallpaperStore.Choice(type, palette, dim, blur);
    }

    /** The photo ID carried in wallpaper.set or wallpaper.photo, or 0. */
    static long parsePhotoId(JsonObject data) {
        if (data == null) return 0;
        if (data.has("photoId") && data.get("photoId").isJsonPrimitive()) {
            return data.get("photoId").getAsLong();
        }
        if (data.has("id") && data.get("id").isJsonPrimitive()) {
            return data.get("id").getAsLong();
        }
        return 0;
    }

    /** The text to show, capped to {@code max} characters, without control characters; null when nothing is left. */
    static String capText(String text, int max) {
        if (text == null) return null;
        StringBuilder b = new StringBuilder();
        int count = 0;
        for (int i = 0; i < text.length() && count < max; ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) continue;
            b.appendCodePoint(cp);
            count++;
        }
        String s = b.toString().trim();
        return s.isEmpty() ? null : s;
    }

    /** The plain text of a text event, capped; null when missing or empty. */
    static String textOf(JsonObject data, int max) {
        try {
            JsonElement t = data == null ? null : data.get("text");
            if (t == null || !t.isJsonPrimitive() || !t.getAsJsonPrimitive().isString()) return null;
            return capText(t.getAsString(), max);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Longest backdrop game key a board.clear event may carry (the PC allows 200 characters). */
    static final int BACKDROP_KEY_MAX = 200;

    /** The backdrop game key of a board.clear event (the phone's choice), or null when it carries none. */
    static String backdropKey(JsonObject data) {
        try {
            JsonElement t = data == null ? null : data.get("bg");
            if (t == null || !t.isJsonPrimitive() || !t.getAsJsonPrimitive().isString()) return null;
            return capText(t.getAsString(), BACKDROP_KEY_MAX);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** What a board.clear bg starts with when the phone uploaded a photo for behind the drawing (round 53). */
    static final String PHOTO_BACKDROP = "photo:";

    /** The photo id in a bg of the form "photo:&lt;id&gt;", or 0 when the bg is a game key, "none" or broken. */
    static long backdropPhotoId(String bg) {
        if (bg == null || !bg.startsWith(PHOTO_BACKDROP)) return 0L;
        try {
            long id = Long.parseLong(bg.substring(PHOTO_BACKDROP.length()).trim());
            return id > 0 ? id : 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** The photo ids of a photos.show event: positive numbers only, at most {@link #PHOTO_MAX_IDS}, no repeats. */
    static List<Long> photoIds(JsonObject data) {
        List<Long> ids = new ArrayList<>();
        try {
            JsonElement arr = data == null ? null : data.get("ids");
            if (arr == null || !arr.isJsonArray()) return ids;
            for (JsonElement e : arr.getAsJsonArray()) {
                if (ids.size() >= PHOTO_MAX_IDS) break;
                if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) continue;
                long id = e.getAsLong();
                if (id > 0 && !ids.contains(id)) ids.add(id);
            }
        } catch (RuntimeException ignored) {
            // Keep what was read.
        }
        return ids;
    }

    /** Wait before the next poll after {@code failures} failed ones in a row: 0, then 2 s doubling to 60 s. */
    static long backoffMs(int failures) {
        if (failures <= 0) return 0;
        long ms = BACKOFF_FIRST_MS;
        for (int i = 1; i < failures && ms < BACKOFF_MAX_MS; i++) ms *= 2;
        return Math.min(ms, BACKOFF_MAX_MS);
    }

    /** Wait after a 429 on the {@code failures}-th failure in a row: never shorter than {@link #TOO_MANY_MS}. */
    static long tooManyBackoffMs(int failures) {
        return Math.max(TOO_MANY_MS, backoffMs(failures));
    }

    /** Wait after a poll that succeeded: nothing when it held long or brought events, else a short gap. */
    static long gapAfterSuccessMs(long tookMs, int eventCount) {
        if (eventCount > 0 || tookMs >= MIN_POLL_GAP_MS) return 0;
        return MIN_POLL_GAP_MS - Math.max(0, tookMs);
    }

    // ------------------------------------------------------------ strokes

    static final class Stroke {
        final long strokeId;
        final int color;
        /** Pen width as a fraction of the screen width. */
        final float width;
        final boolean erase;
        /** x, y pairs as fractions 0 to 1. */
        final float[] points;

        Stroke(long strokeId, int color, float width, boolean erase, float[] points) {
            this.strokeId = strokeId;
            this.color = color;
            this.width = width;
            this.erase = erase;
            this.points = points;
        }
    }

    /** One stroke batch, or null when it has no usable points. Bad colours and widths fall back to safe values. */
    static Stroke parseStroke(JsonObject data) {
        try {
            if (data == null) return null;
            JsonElement p = data.get("p");
            if (p == null || !p.isJsonArray()) return null;
            JsonArray arr = p.getAsJsonArray();
            int n = Math.min(arr.size(), STROKE_MAX_POINTS * 2) / 2 * 2;
            if (n < 2) return null;
            float[] pts = new float[n];
            for (int i = 0; i < n; i++) {
                JsonElement v = arr.get(i);
                if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) return null;
                pts[i] = clamp01(v.getAsFloat());
            }
            long id = data.has("s") && data.get("s").isJsonPrimitive() && data.get("s").getAsJsonPrimitive().isNumber()
                    ? data.get("s").getAsLong() : 0;
            int color = parseColor(data.has("c") && data.get("c").isJsonPrimitive() ? data.get("c").getAsString() : null);
            float w = data.has("w") && data.get("w").isJsonPrimitive() && data.get("w").getAsJsonPrimitive().isNumber()
                    ? data.get("w").getAsFloat() : 0.01f;
            w = Math.max(STROKE_MIN_WIDTH, Math.min(STROKE_MAX_WIDTH, Float.isNaN(w) ? 0.01f : w));
            boolean erase = data.has("e") && data.get("e").isJsonPrimitive()
                    && data.get("e").getAsJsonPrimitive().isBoolean() && data.get("e").getAsBoolean();
            return new Stroke(id, color, w, erase, pts);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "#RRGGBB" to opaque ARGB; anything else is white. */
    static int parseColor(String hex) {
        if (hex == null || hex.length() != 7 || hex.charAt(0) != '#') return STROKE_DEFAULT_COLOR;
        try {
            return 0xFF000000 | Integer.parseInt(hex.substring(1), 16);
        } catch (NumberFormatException e) {
            return STROKE_DEFAULT_COLOR;
        }
    }

    static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }

    /** A fraction 0 to 1 to a pixel 0 to size-1. */
    static int toPixel(float fraction, int size) {
        if (size <= 1) return 0;
        return Math.round(clamp01(fraction) * (size - 1));
    }

    /** The largest power-of-two sample size that keeps a decoded picture at least as big as the screen needs. */
    static int sampleSize(int srcW, int srcH, int maxW, int maxH) {
        int s = 1;
        if (srcW <= 0 || srcH <= 0) return s;
        while (srcW / (s * 2) >= maxW && srcH / (s * 2) >= maxH) s *= 2;
        return s;
    }
}
