package app.kynthos.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * A macro (round-9-stream-tools.html, frame 8): an ordered list of key presses with delays, sent by
 * one tap on one button. Plain data, so the timing is testable without a device. Keys are Windows
 * virtual keys, as everywhere in the stream tools.
 */
final class KynthosMacro {
    static final int MAX_STEPS = 16;
    static final int MAX_KEYS_PER_STEP = 4;
    static final int MIN_HOLD_MS = 10;
    static final int MAX_HOLD_MS = 2_000;
    static final int MAX_DELAY_MS = 5_000;
    static final int DEFAULT_HOLD_MS = 60;
    static final int DEFAULT_DELAY_MS = 80;

    /** The hold and wait times the macro editor's - and + buttons step through, in milliseconds. */
    static final int[] HOLD_CHOICES_MS = {10, 20, 40, 60, 80, 100, 150, 200, 300, 500, 750, 1000, 1500, 2000};
    static final int[] DELAY_CHOICES_MS = {0, 20, 40, 60, 80, 100, 150, 200, 300, 400, 500, 750, 1000, 1500, 2000, 3000, 5000};

    private KynthosMacro() {}

    /** The next value after (or before) {@code current} in {@code choices}; the ends stay put, and a value between two choices moves to the nearer side. */
    static int nudge(int[] choices, int current, boolean up) {
        if (up) {
            for (int c : choices) {
                if (c > current) return c;
            }
            return choices[choices.length - 1];
        }
        for (int i = choices.length - 1; i >= 0; i--) {
            if (choices[i] < current) return choices[i];
        }
        return choices[0];
    }

    static List<Step> append(List<Step> steps, Step step) {
        List<Step> out = new ArrayList<>(steps);
        if (out.size() < MAX_STEPS) out.add(step);
        return out;
    }

    static List<Step> replaceAt(List<Step> steps, int index, Step step) {
        List<Step> out = new ArrayList<>(steps);
        if (index >= 0 && index < out.size()) out.set(index, step);
        return out;
    }

    static List<Step> removeAt(List<Step> steps, int index) {
        List<Step> out = new ArrayList<>(steps);
        if (index >= 0 && index < out.size()) out.remove(index);
        return out;
    }

    /** Moves step {@code index} one place earlier. */
    static List<Step> moveUp(List<Step> steps, int index) {
        List<Step> out = new ArrayList<>(steps);
        if (index > 0 && index < out.size()) Collections.swap(out, index, index - 1);
        return out;
    }

    /** One press: {@code keys} go down in order, stay {@code holdMs}, come up in reverse, then {@code delayMs} passes. */
    static final class Step {
        final short[] keys;
        final int holdMs;
        final int delayMs;

        Step(short[] keys, int holdMs, int delayMs) {
            this.keys = limitKeys(keys);
            this.holdMs = clamp(holdMs, MIN_HOLD_MS, MAX_HOLD_MS);
            this.delayMs = clamp(delayMs, 0, MAX_DELAY_MS);
        }

        static Step of(int... vks) {
            short[] keys = new short[vks.length];
            for (int i = 0; i < vks.length; i++) keys[i] = (short) vks[i];
            return new Step(keys, DEFAULT_HOLD_MS, DEFAULT_DELAY_MS);
        }

        Step withDelay(int ms) {
            return new Step(keys, holdMs, ms);
        }

        Step withHold(int ms) {
            return new Step(keys, ms, delayMs);
        }

        JSONObject toJson() throws JSONException {
            JSONArray k = new JSONArray();
            for (short key : keys) k.put((int) key);
            return new JSONObject().put("keys", k).put("hold", holdMs).put("delay", delayMs);
        }

        static Step fromJson(JSONObject o) {
            JSONArray k = o.optJSONArray("keys");
            short[] keys = new short[k == null ? 0 : k.length()];
            for (int i = 0; i < keys.length; i++) keys[i] = (short) k.optInt(i, 0);
            return new Step(keys, o.optInt("hold", DEFAULT_HOLD_MS), o.optInt("delay", DEFAULT_DELAY_MS));
        }
    }

    /** One key going down or up, {@code atMs} after the macro started. */
    static final class Event {
        final long atMs;
        final short key;
        final boolean down;

        Event(long atMs, short key, boolean down) {
            this.atMs = atMs;
            this.key = key;
            this.down = down;
        }
    }

    /** Every key event of the macro, in the order and at the times they must happen. */
    static List<Event> timeline(List<Step> steps) {
        List<Event> out = new ArrayList<>();
        long t = 0;
        for (Step s : steps) {
            for (short key : s.keys) out.add(new Event(t, key, true));
            for (int i = s.keys.length - 1; i >= 0; i--) out.add(new Event(t + s.holdMs, s.keys[i], false));
            t += (long) s.holdMs + s.delayMs;
        }
        // Stable: events at the same instant keep their order (releases of one step, then the next press).
        Collections.sort(out, Comparator.comparingLong(e -> e.atMs));
        return out;
    }

    /** When the last key of the macro is up. */
    static long totalMs(List<Step> steps) {
        List<Event> events = timeline(steps);
        return events.isEmpty() ? 0 : events.get(events.size() - 1).atMs;
    }

    /** A short label for a macro button's list of steps, such as "Q, E+F". */
    static String summary(List<Step> steps, KeyNames names) {
        StringBuilder b = new StringBuilder();
        for (Step s : steps) {
            if (b.length() > 0) b.append(", ");
            for (int i = 0; i < s.keys.length; i++) {
                if (i > 0) b.append('+');
                b.append(names.name(s.keys[i]));
            }
        }
        return b.toString();
    }

    /** The short name written on a macro's button: its first step, and how many more follow ("Q +2"). */
    static String label(List<Step> steps, KeyNames names) {
        if (steps.isEmpty()) return "Macro";
        String first = summary(steps.subList(0, 1), names);
        return steps.size() > 1 ? first + " +" + (steps.size() - 1) : first;
    }

    interface KeyNames {
        String name(short vk);
    }

    static JSONArray toJson(List<Step> steps) throws JSONException {
        JSONArray a = new JSONArray();
        for (Step s : steps) a.put(s.toJson());
        return a;
    }

    /** Steps from a saved array; an unreadable or empty step is skipped. */
    static List<Step> fromJson(JSONArray a) {
        List<Step> steps = new ArrayList<>();
        if (a == null) return steps;
        for (int i = 0; i < a.length() && steps.size() < MAX_STEPS; i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Step s = Step.fromJson(o);
            if (s.keys.length > 0) steps.add(s);
        }
        return steps;
    }

    private static short[] limitKeys(short[] keys) {
        int n = Math.min(keys.length, MAX_KEYS_PER_STEP);
        short[] out = new short[n];
        System.arraycopy(keys, 0, out, 0, n);
        return out;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
