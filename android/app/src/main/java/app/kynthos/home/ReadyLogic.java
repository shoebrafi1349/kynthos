package app.kynthos.home;

import java.util.Locale;

/**
 * Ready check (round 128): what the measured facts mean, in words a family member understands, and the one fix
 * to offer. Pure, so the thresholds, the wording and which fix wins are unit tested. Nothing here claims a cause
 * that was not measured, and nothing here ever blocks Play.
 */
final class ReadyLogic {
    /** A Wi-Fi signal this low or lower is weak (about -67 dBm is the usual floor for reliable video). */
    static final int WEAK_RSSI_DBM = -70;
    /** Replies slower than this are a delay a person feels (the stream's own "Poor" line, StreamVerdict). */
    static final int SLOW_PING_MS = 60;
    /** Of the five probe calls, this many lost is unsteady; one alone can be chance. */
    static final int LOST_CALLS = 2;

    private static final String CANNOT_CHECK = "Cannot check yet";
    private static final String NOT_CHECKED = "Not checked";

    /** What the phone or TV is connected through. A counted (metered) Wi-Fi is told apart by {@link Facts#metered}. */
    enum Link { NONE, WIFI, CABLE, MOBILE }

    /** What the PC did when asked. ERROR: it answered, but not usefully. */
    enum Pc { ANSWERED, SILENT, ERROR }

    enum Tone { OK, WARN, BAD }

    /** The one suggested fix. PLAY means nothing needs fixing. */
    enum Fix {
        PLAY("Play now"),
        WAKE("Wake the PC"),
        SWITCH_5G("Switch to 5 GHz: how"),
        MOVE_CLOSER("Get a stronger signal: how"),
        LIGHTER("Use a lighter picture"),
        CHECK_AGAIN("Check again");

        final String label;

        Fix(String label) {
            this.label = label;
        }
    }

    /** Everything that was measured or read. The defaults mean "not known". */
    static final class Facts {
        Link link = Link.WIFI;
        /** The connection counts data (mobile data, or a Wi-Fi Android marks as metered). */
        boolean metered;
        /** Not on the PC's home network. */
        boolean away;
        /** Wi-Fi signal in dBm, or null when not known. */
        Integer rssi;
        /** Wi-Fi frequency in MHz, or 0 when not known. */
        int mhz;
        Pc pc = Pc.ANSWERED;
        /** The PC did not answer, but this device knows how to wake it from here. */
        boolean canWake;
        /** The streaming part of the PC answered; null when not known. */
        Boolean hostAnswering;
        /** Another screen is streaming from the PC right now. */
        boolean busy;
        /** Median reply time of the probe calls in ms, or -1 when not measured. */
        int pingMs = -1;
        int lostCalls;
        /** A speed sample was asked for. */
        boolean speedTried;
        /** Measured speed in kb/s, or -1. */
        int speedKbps = -1;
        /** The PC app is too old to run a speed sample. */
        boolean speedUnsupported;
        /** The bitrate the stream would start with. */
        int neededKbps;
        /** The bitrate after "Use a lighter picture", or -1 when that is not on offer. */
        int lighterKbps = -1;
    }

    /** One line of the check sheet. */
    static final class Row {
        final String key;
        final Tone tone;
        final String result;
        final String detail;

        Row(String key, Tone tone, String result, String detail) {
            this.key = key;
            this.tone = tone;
            this.result = result;
            this.detail = detail;
        }
    }

    static final class Verdict {
        final Tone tone;
        /** The line under Play. */
        final String line;
        final Fix fix;
        final Row connection;
        final Row pc;
        final Row picture;

        Verdict(Tone tone, String line, Fix fix, Row connection, Row pc, Row picture) {
            this.tone = tone;
            this.line = line;
            this.fix = fix;
            this.connection = connection;
            this.pc = pc;
            this.picture = picture;
        }

        /** A second button next to the main fix: the lighter picture, when the main fix is a how-to. */
        boolean offersLighter(Facts f) {
            return f.lighterKbps > 0 && (fix == Fix.SWITCH_5G || fix == Fix.MOVE_CLOSER);
        }

