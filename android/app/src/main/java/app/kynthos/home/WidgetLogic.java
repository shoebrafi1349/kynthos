package app.kynthos.home;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/** The home screen widgets' decisions (round-102-widgets.html), with no Android in them. */
final class WidgetLogic {
    private WidgetLogic() {}

    // ---------------------------------------------------------------- Sizes

    enum Dims {
        S2X2(173, 173, "2 × 2"), S2X3(173, 272, "2 × 3"), S4X2(358, 184, "4 × 2"), S4X3(358, 284, "4 × 3");

        final int w;
        final int h;
        final String label;

        Dims(int w, int h, String label) {
            this.w = w;
            this.h = h;
            this.label = label;
        }
    }

    private static final int WIDE_DP = 260;
    private static final int THREE_ROWS_DP = 235;

    static Dims dashDims(float w, float h) {
        return h >= THREE_ROWS_DP ? Dims.S4X3 : Dims.S4X2;
    }

    static Dims playDims(float w, float h) {
        if (w < WIDE_DP) return Dims.S2X2;
        return h >= THREE_ROWS_DP ? Dims.S4X3 : Dims.S4X2;
    }

    static Dims gameDims(float w, float h) {
        if (w >= WIDE_DP) return Dims.S4X2;
        return h >= THREE_ROWS_DP ? Dims.S2X3 : Dims.S2X2;
    }

    /** Bitmap pixels per dp so that `areaDp` square dp of ARGB pictures stay within `budgetBytes`. */
    static float scaleFor(float density, long budgetBytes, float areaDp) {
        if (areaDp <= 0) return density;
        return (float) Math.min(density, Math.sqrt(budgetBytes / (4.0 * areaDp)));
    }

    static final float POSTER_RATIO = 2f / 3f;

    /**
     * Size in dp of a `ratio` (width / height) picture fitted inside a `w` x `h` dp
     * widget without cropping (`fitCenter`).
     */
    static float[] fitSize(float w, float h, float ratio) {
        if (w <= 0 || h <= 0 || ratio <= 0) return new float[]{0f, 0f};
        if (w / h > ratio) return new float[]{h * ratio, h};
        return new float[]{w, w / ratio};
    }

    /** Size in dp of a 2:3 cover fitted inside a `w` x `h` dp poster widget. */
    static float[] posterSize(float w, float h) {
        return fitSize(w, h, POSTER_RATIO);
    }

    /**
     * Corner radius in bitmap pixels for a `picW` x `picH` cover fitted inside a `w` x `h` dp
     * widget (`fitCenter`), so the displayed corner matches the 26dp / 6dp widget corners.
     */
    static float posterRadiusPx(float w, float h, int picW, int picH, boolean round) {
        if (picW <= 0 || picH <= 0) return 0f;
        float radiusDp = round ? 26f : 6f;
        float maxRadius = Math.min(picW, picH) / 2f;
        if (w <= 0 || h <= 0) return Math.min(radiusDp, maxRadius);
        float pxPerDp = Math.max(picW / w, picH / h);
        return Math.min(radiusDp * pxPerDp, maxRadius);
    }

    // ---------------------------------------------------------------- Colour

    /** Readable ink on a fill: dark on light colours, white on deep ones. */
    static int inkOn(int argb) {
        return luminance(argb) > 0.3 ? 0xFF06131B : 0xFFFFFFFF;
    }

