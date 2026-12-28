package app.kynthos.home;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Round 63 (Play on TV, Move to TV, Play here instead): the two events that hand a game's stream from
 * a phone to the TV and back, sent through the PC's event channel (kynthos-remote tv_channel.rs).
 * Pure: builds and reads the messages and words the start screen shows, so the limits can be tested.
 *
 * {@code stream.start} data: {@code {"app_uuid", "name", "reason": "play"|"move", "from"?}};
 * {@code stream.stop} carries nothing.
 */
final class StreamHandoff {
    static final String STREAM_START = "stream.start";
    static final String STREAM_STOP = "stream.stop";
    static final String REASON_PLAY = "play";
    static final String REASON_MOVE = "move";

    static final int MAX_ID_CHARS = 100;
    static final int MAX_NAME_CHARS = 200;
    static final int MAX_FROM_CHARS = 60;

    /** The words under the game's name on the TV's start screen. */
    static final String LINE_PLAY = "Starting on the PC";
    static final String LINE_MOVE = "Taking over from ";
    static final String LINE_MOVE_UNKNOWN = "Taking over from a phone";

    private StreamHandoff() {}

    /** What a stream.start asks the TV to do. */
    static final class Request {
        final String appUuid;
        final String name;
        final String reason;
        /** The phone's name, or empty. */
        final String from;

        Request(String appUuid, String name, String reason, String from) {
            this.appUuid = appUuid;
            this.name = name;
            this.reason = reason;
            this.from = from;
        }

        boolean isMove() {
            return REASON_MOVE.equals(reason);
        }
    }

    /** The data of a stream.start, or null when the game or the reason is missing (the PC would refuse it). */
    static String startData(String appUuid, String gameName, String reason, String phoneName) {
        String id = TvEvent.cleanText(appUuid, MAX_ID_CHARS);
        String name = TvEvent.cleanText(KynthosText.cleanTitle(gameName), MAX_NAME_CHARS);
        if (id.isEmpty() || name.isEmpty() || !isReason(reason)) return null;
        JsonObject d = new JsonObject();
        d.addProperty("app_uuid", id);
        d.addProperty("name", name);
        d.addProperty("reason", reason);
        String from = TvEvent.cleanText(phoneName, MAX_FROM_CHARS);
        if (!from.isEmpty()) d.addProperty("from", from);
        return d.toString();
    }

    private static boolean isReason(String reason) {
        return REASON_PLAY.equals(reason) || REASON_MOVE.equals(reason);
    }

    /** Reads a stream.start on the TV (checked again whatever the PC did); null when it cannot be acted on. */
    static Request parse(JsonObject data) {
        String id = text(data, "app_uuid", MAX_ID_CHARS);
        String name = text(data, "name", MAX_NAME_CHARS);
        String reason = text(data, "reason", MAX_ID_CHARS);
        if (id == null || name == null || reason == null || !isReason(reason)) return null;
        String from = text(data, "from", MAX_FROM_CHARS);
        return new Request(id, name, reason, from == null ? "" : from);
    }

    private static String text(JsonObject data, String key, int max) {
        try {
            JsonElement v = data == null ? null : data.get(key);
            if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) return null;
            return TvEventsLogic.capText(v.getAsString(), max);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "Starting on the PC" for Play on TV; "Taking over from Sam's phone" for Move to TV. */
    static String startLine(Request r) {
        if (!r.isMove()) return LINE_PLAY;
        return r.from.isEmpty() ? LINE_MOVE_UNKNOWN : LINE_MOVE + r.from;
    }

    /** The small caption the TV could show: what is happening now. */
    static String caption(Request r) {
        return r.isMove() ? "Picking up the stream" : "Starting";
    }
}