        /** The one sentence the TV shows. */
        String sentence() {
            if (connection.tone == Tone.BAD) return connection.detail;
            // When the picture could not be looked at, or is fine, what is wrong with the PC or the link says more.
            boolean unchecked = CANNOT_CHECK.equals(picture.result) || NOT_CHECKED.equals(picture.result);
            return unchecked || (picture.tone == Tone.OK && pc.tone != Tone.OK) ? pc.detail : picture.detail;
        }
    }

    private ReadyLogic() {}

    static boolean weakSignal(Facts f) {
        return f.link == Link.WIFI && f.rssi != null && f.rssi <= WEAK_RSSI_DBM;
    }

    /** True when the measured speed leaves less than the stream plan's own headroom (StreamPlan.LINK_SHARE). */
    static boolean tooSlow(Facts f) {
        return f.speedKbps > 0 && f.neededKbps > 0 && f.neededKbps > f.speedKbps * StreamPlan.LINK_SHARE;
    }

    static boolean unsteady(Facts f) {
        return f.lostCalls >= LOST_CALLS || f.pingMs > SLOW_PING_MS;
    }

    /** Data used in an hour at {@code kbps}, as words: "about 2 GB an hour". */
    static String dataPerHour(int kbps) {
        double gb = kbps * 3600.0 / 8.0 / 1_000_000.0;
        if (gb < 0.95) return "less than 1 GB an hour";
        return "about " + Math.round(gb) + " GB an hour";
    }