    private static double luminance(int argb) {
        return 0.2126 * linear((argb >> 16) & 0xFF) + 0.7152 * linear((argb >> 8) & 0xFF) + 0.0722 * linear(argb & 0xFF);
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    // ---------------------------------------------------------------- Durations

    /** "45 min", "2 h", "1 h 05 min". */
    static String duration(long minutes) {
        if (minutes < 60) return minutes + " min";
        String out = minutes / 60 + " h";
        return minutes % 60 == 0 ? out : out + String.format(Locale.US, " %02d min", minutes % 60);
    }

    /** "45 min", "7 h 05". */
    static String shortHours(long minutes) {
        if (minutes < 60) return minutes + " min";
        return String.format(Locale.US, "%d h %02d", minutes / 60, minutes % 60);
    }

    /** The big thin number as pieces: digits at even places, small units at odd ones. */
    static String[] bigParts(long minutes, boolean withMinUnit) {
        if (minutes < 60) return new String[]{Long.toString(minutes), "min"};
        String mm = String.format(Locale.US, "%02d", minutes % 60);
        return withMinUnit ? new String[]{Long.toString(minutes / 60), "h", mm, "min"}
                : new String[]{Long.toString(minutes / 60), "h", mm};
    }

    // ---------------------------------------------------------------- The week

    static final class Day {
        String date = "";
        /** "Thu". */
        String name = "";
        long minutes;
        /** The game played most that day, or null when the PC does not say. */
        String topGame;
    }

    static final class Week {
        final Day[] days = new Day[7];
        long total;
        long tallest;

        /** A day's share of the tallest day, 0 to 1. */
        float fraction(int i) {
            return tallest <= 0 ? 0f : days[i].minutes / (float) tallest;
        }
    }

    /**
     * The seven days ending `today` ("yyyy-MM-dd"), from what the PC last sent: a saved answer
     * from an older day is lined up by date, so days it does not cover read as not played.
     */
    static Week week(PlaytimeModels.Summary s, String today) {
        Week w = new Week();
        SimpleDateFormat ymd = utc("yyyy-MM-dd");
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        try {
            cal.setTime(ymd.parse(today));
        } catch (ParseException e) {
            cal.setTimeInMillis(0);
        }
        cal.add(Calendar.DAY_OF_MONTH, -6);
        boolean current = false;
        for (int i = 0; i < 7; i++) {
            Day d = new Day();
            d.date = ymd.format(cal.getTime());
            d.name = utc("EEE").format(cal.getTime());
            if (s != null && s.per_day != null) {
                for (PlaytimeModels.DayEntry e : s.per_day) {
                    if (!d.date.equals(e.date)) continue;
                    d.minutes = Math.max(0, e.minutes);
                    d.topGame = e.top_game;
                }
            }
            w.days[i] = d;
            w.total += d.minutes;
            w.tallest = Math.max(w.tallest, d.minutes);
            cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        if (s != null && s.per_day != null && !s.per_day.isEmpty()) {
            current = today.equals(s.per_day.get(s.per_day.size() - 1).date);
        }
        // The PC's own total avoids adding up seven rounded days.
        if (current && s.total_minutes > 0) w.total = s.total_minutes;
        return w;
    }

    /** The most played games of the week (the PC sends them in order); none once the answer is out of date. */
    static List<PlaytimeModels.GameEntry> topGames(PlaytimeModels.Summary s, Week w, int max) {
        List<PlaytimeModels.GameEntry> out = new ArrayList<>();
        if (s == null || s.per_game == null || w.total <= 0) return out;
        for (PlaytimeModels.GameEntry g : s.per_game) {
            if (out.size() < max && g.minutes > 0) out.add(g);
        }
        return out;
    }

    /** Tapping a day shows it; tapping it again returns to the week (-1). */
    static int toggleDay(int selected, int tapped) {
        if (tapped < 0 || tapped > 6) return -1;
        return selected == tapped ? -1 : tapped;
    }

    /** The short line under the hours. `game` is that day's main game, or null. */
    static String dayLine(Week w, int selected, String game, boolean withDuration) {
        if (selected < 0) return w.total > 0 ? "Your last seven days" : "No play in the last seven days";
        Day d = w.days[selected];
        String out = d.name;
        if (withDuration) out += ", " + duration(d.minutes);
        if (game != null && d.minutes > 0) out += ", mostly " + game;
        return out;
    }

    // ---------------------------------------------------------------- Power

    static final long CONFIRM_MS = 3000;

    /** True while a second tap on the power button still shuts the PC down. */
    static boolean armed(long armedAt, long now) {
        return armedAt > 0 && now >= armedAt && now - armedAt < CONFIRM_MS;
    }

    /** True inside a wait that began at most `length` ms ago (a restarted phone resets the clock). */
    static boolean within(long until, long now, long length) {
        return until > now && until - now <= length;
    }

    // ---------------------------------------------------------------- State

    enum PcState { ASLEEP, WAKING, AWAKE, TV, PHONE, OTHER, PC_GAME }

    static PcState pcState(boolean online, boolean waking, boolean hasSession, boolean connected,
                           String device, String thisPhone, boolean sentToTv) {
        if (!online) return waking ? PcState.WAKING : PcState.ASLEEP;
        if (!hasSession) return PcState.AWAKE;
        if (!connected) return PcState.PC_GAME;
        String d = device == null ? "" : device.trim();
        if (d.equalsIgnoreCase("TV")) return PcState.TV;
        if (!d.isEmpty() && thisPhone != null && d.equalsIgnoreCase(thisPhone.trim())) return PcState.PHONE;
        if (sentToTv) return PcState.TV;
        return d.isEmpty() ? PcState.PC_GAME : PcState.OTHER;
    }

    static String stateText(PcState s, String device) {
        switch (s) {
            case ASLEEP: return "Asleep";
            case WAKING: return "Waking up";
            case TV: return "Playing on the TV";
            case PHONE: return "Playing on this phone";
            case OTHER: return "Playing on " + device.trim();
            case PC_GAME: return "Game running on the PC";
            default: return "Awake";
        }
    }

    static String badgeText(PcState s, String device) {
        switch (s) {
            case TV: return "On the TV";
            case PHONE: return "On this phone";
            case OTHER: return "On " + device.trim();
            default: return "On the PC";
        }
    }

    // ---------------------------------------------------------------- Options

    static final String PLAY_HERE = "launch";
    static final String GAME_PAGE = "open";
    static final String PLAY_TV = "tv";
    static final String ASK = "ask";

    /** What a tap on a game does: a running game is always resumed here. */
    static String tapAction(String choice, boolean live) {
        if (live) return "resume";
        if (GAME_PAGE.equals(choice) || PLAY_TV.equals(choice) || ASK.equals(choice)) return choice;
        return PLAY_HERE;
    }

    /** The Title option of a Game widget saved before round 102, which had an overlay and a name switch. */
    static String title(String saved, String oldOverlay, String oldShape, boolean oldNameAndPlay) {
        if (saved != null) return saved;
        boolean hidden = "none".equals(oldOverlay) || (oldShape != null && !oldShape.isEmpty() && !oldNameAndPlay);
        return hidden ? "none" : "logo";
    }

    /** Hours played and Last played default on, except where the old overlay showed the title alone. */
    static boolean info(Boolean saved, String oldOverlay) {
        return saved != null ? saved : !"title".equals(oldOverlay);
    }

    enum WidgetKind { DASHBOARD, PLAY_TIME, GAME, POSTER }

    enum CustomiseOption {
        DASH_EXTRAS, DASH_SIZE, DASH_ART, DASH_TAPS,
        PLAY_LINE, PLAY_STYLE, PLAY_SIZE, PLAY_TAPS,
        GAME_CHOICE, GAME_PLAY_BUTTON, GAME_HOURS, GAME_LAST_PLAYED, GAME_SIZE, GAME_TITLE, GAME_PICTURE, GAME_TAPS,
        CORNERS
    }

    static WidgetKind widgetKind(String providerClassName) {
        if ("app.kynthos.home.DashboardWidget".equals(providerClassName)) return WidgetKind.DASHBOARD;
        if ("app.kynthos.home.PlayTimeWidget".equals(providerClassName)) return WidgetKind.PLAY_TIME;
        if ("app.kynthos.home.PosterWidget".equals(providerClassName)) return WidgetKind.POSTER;
        return WidgetKind.GAME;
    }

    static String[] customiseTabs(WidgetKind kind) {
        if (kind == WidgetKind.POSTER) return new String[0];
        return new String[]{"Shows", "Look", "Taps"};
    }

    static String defaultTab(WidgetKind kind) {
        if (kind == WidgetKind.POSTER) return "";
        return kind == WidgetKind.PLAY_TIME ? "Look" : "Shows";
    }

    static Set<CustomiseOption> customiseOptions(WidgetKind kind) {
        switch (kind) {
            case DASHBOARD:
                return EnumSet.of(CustomiseOption.DASH_EXTRAS, CustomiseOption.DASH_SIZE,
                        CustomiseOption.DASH_ART, CustomiseOption.CORNERS, CustomiseOption.DASH_TAPS);
            case PLAY_TIME:
                return EnumSet.of(CustomiseOption.PLAY_LINE, CustomiseOption.PLAY_STYLE,
                        CustomiseOption.PLAY_SIZE, CustomiseOption.CORNERS, CustomiseOption.PLAY_TAPS);
            case POSTER:
                return EnumSet.of(CustomiseOption.GAME_CHOICE, CustomiseOption.CORNERS);
            default:
                return EnumSet.of(CustomiseOption.GAME_CHOICE, CustomiseOption.GAME_PLAY_BUTTON,
                        CustomiseOption.GAME_HOURS, CustomiseOption.GAME_LAST_PLAYED, CustomiseOption.GAME_SIZE,
                        CustomiseOption.GAME_TITLE, CustomiseOption.CORNERS, CustomiseOption.GAME_PICTURE,
                        CustomiseOption.GAME_TAPS);
        }
    }

    // ---------------------------------------------------------------- Games

    static String hoursPlayed(long seconds) {
        return seconds >= 3600 ? PlaytimeFormat.wholeHours(seconds) + " h played" : seconds / 60 + " min played";
    }

    /** "Played today", "Yesterday", "3 days ago", "Last week" or a date; empty when unreadable. */
    static String lastPlayed(String iso, long nowMs, TimeZone zone) {
        if (iso == null || iso.length() < 19) return "";
        try {
            long then = utc("yyyy-MM-dd'T'HH:mm:ss").parse(iso.substring(0, 19)).getTime();
            long days = dayNumber(nowMs, zone) - dayNumber(then, zone);
            if (days <= 0) return "Played today";
            if (days == 1) return "Yesterday";
            if (days < 7) return days + " days ago";
            if (days < 14) return "Last week";
            SimpleDateFormat out = new SimpleDateFormat("d MMM", Locale.US);
            out.setTimeZone(zone);
            return out.format(then);
        } catch (ParseException e) {
            return "";
        }
    }

    private static long dayNumber(long ms, TimeZone zone) {
        return Math.floorDiv(ms + zone.getOffset(ms), 86_400_000L);
    }

    private static SimpleDateFormat utc(String pattern) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f;
    }

    /** The index of the light look after `current` in a list of `count`, leaving out `skip` ones; -1 when none. */
    static int nextLook(int current, boolean[] skip) {
        for (int step = 1; step <= skip.length; step++) {
            int i = Math.floorMod(current + step, skip.length);
            if (!skip[i]) return i;
        }
        return -1;
    }
}
