package app.kynthos.home;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Pure formatting and display helpers for phone Playtime screens.
 * No Android dependencies so every formatting rule and date calculation is unit tested.
 */
final class PlaytimeFormat {
    private PlaytimeFormat() {}

    /**
     * Formats minutes for display:
     * 0 -> "0 h", 1..59 -> "59 min", >= 60 -> rounded to nearest 0.1 h without trailing ".0"
     * ("1 h", "1.5 h", "50 h").
     */
    static String formatHours(long minutes) {
        if (minutes <= 0) return "0 h";
        if (minutes < 60) return minutes + " min";
        long tenths = Math.round(minutes / 6.0);
        long whole = tenths / 10;
        long frac = tenths % 10;
        return frac == 0 ? whole + " h" : whole + "." + frac + " h";
    }

    /** Whole hours for short lines, rounded so "8 h played" agrees with "7.9 h this month"; 0 below one hour. */
    static long wholeHours(long seconds) {
        return seconds < 3600 ? 0 : Math.round(seconds / 3600.0);
    }

    /** Home row right-hand label before the chevron: "12 h this month", or "-" when unavailable. */
    static String homeRowValue(PlaytimeModels.Summary monthSummary) {
        if (monthSummary == null) return "-";
        return formatHours(monthSummary.total_minutes) + " this month";
    }

    /** Game page line under played/last/GB: "12 h this month", or null when 0 or unavailable. */
    static String gameMonthLine(PlaytimeModels.GameInfo info) {
        if (info == null || info.minutes_month <= 0) return null;
        return formatHours(info.minutes_month) + " this month";
    }

    /** Summary card breakdown line: "Streams and desk play (8 h streamed, 4 h at desk)". */
    static String breakdownLine(PlaytimeModels.Summary summary) {
        if (summary == null) return "";
        long stream = Math.max(0L, summary.total_stream_minutes);
        long desk = PlaytimeModels.deskMinutes(summary);
        return "Streams and desk play (" + formatHours(stream) + " streamed, " + formatHours(desk) + " at desk)";
    }

    /** Per-game subtitle from the week summary: "3.5 h this week", or "" if week data is absent. */
    static String weekSubtitle(long weekMinutes) {
        return formatHours(weekMinutes) + " this week";
    }

