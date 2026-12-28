package app.kynthos.home;

import com.google.gson.Gson;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the phone may send to the TV through the PC's event channel (POST /tv/event, see
 * kynthos-remote/src/tv_channel.rs), kept apart from Android so the limits can be tested:
 * the kinds, the text limits, control-character stripping and the plain words for a refusal.
 * The PC refuses anything outside these limits, so the phone cleans text first and never sends
 * what would be turned away.
 */
final class TvEvent {
    static final String BOARD_STROKE = "board.stroke";
    static final String BOARD_CLEAR = "board.clear";
    static final String BOARD_CLOSE = "board.close";
    /** Round 53: show or hide the Family home's sketch, with a timer (SketchShow.toJson). */
    static final String BOARD_VISIBILITY = "board.visibility";
    static final String MESSAGE_SHOW = "message.show";
    static final String TYPE_TEXT = "type.text";
    static final String ANSWER_SHOW = "answer.show";
    static final String PHOTOS_SHOW = "photos.show";
    static final String WALLPAPER_SET = "wallpaper.set";
    static final String WALLPAPER_PHOTO = "wallpaper.photo";
    /** Round 63: hand a game's stream to the TV or take it back (StreamHandoff). */
    static final String STREAM_START = StreamHandoff.STREAM_START;
    static final String STREAM_STOP = StreamHandoff.STREAM_STOP;

    /** Round 57: a phone asks the TV's Kynthos to open its Settings or Developer options, or switch wireless debugging. */
    static final String TV_TOOL = "tv.tool";
    static final String TOOL_SETTINGS = "settings";
    static final String TOOL_DEV_OPTIONS = "devopts";
    static final String TOOL_ADB_ON = "adb_on";
    static final String TOOL_ADB_OFF = "adb_off";
    /** Round 66: switch the TV's picture to HDMI 1 or back to Kynthos, or rename HDMI 1 ({@link #inputData}). */
    static final String TV_INPUT = "tv.input";

    /** Round 57, Show a picture: one uploaded photo goes on the Family home's sketch card as it is. */
    static final String BOARD_PICTURE = "board.picture";
    /** Round 58: the TV shows its screensaver for a short while so the phone's settings can be judged. */
    static final String SCREENSAVER_PREVIEW = "screensaver.preview";

    /** TV Alarm clock events (Round 82). */
    static final String ALARM_SET = "alarm.set";
    static final String ALARM_DELETE = "alarm.delete";
    static final String ALARM_SNOOZE = "alarm.snooze";
    static final String ALARM_DISMISS = "alarm.dismiss";
    static final String ALARM_PREVIEW = "alarm.preview";

    /** message.show and type.text, in characters. */
    static final int MAX_TEXT_CHARS = 200;
    /** answer.show, in characters. */
    static final int MAX_ANSWER_CHARS = 600;
    /** photos.show names 1 to this many photos. */
    static final int MAX_PHOTOS = 20;

    private static final Gson GSON = new Gson();

    private TvEvent() {}

    /** Zero-width and bidirectional marks: they draw nothing but can make text read as something else. */
    private static boolean isInvisible(int c) {
        return (c >= 0x200B && c <= 0x200F) || (c >= 0x202A && c <= 0x202E) || (c >= 0x2060 && c <= 0x2064)
                || (c >= 0x2066 && c <= 0x2069) || c == 0xFEFF;
    }

    /**
     * Plain text for the TV: control characters (newline, tab, escape codes) become spaces, invisible
     * marks go, the ends are trimmed and it is cut to {@code max} characters (the PC counts characters,
     * not UTF-16 units, so an emoji counts once). Empty when nothing readable is left.
     */
    static String cleanText(String raw, int max) {
        if (raw == null || max <= 0) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        raw.codePoints().forEach(c -> {
            if (isInvisible(c)) return;
            sb.appendCodePoint(Character.isISOControl(c) ? ' ' : c);
        });
        String text = sb.toString().trim();
        int chars = text.codePointCount(0, text.length());
        if (chars > max) text = text.substring(0, text.offsetByCodePoints(0, max)).trim();
        return text;
    }

    /** The data of a message.show, type.text or answer.show event: {"text": "..."}. */
    static String textData(String cleaned) {
        Map<String, Object> m = new HashMap<>();
        m.put("text", cleaned);
        return GSON.toJson(m);
    }

    /** The data of a tv.tool event: {"tool": "..."}. */
    static String toolData(String tool) {
        Map<String, Object> m = new HashMap<>();
        m.put("tool", tool);
        return GSON.toJson(m);
    }

    /** The data of a tv.input switch: {"to": "hdmi1"} or {"to": "kynthos"}. */
    static String inputData(String to) {
        Map<String, Object> m = new HashMap<>();
        m.put("to", to);
        return GSON.toJson(m);
    }

    /** The data of a tv.input rename: {"name": "Set-top box"}; an empty name goes back to "HDMI 1". */
    static String inputNameData(String name) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", TvInputLogic.cleanName(name));
        return GSON.toJson(m);
    }

    /** The data of a board.picture event: {"id": photoId}. */
    static String pictureData(long photoId) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", photoId);
        return GSON.toJson(m);
    }

    /** The data of a photos.show event, or null when the list is empty or longer than the PC accepts. */
    static String wallpaperSetData(String type, String palette, float dim, float blur) {
        Map<String, Object> m = new HashMap<>();
        m.put("type", type != null ? type : "wash");
        m.put("palette", palette != null ? palette : "random");
        m.put("dim", dim);
        m.put("blur", blur);
        return GSON.toJson(m);
    }

    static String wallpaperSetPhotoData(long photoId, float dim, float blur) {
        Map<String, Object> m = new HashMap<>();
        m.put("type", "photo");
        m.put("photoId", photoId);
        m.put("id", photoId);
        m.put("dim", dim);
        m.put("blur", blur);
        return GSON.toJson(m);
    }

    static String wallpaperPhotoData(long photoId, float dim, float blur) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", photoId);
        m.put("dim", dim);
        m.put("blur", blur);
        return GSON.toJson(m);
    }

    static String photosData(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_PHOTOS) return null;
        Map<String, Object> m = new HashMap<>();
        m.put("ids", ids);
        return GSON.toJson(m);
    }

    /** The data of an alarm.set or alarm.preview event. */
    static String alarmSetData(Alarm alarm) {
        if (alarm == null) return "{}";
        com.google.gson.JsonObject o = alarm.toJson();
        o.addProperty("t", String.format(java.util.Locale.US, "%02d:%02d", alarm.t / 60, alarm.t % 60)); // the PC takes HH:MM only
        o.remove("q");
        o.addProperty("sent", System.currentTimeMillis());
        return o.toString();
    }

    /** The data of an alarm action event (delete, snooze, dismiss). */
    static String alarmActionData(long id, String action) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        if (action != null) m.put("action", action);
        m.put("sent", System.currentTimeMillis());
        return GSON.toJson(m);
    }

    /** Plain words for a refusal from the PC (never the server's own text, which can name internals). */
    static String problemFor(int status) {
        switch (status) {
            case 400: return "The TV could not take that.";
            case 403: return "This phone is not allowed to send to the TV.";
            case 404: return "The PC app needs an update before it can send to the TV.";
            case 413: return "That is too big to send to the TV.";
            case 429: return "Sending too fast. Wait a second and try again.";
            default: return status >= 500 ? "The PC had a problem. Try again in a moment." : "Could not send to the TV.";
        }
    }
}
