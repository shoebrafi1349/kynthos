package app.kynthos.home;

/**
 * Round 88: what the Play tab says about the laptop, as one pure mapping from what the phone knows to a state with
 * its words, its colour and its fix. No Android types, so it is unit tested. The island, the ring, the hero's
 * button and the "Can I stream right now?" sheet all read the same {@link Info}.
 */
final class LaptopStatus {
    enum State { WAKING, READY, ASLEEP, HOST_STUCK, OFF, PLAYING_HERE, ON_TV, OTHER_DEVICE }

    enum Tone { OK, WARN, BAD }

    /** Who holds the stream now. */
    enum Holder { NONE, THIS_PHONE, TV, OTHER }

    /** What a fix button does. */
    enum Fix {
        WAKE("Wake the PC", "Wake and play"),
        CHECK_AGAIN("Check again", "Check again"),
        RESUME("Resume", "Resume"),
        STOP_ON_TV("Stop on the TV", "Stop on TV"),
        TAKE_OVER("Take over", "Take over");

        /** The label on the island card and in the sheet. */
        final String label;
        /** The label on the hero's main button. */
        final String heroLabel;

        Fix(String label, String heroLabel) {
            this.label = label;
            this.heroLabel = heroLabel;
        }
    }

    /** Everything one state shows. */
    static final class Info {
        final State state;
        final Tone tone;
        /** The short words in the island pill ("Ready · Wi-Fi · 6 ms"). */
        final String island;
        final String title;
        final String detail;
        /** The route word ("Cable", "Wi-Fi", "Away") or "" when unknown. */
        final String route;
        /** The milliseconds the laptop took to answer, or null when not measured. */
        final Integer ms;
        /** What the fix button does, or null when nothing needs fixing. */
        final Fix fix;

        Info(State state, Tone tone, String island, String title, String detail, String route, Integer ms, Fix fix) {
            this.state = state;
            this.tone = tone;
            this.island = island;
            this.title = title;
            this.detail = detail;
            this.route = route == null ? "" : route;
            this.ms = ms;
            this.fix = fix;
        }
    }

    private LaptopStatus() {}

    /** Who holds the stream: nothing, this phone, the paired TV, or another device. */
    static Holder holder(boolean hasSession, boolean connected, String device, String thisPhone, boolean tvMarked) {
        if (tvMarked) return Holder.TV;
        if (!hasSession || !connected) return Holder.NONE;
        if (device == null || device.trim().isEmpty() || device.trim().equalsIgnoreCase(thisPhone == null ? "" : thisPhone.trim())) {
            return Holder.THIS_PHONE;
        }
        return Holder.OTHER;
    }

    /**
     * The state. {@code hostAnswering} is null when the laptop has not said (it counts as answering).
     * A running game with nobody connected is the laptop's own business: it is READY, not "in use".
     */
    static State state(boolean waking, boolean pcAnswered, boolean canWake, Boolean hostAnswering, Holder holder) {
        if (waking) return State.WAKING;
        if (!pcAnswered) return canWake ? State.ASLEEP : State.OFF;
        if (holder == Holder.THIS_PHONE) return State.PLAYING_HERE;
        if (holder == Holder.TV) return State.ON_TV;
        if (holder == Holder.OTHER) return State.OTHER_DEVICE;
        if (hostAnswering != null && !hostAnswering) return State.HOST_STUCK;
        return State.READY;
    }

    /** The route word from what the network says. */
    static String route(boolean onHomeNetwork, boolean ethernet) {
        if (!onHomeNetwork) return "Away";
        return ethernet ? "Cable" : "Wi-Fi";
    }

    /** The words for a state. {@code otherName} is the other device's name; {@code ms} may be null. */
    static Info describe(State state, String route, Integer ms, String otherName) {
        String r = route == null ? "" : route;
        String quality = r.isEmpty() ? "" : ms == null ? r : r + " · " + ms + " ms";
        switch (state) {
            case WAKING:
                return new Info(state, Tone.WARN, "Waking", "Waking your PC", "About 20 seconds", r, ms, null);
            case ASLEEP:
                return new Info(state, Tone.WARN, "Asleep", "PC is asleep", "Kynthos wakes it in about 20 seconds", r, ms, Fix.WAKE);
            case HOST_STUCK:
                return new Info(state, Tone.WARN, "Host stuck", "Streaming host is stuck",
                        "The PC is awake but the streaming part is not answering", r, ms, Fix.CHECK_AGAIN);
            case OFF:
                return new Info(state, Tone.BAD, "Offline", "Can't reach your PC", "Check it has power and is on Wi-Fi", r, ms,
                        Fix.CHECK_AGAIN);
            case PLAYING_HERE:
                return new Info(state, Tone.OK, "Playing", "Playing on this phone", quality.isEmpty() ? "Streaming now" : quality, r, ms,
                        Fix.RESUME);
            case ON_TV:
                return new Info(state, Tone.OK, "On TV", "Playing on the TV", quality.isEmpty() ? "Streaming now" : quality, r, ms,
                        Fix.STOP_ON_TV);
            case OTHER_DEVICE:
                String who = otherName == null || otherName.trim().isEmpty() ? "Another device" : otherName.trim();
                return new Info(state, Tone.WARN, "In use", who + " is streaming", "Only one device can play at a time", r, ms,
                        Fix.TAKE_OVER);
            default:
                // The green dot means ready, so the word itself is left out ("Wi-Fi · 6 ms").
                String label = quality.isEmpty() ? "PC" : quality;
                return new Info(state, Tone.OK, label, "Your PC",
                        ms == null ? "Awake and ready" : "Awake, " + ms + " ms away", r, ms, null);
        }
    }
}
