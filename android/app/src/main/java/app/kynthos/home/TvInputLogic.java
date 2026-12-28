package app.kynthos.home;

import java.util.List;
import java.util.Locale;

/**
 * The pure rules for the TV's input switch (round 66): the names, which of the TV's inputs is "HDMI 1", what the
 * label says, and when the TV stops thinking it is on HDMI. No Android classes, so it is unit tested on the laptop.
 */
final class TvInputLogic {
    /** The plain name of the first HDMI input. */
    static final String HDMI1_PLAIN = "HDMI 1";
    /** tv.input {"to": ...} targets. */
    static final String TO_HDMI1 = "hdmi1";
    static final String TO_KYNTHOS = "kynthos";
    /** Longest custom name for HDMI 1, in characters (the PC allows the same). */
    static final int NAME_MAX = 24;
    /** The names the phone offers for HDMI 1 (the prototype's list). */
    static final String[] SUGGESTED_NAMES = {"HDMI 1", "PlayStation", "Laptop", "Fire Stick"};
    /** After switching to HDMI, windows that come to the front for this long are the tuner's own, not the user leaving. */
    static final long LEAVE_GRACE_MS = 4_000;
    /** How long the "<name> · HDMI 1" label stays up. */
    static final int LABEL_MS = 2_000;

    private TvInputLogic() {}

    /** A name for HDMI 1: control characters out, trimmed, at most {@link #NAME_MAX} characters; "" for the plain name. */
    static String cleanName(String raw) {
        if (raw == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < raw.length() && b.codePointCount(0, b.length()) < NAME_MAX; ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isISOControl(cp)) b.appendCodePoint(cp);
        }
        String s = b.toString().trim();
        return s.equalsIgnoreCase(HDMI1_PLAIN) ? "" : s;
    }

    /** What the tile and the switch call HDMI 1: its custom name, else "HDMI 1". */
    static String label(String name) {
        String n = cleanName(name);
        return n.isEmpty() ? HDMI1_PLAIN : n;
    }

    /** The label shown on the TV for 2 seconds after switching: "HDMI 1", or "Set-top box · HDMI 1". */
    static String osdText(String name) {
        String n = cleanName(name);
        return n.isEmpty() ? HDMI1_PLAIN : n + " · " + HDMI1_PLAIN;
    }

    /** True for a tv.input target the TV acts on. */
    static boolean isTarget(String to) {
        return TO_HDMI1.equals(to) || TO_KYNTHOS.equals(to);
    }

    /**
     * The index of the TV's "HDMI 1" among its visible pass-through inputs, or -1 when it has no HDMI input.
     * A label that reads "HDMI 1" wins; else the first input that is HDMI by type, else the first label that says HDMI.
     */
    static int pickHdmi1(List<String> labels, List<Boolean> isHdmiType) {
        for (int i = 0; i < labels.size(); i++) {
            String l = labels.get(i) == null ? "" : labels.get(i).toLowerCase(Locale.ROOT).replace(" ", "");
            if (l.equals("hdmi1") || l.startsWith("hdmi1")) return i;
        }
        for (int i = 0; i < labels.size(); i++) {
            if (i < isHdmiType.size() && Boolean.TRUE.equals(isHdmiType.get(i))) return i;
        }
        for (int i = 0; i < labels.size(); i++) {
            String l = labels.get(i) == null ? "" : labels.get(i).toLowerCase(Locale.ROOT);
            if (l.contains("hdmi")) return i;
        }
        return -1;
    }

    /**
     * Whether the TV still counts as being on HDMI after a window came to the front. The Kynthos home always ends it;
     * another app ends it only after the grace period (the tuner's own windows come up right after the switch).
     */
    static boolean stillOnHdmi(boolean onHdmi, long switchedAtMs, long nowMs, boolean isKynthos, boolean isSystem) {
        if (!onHdmi) return false;
        if (isSystem) return true;
        if (isKynthos) return nowMs - switchedAtMs <= 500;
        return nowMs - switchedAtMs <= LEAVE_GRACE_MS;
    }

    /** "hdmi1" or "kynthos" for the state the TV shares. */
    static String stateValue(boolean onHdmi) {
        return onHdmi ? TO_HDMI1 : TO_KYNTHOS;
    }

    /** Where the quick panel's focus starts: on the tile that switches away from the current input. */
    static int startTile(boolean onHdmi) {
        return onHdmi ? 0 : 1;
    }
}
