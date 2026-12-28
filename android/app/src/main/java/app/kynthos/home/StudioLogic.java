package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;

/**
 * The pure rules behind the Wall Studio's pickers and the phone's outcome words (round 67): which date a Reminder
 * shows, whether a layout was edited away from its template, what the snapshot age says, which pictures a slideshow
 * plays, and the input buttons of the TV tab. No Android classes, so all of it is tested on the laptop.
 */
final class StudioLogic {
    static final String[] MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    /** Slideshow intervals the Studio offers, in seconds (the contract's 10, 20, 60, 300). */
    static final int[] EVERY_SECONDS = {10, 20, 60, 300};
    static final String[] EVERY_LABELS = {"10 s", "20 s", "1 min", "5 min"};
    static final int DEFAULT_EVERY = 20;
    /** The suggested name of a new date's input and a note's longest text. */
    static final int NOTE_MAX = KynthosWall.NOTE_MAX;

    private StudioLogic() {}

    // ------------------------------------------------------------ layouts

    /** True when two layouts are the same wall (same JSON), for "did the TV take it". */
    /**
     * The layout after "Undo" on the "Removed: ..." notice: {@code current} when the widget is already back, the layout
     * from before the removal when nothing changed since ({@code current == after}), else today's wall with the widget
     * put back on top.
     */
    static KynthosLayout restoreRemoved(KynthosLayout current, KynthosLayout before, KynthosLayout after, KynthosLayout.Widget w) {
        if (current.find(w.id) != null) return current;
        return current == after ? before : current.add(w);
    }

    static boolean sameLayout(KynthosLayout a, KynthosLayout b) {
        if (a == null || b == null) return a == b;
        return a.toJson().toString().equals(b.toJson().toString());
    }

    /** True when the saved layout is no longer the template of its style: the "Start from" row then says Custom. */
    static boolean isCustom(KynthosLayout saved, String style) {
        if (saved == null) return false;
        return !sameLayout(saved, KynthosLayout.template(KynthosLayout.TEMPLATES.contains(style) ? style : "wall"));
    }

    // ------------------------------------------------------------ the snapshot's age

    /** "just now", "3 min ago", "2 h ago", "3 days ago" for how old the TV's shared state is; "" when never read. */
    static String ageWords(long nowMs, long atMs) {
        if (atMs <= 0) return "";
        long s = Math.max(0, (nowMs - atMs) / 1000);
        if (s < 45) return "just now";
        long min = Math.round(s / 60.0);
        if (min < 60) return min + " min ago";
        long h = Math.round(min / 60.0);
        if (h < 48) return h + " h ago";
        return (h / 24) + " days ago";
    }

    /** The widget moved or resized by the given percents; the layout keeps it on the screen. */
    static KynthosLayout.Widget nudged(KynthosLayout.Widget w, double dx, double dy, double dw, double dh) {
        return w.withBox(w.x + dx, w.y + dy, w.w + dw, w.h + dh);
    }

    // ------------------------------------------------------------ reminders

    /** The date a Reminder widget shows: its own id, or the next one ahead; past ones hide when {@code hidePast}. */
    static KynthosWall.Reminder pickReminder(List<KynthosWall.Reminder> all, JsonElement rem, boolean hidePast, int y, int m, int d) {
        KynthosWall.Reminder next = null;
        KynthosWall.Reminder latestPast = null;
        for (KynthosWall.Reminder r : all) {
            int away = KynthosWall.daysUntil(r, y, m, d);
            if (away >= 0) {
                if (next == null || away < KynthosWall.daysUntil(next, y, m, d)) next = r;
            } else if (latestPast == null || away > KynthosWall.daysUntil(latestPast, y, m, d)) {
                latestPast = r;
            }
        }
        KynthosWall.Reminder fallback = next != null ? next : hidePast ? null : latestPast;
        if (rem == null || !rem.isJsonPrimitive() || !rem.getAsJsonPrimitive().isNumber()) return fallback;
        long id = rem.getAsLong();
        for (KynthosWall.Reminder r : all) {
            if (r.id != id) continue;
            if (hidePast && KynthosWall.daysUntil(r, y, m, d) < 0) return fallback;
            return r;
        }
        return fallback;
    }