    /** Speed in kb/s from bytes read in {@code millis}; -1 when nothing usable arrived. */
    static int kbps(long bytes, long millis) {
        if (bytes <= 0) return -1;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1, bytes * 8 / Math.max(1, millis)));
    }

    private static String mbps(int kbps) {
        return kbps < 10_000 ? String.format(Locale.US, "%.1f Mb/s", kbps / 1000f) : Math.round(kbps / 1000f) + " Mb/s";
    }

    static Verdict decide(Facts f) {
        Row conn = connection(f);
        if (f.link == Link.NONE) {
            return new Verdict(Tone.BAD, "No Wi-Fi or mobile data", Fix.CHECK_AGAIN, conn,
                    new Row("The PC", Tone.BAD, "Cannot check yet", "Needs a connection first."), waiting());
        }
        if (f.pc == Pc.ERROR) {
            return new Verdict(Tone.WARN, "Could not check", Fix.CHECK_AGAIN, conn,
                    new Row("The PC", Tone.WARN, "Could not check", "Your PC answered, but not in a way Kynthos could read."), waiting());
        }
        if (f.pc == Pc.SILENT) {
            if (f.canWake) {
                return new Verdict(Tone.WARN, "Your PC may be asleep", Fix.WAKE, conn,
                        new Row("The PC", Tone.WARN, "Not answering", "It may be asleep. Kynthos can try to wake it."), waiting());
            }
            return new Verdict(Tone.BAD, "Your PC was not found", Fix.CHECK_AGAIN, conn,
                    new Row("The PC", Tone.BAD, "Not found", "Check that your PC is turned on and Kynthos is open."), waiting());
        }
        if (Boolean.FALSE.equals(f.hostAnswering)) {
            return new Verdict(Tone.BAD, "Your PC is not ready to stream", Fix.CHECK_AGAIN, conn,
                    new Row("The PC", Tone.BAD, "Streaming not answering", "Your PC is on, but its streaming part is not answering."),
                    waiting());
        }
        Row pc = new Row("The PC", Tone.OK, "Awake", "Your PC answered and is ready.");
        if (f.busy) {
            return new Verdict(Tone.WARN, "Another screen is playing", Fix.CHECK_AGAIN, conn,
                    new Row("The PC", Tone.WARN, "In use", "Another screen is playing from your PC now."),
                    new Row("The picture you will get", Tone.WARN, NOT_CHECKED, "The check does not run while someone is playing."));
        }
        if (unsteady(f)) {
            pc = new Row("The PC", Tone.WARN, "Slow to answer", f.lostCalls >= LOST_CALLS
                    ? "Some messages to your PC got lost on the way."
                    : "Replies take " + f.pingMs + " ms, so controls may feel late.");
        }
        boolean lighter = f.lighterKbps > 0;
        if (f.metered) {
            String use = dataPerHour(f.neededKbps);
            String what = f.link == Link.MOBILE ? "On mobile data" : "This Wi-Fi counts data";
            String detail = "Playing uses " + use + " of your data." + (lighter ? " A lighter picture uses " + dataPerHour(f.lighterKbps) + "." : "")
                    + " Speed was not tested, to save data.";
            return new Verdict(Tone.WARN, what + " (" + use + ")", lighter ? Fix.LIGHTER : Fix.PLAY, conn, pc,
                    new Row("The picture you will get", Tone.WARN, "Uses your data", detail));
        }
        boolean slow = tooSlow(f);
        if (weakSignal(f)) {
            String detail = slow ? "The picture may pause or blur: " + mbps(f.speedKbps) + " measured, " + mbps(f.neededKbps) + " picture."
                    : "The signal is weak, so the picture may pause.";
            return new Verdict(Tone.WARN, "Wi-Fi is weak here", Fix.MOVE_CLOSER, conn, pc,
                    new Row("The picture you will get", Tone.WARN, "May pause or blur", detail));
        }
        if (slow) {
            // 5 GHz is only suggested when the band was read as 2.4 GHz; its signal is already known not to be weak.
            Fix fix = f.link == Link.WIFI && f.mhz > 0 && f.mhz < 3000 ? Fix.SWITCH_5G : lighter ? Fix.LIGHTER : Fix.CHECK_AGAIN;
            String line = f.link == Link.WIFI ? "Wi-Fi is slow here" : "The connection is slow";
            return new Verdict(Tone.WARN, line, fix, conn, pc, new Row("The picture you will get", Tone.WARN, "May pause or blur",
                    "Too slow for this picture: " + mbps(f.speedKbps) + " measured, " + mbps(f.neededKbps) + " picture."));
        }
        if (f.speedTried && f.speedKbps <= 0) {
            String why = f.speedUnsupported ? "Update Kynthos on your PC to test the speed." : "The speed test did not finish.";
            return new Verdict(Tone.WARN, "Could not check the speed", f.speedUnsupported ? Fix.PLAY : Fix.CHECK_AGAIN, conn, pc,
                    new Row("The picture you will get", Tone.WARN, "Could not check", why));
        }
        Row picture = f.speedKbps > 0
                ? new Row("The picture you will get", Tone.OK, "Fast enough", "Your connection is fast enough for this picture.")
                : new Row("The picture you will get", Tone.OK, "Speed not tested", "Tap the check to test the speed.");
        if (unsteady(f)) {
            Fix fix = f.lostCalls >= LOST_CALLS && lighter ? Fix.LIGHTER
                    : f.link == Link.WIFI && f.lostCalls >= LOST_CALLS ? Fix.MOVE_CLOSER : Fix.PLAY;
            return new Verdict(Tone.WARN, "The connection is unsteady", fix, conn, pc, picture);
        }
        return new Verdict(Tone.OK, "Ready to play", Fix.PLAY, conn, pc, picture);
    }

    private static Row waiting() {
        return new Row("The picture you will get", Tone.WARN, CANNOT_CHECK, "Needs your PC to answer first.");
    }

    private static Row connection(Facts f) {
        String away = f.away ? " You are away from home." : "";
        switch (f.link) {
            case NONE:
                return new Row("Your connection", Tone.BAD, "Not connected", "Turn on Wi-Fi or mobile data.");
            case MOBILE:
                return new Row("Your connection", Tone.WARN, "Mobile data", "You are not on Wi-Fi.");
            case CABLE:
                return new Row("Your connection", f.metered ? Tone.WARN : Tone.OK, "Network cable", "Connected by cable." + away);
            default:
                String band = f.mhz <= 0 ? "" : f.mhz < 3000 ? " (2.4 GHz)" : f.mhz < 5925 ? " (5 GHz)" : " (6 GHz)";
                if (weakSignal(f)) {
                    return new Row("Your Wi-Fi", Tone.WARN, "Weak signal", "The signal here is weak" + band + "." + away);
                }
                return new Row("Your Wi-Fi", f.metered ? Tone.WARN : Tone.OK, f.rssi == null ? "Connected" : "Good signal",
                        "Connected to Wi-Fi" + band + "." + away);
        }
    }
}