    /** Builds a lookup map of game_key -> minutes from a summary, keeping safe zero defaults. */
    static Map<String, Long> minutesByGame(PlaytimeModels.Summary summary) {
        if (summary == null || summary.per_game == null || summary.per_game.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Long> map = new HashMap<>();
        for (PlaytimeModels.GameEntry g : summary.per_game) {
            if (g != null && g.game_key != null && !g.game_key.isEmpty()) {
                map.put(g.game_key, Math.max(0L, g.minutes));
            }
        }
        return map;
    }

    /** Returns games with positive minutes in the exact order returned by the PC. */
    static List<PlaytimeModels.GameEntry> playedGames(PlaytimeModels.Summary summary) {
        if (summary == null || summary.per_game == null || summary.per_game.isEmpty()) {
            return Collections.emptyList();
        }
        List<PlaytimeModels.GameEntry> out = new ArrayList<>();
        for (PlaytimeModels.GameEntry g : summary.per_game) {
            if (g != null && g.minutes > 0) {
                out.add(g);
            }
        }
        return out;
    }

    /** Cleans edition/version tags off a game name while keeping a safe fallback. */
    static String displayGameName(String name) {
        if (name == null || name.trim().isEmpty()) return "Unknown game";
        String cleaned = KynthosText.cleanTitle(name);
        return cleaned.isEmpty() ? name.trim() : cleaned;
    }

    /** True when the key refers to a library game that can open PhoneGameActivity. */
    static boolean isLibraryGameKey(String gameKey) {
        return gameKey != null && !gameKey.trim().isEmpty() && !gameKey.startsWith("apollo:");
    }

    /** Short weekday label ("Mon", "Tue", ...) for "YYYY-MM-DD" in the device time zone. */
    static String weekdayLabel(String yyyyMmDd) {
        return weekdayLabel(yyyyMmDd, TimeZone.getDefault());
    }

    /** Short weekday label ("Mon", "Tue", ...) for "YYYY-MM-DD" in {@code zone}. */
    static String weekdayLabel(String yyyyMmDd, TimeZone zone) {
        Calendar cal = parseDateInZone(yyyyMmDd, zone);
        if (cal == null) return "";
        SimpleDateFormat fmt = new SimpleDateFormat("EEE", Locale.US);
        fmt.setTimeZone(cal.getTimeZone());
        return fmt.format(cal.getTime());
    }

    /** Single-letter weekday initial ("M", "T", ...) for "YYYY-MM-DD" in {@code zone}. */
    static String weekdayInitial(String yyyyMmDd, TimeZone zone) {
        String label = weekdayLabel(yyyyMmDd, zone);
        return label.isEmpty() ? "" : label.substring(0, 1);
    }

    /** Maps every entry in {@code perDay} to its short weekday label in order. */
    static List<String> weekdayLabels(List<PlaytimeModels.DayEntry> perDay, TimeZone zone) {
        if (perDay == null || perDay.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>(perDay.size());
        for (PlaytimeModels.DayEntry d : perDay) {
            out.add(d == null ? "" : weekdayLabel(d.date, zone));
        }
        return out;
    }

    /** Detail line for a tapped week bar, e.g. "Thu, 17 Dec: 2.5 h" or "Mon, 14 Dec: no play". */
    static String dayDetailLine(PlaytimeModels.DayEntry day, TimeZone zone) {
        if (day == null) return "";
        String wd = weekdayLabel(day.date, zone);
        String dm = shortDayMonth(day.date, zone);
        String prefix;
        if (!wd.isEmpty() && !dm.isEmpty()) prefix = wd + ", " + dm;
        else if (!wd.isEmpty()) prefix = wd;
        else prefix = day.date == null ? "" : day.date;
        String amt = day.minutes <= 0 ? "no play" : formatHours(day.minutes);
        return prefix.isEmpty() ? amt : prefix + ": " + amt;
    }

    /** Short day and month ("17 Dec") for "YYYY-MM-DD" in {@code zone}, or "" if invalid. */
    static String shortDayMonth(String yyyyMmDd, TimeZone zone) {
        Calendar cal = parseDateInZone(yyyyMmDd, zone);
        if (cal == null) return "";
        SimpleDateFormat fmt = new SimpleDateFormat("d MMM", Locale.US);
        fmt.setTimeZone(cal.getTimeZone());
        return fmt.format(cal.getTime());
    }

    /** Short month name ("Dec", "Nov") offset from {@code nowMs} in {@code zone}. */
    static String monthShortName(int offsetMonths, TimeZone zone, long nowMs) {
        Calendar cal = Calendar.getInstance(safeZone(zone), Locale.US);
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.DAY_OF_MONTH, 1);
        cal.add(Calendar.MONTH, offsetMonths);
        SimpleDateFormat fmt = new SimpleDateFormat("MMM", Locale.US);
        fmt.setTimeZone(cal.getTimeZone());
        return fmt.format(cal.getTime());
    }

    /** Full month and year ("December 2026") offset from {@code nowMs} in {@code zone}. */
    static String monthTitle(int offsetMonths, TimeZone zone, long nowMs) {
        Calendar cal = Calendar.getInstance(safeZone(zone), Locale.US);
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.DAY_OF_MONTH, 1);
        cal.add(Calendar.MONTH, offsetMonths);
        SimpleDateFormat fmt = new SimpleDateFormat("MMMM yyyy", Locale.US);
        fmt.setTimeZone(cal.getTimeZone());
        return fmt.format(cal.getTime());
    }

    private static Calendar parseDateInZone(String yyyyMmDd, TimeZone zone) {
        if (yyyyMmDd == null) return null;
        String s = yyyyMmDd.trim();
        if (s.length() != 10 || s.charAt(4) != '-' || s.charAt(7) != '-') return null;
        int year;
        int month;
        int day;
        try {
            year = Integer.parseInt(s.substring(0, 4));
            month = Integer.parseInt(s.substring(5, 7));
            day = Integer.parseInt(s.substring(8, 10));
        } catch (NumberFormatException e) {
            return null;
        }
        if (month < 1 || month > 12 || day < 1 || day > 31) return null;
        TimeZone tz = safeZone(zone);
        Calendar cal = Calendar.getInstance(tz, Locale.US);
        cal.setLenient(false);
        cal.clear();
        // Noon avoids DST midnight transitions shifting the calendar date.
        cal.set(year, month - 1, day, 12, 0, 0);
        try {
            cal.getTimeInMillis();
            return cal;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static TimeZone safeZone(TimeZone zone) {
        return zone == null ? TimeZone.getDefault() : zone;
    }
}