    /** The painter's four words for a date: {day, month, title, "in 3 days"}; empty parts for none. */
    static String[] reminderWords(KynthosWall.Reminder r, int y, int m, int d) {
        if (r == null) return new String[]{"", "", "No upcoming dates", ""};
        int away = KynthosWall.daysUntil(r, y, m, d);
        return new String[]{Integer.toString(r.day), MONTHS[Math.max(1, Math.min(12, r.month)) - 1], r.title,
                KynthosWall.countdown(away)};
    }

    /** "25 Dec · in 41 d" or "25 Dec · past" for a date in a list. */
    static String reminderSub(KynthosWall.Reminder r, int y, int m, int d) {
        int away = KynthosWall.daysUntil(r, y, m, d);
        return r.day + " " + MONTHS[Math.max(1, Math.min(12, r.month)) - 1] + " · " + (away >= 0 ? "in " + away + " d" : "past");
    }

    // ------------------------------------------------------------ slideshow

    /** The album refs a slideshow plays: its own choice (still in the album), else the whole album. */
    static List<String> slideRefs(JsonElement pick, List<String> albumRefs) {
        List<String> out = new ArrayList<>();
        if (pick != null && pick.isJsonArray()) {
            for (JsonElement e : pick.getAsJsonArray()) {
                if (e.isJsonPrimitive() && albumRefs.contains(e.getAsString())) out.add(e.getAsString());
            }
        }
        return out.isEmpty() ? new ArrayList<>(albumRefs) : out;
    }

    /** The pick list after one tap: the ref goes in when absent, out when present. */
    static JsonArray togglePick(JsonElement pick, String ref) {
        JsonArray out = new JsonArray();
        boolean found = false;
        if (pick != null && pick.isJsonArray()) {
            for (JsonElement e : pick.getAsJsonArray()) {
                if (e.isJsonPrimitive() && e.getAsString().equals(ref)) found = true;
                else out.add(e);
            }
        }
        if (!found) out.add(new JsonPrimitive(ref));
        return out;
    }

    /** Index into {@link #EVERY_SECONDS} of the nearest interval, for the "Change every" chips. */
    static int everyIndex(int seconds) {
        int best = 0;
        for (int i = 0; i < EVERY_SECONDS.length; i++) {
            if (Math.abs(EVERY_SECONDS[i] - seconds) < Math.abs(EVERY_SECONDS[best] - seconds)) best = i;
        }
        return best;
    }

    // ------------------------------------------------------------ legacy index to list entry

    /** A widget's picture ref: its {@code ref}, else the album photo at the old {@code img} position. */
    static String photoRef(KynthosLayout.Widget w, List<String> albumRefs) {
        String ref = w.str("ref", null);
        if (ref != null) return albumRefs.contains(ref) ? ref : null;
        int i = w.num("img", 0);
        return i >= 0 && i < albumRefs.size() ? albumRefs.get(i) : null;
    }

    /** The sketch id a widget shows: its {@code sk} text, else the sketch at the old numeric position. */
    static String sketchId(KynthosLayout.Widget w, List<String> sketchIds) {
        String id = w.str("sk", null);
        if (id != null) return sketchIds.contains(id) ? id : null;
        int i = w.num("sk", 0);
        return i >= 0 && i < sketchIds.size() ? sketchIds.get(i) : null;
    }

    // ------------------------------------------------------------ the TV tab's input buttons

    /** One button of the TV tab's input switch. */
    static final class InputButton {
        final String id;
        final String label;
        final boolean on;
        /** A small second line under the label (HDMI 1's own name), or "" for none. */
        final String sub;

        InputButton(String id, String label, boolean on) {
            this(id, label, on, "");
        }

        InputButton(String id, String label, boolean on, String sub) {
            this.id = id;
            this.label = label;
            this.on = on;
            this.sub = sub == null ? "" : sub;
        }
    }

    /**
     * The input buttons: Kynthos, HDMI 1 (always "HDMI 1"; its own name rides along as {@code sub}), and HDMI 2 when the TV has a second HDMI input. The one
     * the TV shows is lit. Without any list (an older TV) it is Kynthos and HDMI 1 like before.
     */
    static List<InputButton> inputButtons(StudioSnapshot s) {
        return inputButtons(s, s.hdmi1Name);
    }

