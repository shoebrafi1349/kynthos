package app.kynthos.home;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Round 62, end of a row: Kynthos on the TV tells the phone its D-pad could not move (POST /tv/edge,
 * read back with GET /tv/edge?after=n, see kynthos-remote/src/tv_channel.rs), and the phone
 * plays the bump. Pure rules, kept apart from Android so they can be tested.
 */
final class RemoteEdgeLogic {
    static final String KIND = "remote.edge";
    /** The PC drops an edge older than this; the phone ignores one it hears of later. */
    static final long POLL_GAP_MS = 400;
    static final long BACKOFF_FIRST_MS = 3_000;
    static final long BACKOFF_MAX_MS = 60_000;

    enum Dir { UP, DOWN, LEFT, RIGHT }

    /** One bump: the PC's counter and the way the TV could not go. */
    static final class Edge {
        final long seq;
        final Dir dir;

        Edge(long seq, Dir dir) {
            this.seq = seq;
            this.dir = dir;
        }
    }

    private RemoteEdgeLogic() {}

    /** The edge in the PC's answer, or null when the answer holds none (a quiet poll) or cannot be read. */
    static Edge parse(String json) {
        if (json == null) return null;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) return null;
            JsonObject o = root.getAsJsonObject();
            if (!o.has("kind") || !o.get("kind").isJsonPrimitive() || !KIND.equals(o.get("kind").getAsString())) return null;
            Dir dir = dirOf(o.has("dir") && o.get("dir").isJsonPrimitive() ? o.get("dir").getAsString() : null);
            if (dir == null) return null;
            return new Edge(o.get("seq").getAsLong(), dir);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The counter to ask with next: the highest seen, or the PC's own counter from a quiet answer. */
    static long nextCursor(long cursor, String json) {
        if (json == null) return cursor;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject() || !root.getAsJsonObject().has("seq")) return cursor;
            return root.getAsJsonObject().get("seq").getAsLong();
        } catch (RuntimeException e) {
            return cursor;
        }
    }

    static Dir dirOf(String name) {
        if (name == null) return null;
        switch (name) {
            case "up": return Dir.UP;
            case "down": return Dir.DOWN;
            case "left": return Dir.LEFT;
            case "right": return Dir.RIGHT;
            default: return null;
        }
    }

    /** The word the PC takes for an arrow key, or null for any other key. */
    static String nameOfKey(int keyCode) {
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_DPAD_UP: return "up";
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            default: return null;
        }
    }

    /** Doubles the wait after a failure, from 3 s up to a minute. */
    static long backoff(long previousMs) {
        return previousMs <= 0 ? BACKOFF_FIRST_MS : Math.min(BACKOFF_MAX_MS, previousMs * 2);
    }

    /** Pixels the pad nudges, as {x, y}, toward the edge it hit. */
    static int[] nudge(Dir dir, int distancePx) {
        switch (dir) {
            case UP: return new int[]{0, -distancePx};
            case DOWN: return new int[]{0, distancePx};
            case LEFT: return new int[]{-distancePx, 0};
            default: return new int[]{distancePx, 0};
        }
    }
}