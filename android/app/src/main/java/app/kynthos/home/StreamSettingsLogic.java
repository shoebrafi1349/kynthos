package app.kynthos.home;

import app.kynthos.home.StreamPlan.Preset;

/**
 * Round 89 option C: the pure words and rules of the Stream settings screen inside the stream panel. The values
 * themselves come from the existing resolver and choice store; this only decides what to say and when.
 */
final class StreamSettingsLogic {
    /** The five profile choices in the order the control shows them. */
    static final Preset[] ORDER = {Preset.VERY_GOOD, Preset.GOOD, Preset.OK, Preset.POOR, Preset.VERY_POOR};
    static final String[] LABELS = {"Very good", "Good", "OK", "Poor", "Very poor"};

    static final String LEAVE_TITLE = "Leave the stream?";
    static final String KEEP = "Keep playing";
    static final String OPEN_SETTINGS = "Open settings";

    private StreamSettingsLogic() {}

    /** The profiles to show for a screen: the TV is never on the PC's hotspot, so it has no Very good. */
    static Preset[] orderFor(ScreenType.Type screen) {
        return screen == ScreenType.Type.TV ? java.util.Arrays.copyOfRange(ORDER, 1, ORDER.length) : ORDER;
    }

    /** Share of the row a choice gets, so the two-word names fit beside the short ones. */
    static float weight(int index) {
        return LABELS[index].indexOf(' ') > 0 ? 1.6f : 1f;
    }

    static int indexOf(Preset p) {
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == p) return i;
        return 1;
    }

    static String label(Preset p) {
        return LABELS[indexOf(p)];
    }

    /** The line under the control: shows each profile's real step. */
    static String valuesLine(Preset p, StreamPlan.Step step) {
        if (step == null) return "";
        String size = step.height >= StreamPlan.FOUR_K ? "4K" : step.sizeLabel().replace("Native ", "");
        return size + " · " + step.fps + " · " + mbps(step.kbps) + " Mb/s";
    }

    private static String mbps(int kbps) {
        float m = kbps / 1000f;
        return m == Math.rint(m) ? String.valueOf((int) m) : String.format(java.util.Locale.US, "%.1f", m);
    }

    /** "Smooth is used from the next start." */
    static String pendingNote(Preset chosen) {
        return label(chosen) + " is used from the next start.";
    }

    /**
     * Whether the note with Reconnect now and Later shows: the choice differs from what the running stream started
     * with, and Later was not pressed for this choice.
     */
    static boolean pendingShown(Preset startedWith, Preset chosen, boolean laterPressed) {
        return startedWith != null && chosen != startedWith && !laterPressed;
    }

    /** "<game> keeps running on the laptop and Resume brings you back." */
    static String leaveMessage(String game) {
        String name = game == null || game.trim().isEmpty() ? "The game" : game.trim();
        return "Settings open outside the stream, so the stream ends. " + name
                + " keeps running on the PC and Resume brings you back.";
    }

    /** The sentence under Battery saver. */
    static String batteryLine(int thresholdPercent) {
        return "lighter picture below " + thresholdPercent + "%";
    }
}