    /** As above with {@code hdmi1Name} as HDMI 1's name (a rename the phone just sent and the TV has not confirmed). */
    static List<InputButton> inputButtons(StudioSnapshot s, String hdmi1Name) {
        List<InputButton> out = new ArrayList<>();
        String cur = s.inputId;
        boolean onKynthos = cur.isEmpty() || TvInputLogic.TO_KYNTHOS.equals(cur);
        out.add(new InputButton(TvInputLogic.TO_KYNTHOS, "Kynthos", onKynthos));
        List<String> labels = new ArrayList<>();
        List<Boolean> types = new ArrayList<>();
        for (StudioSnapshot.Input i : s.inputs) {
            labels.add(i.label);
            types.add(i.isHdmi());
        }
        int h1 = TvInputLogic.pickHdmi1(labels, types);
        String hdmi1Id = h1 >= 0 ? s.inputs.get(h1).id : TvInputLogic.TO_HDMI1;
        boolean onHdmi1 = s.inputIsHdmi1 || hdmi1Id.equals(cur) || TvInputLogic.TO_HDMI1.equals(cur);
        if (h1 >= 0 || !s.hasInputs()) {
            out.add(new InputButton(TvInputLogic.TO_HDMI1, TvInputLogic.HDMI1_PLAIN, onHdmi1, TvInputLogic.cleanName(hdmi1Name)));
        }
        for (int i = 0; i < s.inputs.size(); i++) {
            StudioSnapshot.Input in = s.inputs.get(i);
            if (i == h1 || !in.isHdmi()) continue;
            out.add(new InputButton(in.id, in.label, !onHdmi1 && in.id.equals(cur)));
            break;
        }
        return out;
    }

    /** True when the TV has no HDMI input at all (the buttons grey out), only when it listed its inputs. */
    static boolean noHdmi(StudioSnapshot s) {
        if (s.hasHdmi >= 0) return s.hasHdmi == 0;
        if (!s.hasInputs()) return false;
        for (StudioSnapshot.Input i : s.inputs) if (i.isHdmi()) return false;
        return true;
    }

    /** What the card calls the screen: the TV's own name for it, else the input in use, else "Family home". */
    static String screenName(StudioSnapshot s) {
        boolean hdmi1Screen = s.inputIsHdmi1 && (s.screen.equals(TvInputLogic.label(s.hdmi1Name))
                || s.screen.equals(TvInputLogic.HDMI1_PLAIN));
        if (!s.screen.isEmpty() && !hdmi1Screen) return s.screen;
        if (!s.inputId.isEmpty() && !TvInputLogic.TO_KYNTHOS.equals(s.inputId)) {
            return s.inputIsHdmi1 ? TvInputLogic.HDMI1_PLAIN : s.inputLabel.isEmpty() ? s.inputId : s.inputLabel;
        }
        return "Family home";
    }

    /** The label of an input button for a "TV switched to X" notice. */
    static String switchedWords(String label) {
        return "TV switched to " + label + ".";
    }

    // ------------------------------------------------------------ reading the TV's screen and input

    /**
     * What the TV tab knows about the TV's screen and inputs: the wall's {@code tv} object (round 67 TVs share the
     * screen, the current input and the list of inputs there), with the older {@code /tv/state} answer filling what
     * the wall lacks (its screen name, "hdmi1" or "kynthos", the HDMI 1 name). A stale state fills nothing.
     */
    static StudioSnapshot mergeTv(JsonObject wallAnswer, JsonObject stateAnswer, long nowMs) {
        JsonObject wall = wallAnswer != null && wallAnswer.has("wall") && wallAnswer.get("wall").isJsonObject()
                ? wallAnswer.getAsJsonObject("wall").deepCopy() : new JsonObject();
        JsonObject tv = wall.has("tv") && wall.get("tv").isJsonObject() ? wall.getAsJsonObject("tv") : new JsonObject();
        if (!tv.has("screen")) {
            String sc = TvState.screen(stateAnswer, nowMs);
            if (!sc.isEmpty()) tv.addProperty("screen", sc);
        }
        if (!tv.has("input")) {
            String in = TvState.input(stateAnswer, nowMs);
            if (!in.isEmpty()) {
                JsonObject o = new JsonObject();
                o.addProperty("id", in);
                o.addProperty("isHdmi1", TvInputLogic.TO_HDMI1.equals(in));
                tv.add("input", o);
            }
        }
        if (!tv.has("hdmi1Name")) {
            String n = TvState.hdmi1Name(stateAnswer, nowMs);
            if (!n.isEmpty()) tv.addProperty("hdmi1Name", n);
        }
        wall.add("tv", tv);
        return StudioSnapshot.parse(wall);
    }
}
