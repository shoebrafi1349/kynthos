package app.kynthos.home;

/**
 * What the Play tab says and offers about something that runs on the PC, so it can be quit without going back into
 * the stream. Pure, so it is tested.
 */
final class LeftRunning {
    enum Kind {
        /** Nothing runs, or it is not this. */
        NONE,
        /** This phone is connected to it. */
        HERE,
        /** The TV plays it. */
        ON_TV,
        /** Another device is connected to it. */
        OTHER_DEVICE,
        /** It runs on the PC and nobody is connected. */
        LEFT
    }

    private static final long MINUTE = 60_000L;

    private LeftRunning() {}

    static Kind kind(boolean running, boolean pcAnswered, LaptopStatus.Holder held) {
        if (!running || !pcAnswered) return Kind.NONE;
        switch (held) {
            case THIS_PHONE: return Kind.HERE;
            case TV: return Kind.ON_TV;
            case OTHER: return Kind.OTHER_DEVICE;
            default: return Kind.LEFT;
        }
    }

    /** The chip on the picture, or null. */
    static String chip(Kind kind) {
        switch (kind) {
            case HERE: return "Playing on this phone";
            case ON_TV: return "Playing on the TV";
            case OTHER_DEVICE: return "Playing on another device";
            case LEFT: return "Still running on the PC";
            default: return null;
        }
    }

    /** "You left the stream 12 minutes ago.", or without the time when this phone does not know it ({@code leftAt} 0). */
    static String leftLine(long leftAt, long now) {
        if (leftAt <= 0 || leftAt > now) return "Nobody is connected to it";
        long min = (now - leftAt) / MINUTE;
        if (min < 1) return "You left the stream just now";
        if (min < 60) return "You left the stream " + count(min, "minute") + " ago";
        if (min < 24 * 60) return "You left the stream " + count(min / 60, "hour") + " ago";
        return "You left the stream " + count(min / (24 * 60), "day") + " ago";
    }

    private static String count(long n, String unit) {
        return n + " " + unit + (n == 1 ? "" : "s");
    }

    // ---- the card for the desktop, or a program that is not in the library

    static String cardTitle(boolean desktop, String name) {
        return desktop ? "The desktop is still open" : GameRunning.stillRunning(name);
    }

    static String resumeLabel(boolean desktop) {
        return desktop ? "Back to desktop" : "Resume";
    }

    static String quitLabel(boolean desktop) {
        return desktop ? "End desktop" : "Quit";
    }

    // ---- the question and the answer

    static String confirmTitle(boolean desktop, String name) {
        return desktop ? GameRunning.streamQuitTitle(true) : "Quit " + name(name) + "?";
    }

    static String confirmBody(boolean desktop, String name, Kind kind) {
        if (desktop) return GameRunning.streamQuitBody(true);
        String who = kind == Kind.OTHER_DEVICE ? " Someone may be playing it on another device." : "";
        return GameRunning.quitBody(name) + who;
    }

    static String confirmYes(boolean desktop) {
        return desktop ? "End desktop" : "Quit it";
    }

    static String done(boolean desktop, String name) {
        return desktop ? "Desktop ended" : "Closed " + name(name) + " on the PC";
    }

    private static String name(String name) {
        return name == null || name.trim().isEmpty() ? "the game" : name.trim();
    }
}
