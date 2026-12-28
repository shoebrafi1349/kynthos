package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The words on the two TV homes that are worked out from data (round 26), as pure logic: the Family
 * title block (a kick line and the focused app's big name), the Games home's stream pills and the
 * pre-flight drawer's chips. No Android types, so every rule is unit tested.
 */
final class HomeText {
    /** The longest big name shown; longer ones are cut with three dots. */
    static final int MAX_NAME = 36;

    private HomeText() {}

    // ---------------------------------------------------------------- Family title block

    /** What the Family home's title block says: a small kick line over the big name (the name may be empty). */
    static final class Title {
        final String kick;
        final String name;

        Title(String kick, String name) {
            this.kick = kick;
            this.name = name;
        }
    }

    /** Looks up the words behind a tile's tag. */
    interface Lookup {
        /** An app's name, or null. */
        String appName(String pkg);

        /** A game's title by library key, or null. */
        String gameTitle(String gameKey);
    }

    /**
     * The title block for the tile with this tag, or null when the tag is not a home tile (a panel, the
     * status line): the block then keeps what it shows. Tonight and Popular tiles say their row and no name,
     * because their cards already carry their own words.
     */
    static Title forTag(String tag, Lookup lookup) {
        if (tag == null) return null;
        if (tag.startsWith("app:")) return new Title("APP", clip(lookup.appName(tag.substring(4))));
        if (tag.startsWith("cw:fav:")) return new Title("GAME", clip(lookup.gameTitle(tag.substring(7))));
        if (tag.startsWith("cw:")) return new Title("CONTINUE WATCHING", clip(lookup.gameTitle(tag.substring(3))));
        if (tag.startsWith(FamilyHome.TAG_GAME)) {
            return new Title("GAME", clip(lookup.gameTitle(tag.substring(FamilyHome.TAG_GAME.length()))));
        }
        if (tag.startsWith(TonightRow.TAG_PREFIX)) return new Title("TONIGHT", "");
        return null;
    }

    /** A name trimmed and cut to {@link #MAX_NAME}; empty for null. */
    static String clip(String name) {
        if (name == null) return "";
        String n = name.trim();
        return n.length() <= MAX_NAME ? n : n.substring(0, MAX_NAME - 3).trim() + "...";
    }

    // ---------------------------------------------------------------- Stream pills and pre-flight chips

    /** "1080p 60": the frame size and rate of the step a stream would start at; empty when unknown. */
    static String resolutionText(StreamPlan.Step step) {
        return step == null ? "" : step.sizeLabel() + " " + step.fps;
    }

    /** "20 Mbps" or "3.5 Mbps"; empty when unknown. */
    static String bitrateText(StreamPlan.Step step) {
        if (step == null) return "";
        float mbps = step.kbps / 1000f;
        String rate = mbps == Math.rint(mbps) ? String.valueOf((int) mbps) : String.format(Locale.US, "%.1f", mbps);
        return rate + " Mbps";
    }

    /** "3 ms"; "Measuring" while the ask runs (negative), "No answer" when it failed ({@link #PING_FAILED}). */
    static String pingText(long ms) {
        if (ms == PING_PENDING) return "Measuring";
        if (ms == PING_FAILED) return "No answer";
        return Math.max(1L, ms) + " ms";
    }

    static final long PING_PENDING = -1L;
    static final long PING_FAILED = -2L;

    /** The Games home's stat pills for the focused game, in order; blank ones are left out. */
    static List<String> statPills(boolean pcOnline, String pcName, StreamPlan.Step step, String lastDevice) {
        List<String> out = new ArrayList<>();
        out.add(pcOnline ? "PC online" : "PC asleep");
        addIf(out, pcName);
        addIf(out, resolutionText(step));
        addIf(out, bitrateText(step));
        if (lastDevice != null && !lastDevice.trim().isEmpty()) out.add("Last on " + lastDevice.trim());
        return out;
    }

    // ---------------------------------------------------------------- Games home (round 29)

    /** One pill on the Games home: its text and how it is drawn. */
    static final class GamePill {
        enum Kind { ONLINE, STREAM, HOST }

        final String text;
        final Kind kind;

        GamePill(String text, Kind kind) {
            this.text = text;
            this.kind = kind;
        }
    }

    /** "1080p · 45 fps · 11 Mbps" from the step a stream would start at; empty when unknown. */
    static String streamPillText(StreamPlan.Step step) {
        if (step == null) return "";
        return step.sizeLabel() + " · " + step.fps + " fps · " + bitrateText(step);
    }

    /** The three pills under the logo: PC state, the stream in one mono pill, the host name. Blank ones are left out. */
    static List<GamePill> gamesPills(boolean pcOnline, String pcName, StreamPlan.Step step) {
        List<GamePill> out = new ArrayList<>();
        out.add(new GamePill(pcOnline ? "PC online" : "PC asleep", GamePill.Kind.ONLINE));
        String stream = streamPillText(step);
        if (!stream.isEmpty()) out.add(new GamePill(stream, GamePill.Kind.STREAM));
        if (pcName != null && !pcName.trim().isEmpty()) out.add(new GamePill(pcName.trim(), GamePill.Kind.HOST));
        return out;
    }

    /**
     * The line above the logo, upper case: "LAST PLAYED TODAY · ON THIS TV". {@code when} is "today",
     * "yesterday"...; null means never played. The part after " · " is drawn in a quieter colour.
     */
    static String kickerText(boolean updateAvailable, String when, String lastDevice, String thisDevice) {
        String line;
        if (updateAvailable) {
            line = "Update available";
        } else if (when == null) {
            line = "Installed";
        } else {
            line = "Last played " + when;
            String dev = lastDevice == null ? "" : lastDevice.trim();
            if (!dev.isEmpty()) {
                boolean here = thisDevice != null && dev.equalsIgnoreCase(thisDevice.trim());
                line += " · " + (here ? "on this TV" : "on " + dev);
            }
        }
        return line.toUpperCase(Locale.US);
    }

    /** "5:19 PM" gives {"5:19", "PM"}; "20:51" gives {"20:51", ""}. */
    static String[] clockParts(String time) {
        String t = time == null ? "" : time.trim();
        int sp = t.lastIndexOf(' ');
        if (sp < 0) return new String[]{t, ""};
        return new String[]{t.substring(0, sp).trim(), t.substring(sp + 1).trim()};
    }

    /** "SUNDAY 1 NOVEMBER · 32° MUMBAI"; the weather part (from the status bar's "☀ 32° Mumbai") may be blank. */
    static String dateLine(java.util.Date when, java.util.TimeZone zone, String weather) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("EEEE d MMMM", Locale.US);
        f.setTimeZone(zone);
        String line = f.format(when).toUpperCase(Locale.US);
        String w = weatherTail(weather);
        return w.isEmpty() ? line : line + " · " + w;
    }

    /** Drops the leading weather glyph ("☀ 32° Mumbai" gives "32° MUMBAI"); empty when there is no reading. */
    static String weatherTail(String weather) {
        if (weather == null) return "";
        String w = weather.trim();
        int sp = w.indexOf(' ');
        if (sp > 0 && !Character.isDigit(w.charAt(0)) && w.indexOf('°') > sp) w = w.substring(sp + 1).trim();
        return w.isEmpty() || w.indexOf('°') < 0 ? "" : w.toUpperCase(Locale.US);
    }

    /** "Wi-Fi · 15 Mb/s"; just the name when the speed is unknown. */
    static String networkText(String name, long kbps) {
        if (kbps <= 0) return name;
        long mbps = Math.max(1L, Math.round(kbps / 1000.0));
        return name + " · " + mbps + " Mb/s";
    }

    /** The pre-flight drawer's chips: the host, the ping and the step that will be used. Read only. */
    static List<String> preflightChips(boolean hostUp, long pingMs, StreamPlan.Step step) {
        List<String> out = new ArrayList<>();
        out.add(hostUp ? "Host online" : "Host not ready");
        out.add(pingText(pingMs));
        addIf(out, resolutionText(step));
        addIf(out, bitrateText(step));
        return out;
    }

    /** The drawer's kick line: "STARTING ON MY-LAPTOP", or just "STARTING" while the PC has no name. */
    static String preflightKick(String pcName) {
        return pcName == null || pcName.trim().isEmpty() ? "Starting" : "Starting on " + pcName.trim();
    }

    private static void addIf(List<String> l, String s) {
        if (s != null && !s.trim().isEmpty()) l.add(s.trim());
    }
}
