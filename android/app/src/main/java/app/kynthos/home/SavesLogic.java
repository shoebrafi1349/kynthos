package app.kynthos.home;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The words and decisions of Save keeper on the phone (round 124). {@code pc} is the PC's name. */
final class SavesLogic {
    private static final String[] MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    private static final Pattern AT = Pattern.compile("(\\d{4})-(\\d\\d)-(\\d\\d)T(\\d\\d):(\\d\\d).*");
    /** Older copies show their date instead of a count of days. */
    private static final int COUNTED_DAYS = 30;

    static final String RUNNING = "Cannot bring back while the game is running";
    static final String NO_FOLDER = "Choose the save folder first";
    static final String SERVER_AWAY = "Home server is not reachable";

    private SavesLogic() {}

    static boolean folderMissing(KynthosApi.SavesView v) {
        return v.folder == null || v.folder.isEmpty() || !v.folder_found;
    }

    static boolean serverOffline(KynthosApi.SavesView v) {
        return "offline".equals(v.server);
    }

    private static boolean hasCopies(KynthosApi.SavesView v) {
        return v.copies != null && !v.copies.isEmpty();
    }

    /** The row on the game's page. */
    static String rowLabel(KynthosApi.SavesView v, String pc, long nowMs, TimeZone zone) {
        if (v.folder == null || v.folder.isEmpty()) return "Saves: save folder not set";
        if (!v.folder_found) return "Saves: save folder not found";
        if (!v.on && !hasCopies(v)) return "Saves: automatic copies off";
        if (!hasCopies(v)) return "Saves: no copies yet";
        if (serverOffline(v)) return "Saves: kept on " + pc + ", server offline";
        return "Saves: " + shortWhen(v.copies.get(0).at, nowMs, zone);
    }

    /** "Today, 21:14", "Yesterday, 22:10", "2 days ago, 20:05", later "3 Nov, 20:05". */
    static String when(String at, long nowMs, TimeZone zone) {
        Calendar then = parse(at, zone);
        if (then == null) return "Time not known";
        int days = daysAgo(then, nowMs, zone);
        String day = days == 0 ? "Today" : days == 1 ? "Yesterday" : days <= COUNTED_DAYS ? days + " days ago" : date(then);
        return day + ", " + clock(then);
    }

    /** "copied today 21:14", "copied 2 days ago", "copied 3 Nov". */
    static String shortWhen(String at, long nowMs, TimeZone zone) {
        Calendar then = parse(at, zone);
        if (then == null) return "copied";
        int days = daysAgo(then, nowMs, zone);
        if (days == 0) return "copied today " + clock(then);
        if (days == 1) return "copied yesterday " + clock(then);
        return "copied " + (days <= COUNTED_DAYS ? days + " days ago" : date(then));
    }

    private static Calendar parse(String at, TimeZone zone) {
        if (at == null) return null;
        Matcher m = AT.matcher(at);
        if (!m.matches()) return null;
        Calendar c = Calendar.getInstance(zone, Locale.US);
        c.clear();
        c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
                Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)));
        return c;
    }

    /** Whole calendar days back; a time ahead of the phone's clock counts as today. */
    private static int daysAgo(Calendar then, long nowMs, TimeZone zone) {
        Calendar a = (Calendar) then.clone();
        Calendar b = Calendar.getInstance(zone, Locale.US);
        b.setTimeInMillis(nowMs);
        for (Calendar c : new Calendar[]{a, b}) {
            c.set(Calendar.HOUR_OF_DAY, 12);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
        }
        return Math.max(0, (int) Math.round((b.getTimeInMillis() - a.getTimeInMillis()) / 86_400_000.0));
    }

    private static String date(Calendar c) {
        return c.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[c.get(Calendar.MONTH)];
    }

    private static String clock(Calendar c) {
        return String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    static String size(long bytes) {
        if (bytes >= 1L << 30) return String.format(Locale.US, "%.1f GB", bytes / 1073741824.0);
        if (bytes >= 1L << 20) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return Math.max(0, Math.round(bytes / 1024.0)) + " KB";
    }

    /** Why a copy was made; empty for a reason this app does not know. */
    static String reason(String reason) {
        if ("before_play".equals(reason)) return "Before starting";
        if ("after_play".equals(reason)) return "After closing";
        if ("before_bring_back".equals(reason)) return "Before bringing back";
        return "";
    }

    static String where(KynthosApi.SavesView v, KynthosApi.SaveCopy c, String pc) {
        if (v.server == null) return "On " + pc;
        if (c.on_pc && c.on_server) return "On " + pc + " and Home server";
        if (c.on_pc && c.waiting) return "On " + pc + " only (copies to Home server later)";
        if (c.on_pc) return "On " + pc;
        return "On Home server";
    }

    /** The second line of a copy: reason, size, where it is. */
    static String meta(KynthosApi.SavesView v, KynthosApi.SaveCopy c, String pc) {
        String why = reason(c.reason);
        return (why.isEmpty() ? "" : why + " \u00b7 ") + size(c.bytes) + " \u00b7 " + where(v, c, pc);
    }

    /** Why this copy cannot be brought back now, or null when it can. */
    static String refusal(KynthosApi.SavesView v, KynthosApi.SaveCopy c) {
        if (v.running) return RUNNING;
        // A chosen folder that is gone is fine: the PC makes it again from the copy.
        if (v.folder == null || v.folder.isEmpty()) return NO_FOLDER;
        if (!c.on_pc && !"ok".equals(v.server)) return SERVER_AWAY;
        return null;
    }

    static String lastCopy(KynthosApi.SavesView v, long nowMs, TimeZone zone) {
        return "Last copy: " + (hasCopies(v) ? when(v.copies.get(0).at, nowMs, zone) : "None yet");
    }

    /** Where copies live, under the last copy. */
    static String whereLive(KynthosApi.SavesView v, String pc) {
        if (v.folder == null || v.folder.isEmpty()) return "Save folder not set";
        if (v.server == null) return "On " + pc + ", the last 10";
        if (serverOffline(v)) return "On " + pc + " now, Home server unreachable (copies later)";
        return "On " + pc + " and Home server, the last 10";
    }

    /** What to say after Copy now. */
    static String copied(KynthosApi.SavesView v, String pc) {
        if (v.server == null) return "Copied just now to " + pc + ".";
        if (hasCopies(v) && v.copies.get(0).on_server) return "Copied just now to " + pc + " and Home server.";
        return "Copied just now to " + pc + ". Will copy to Home server later.";
    }

    static String folderNote(String pc) {
        return "Choose the save folder on " + pc + ": open Kynthos there, then this game's page.";
    }

    /** The words of the undo bar; {@code when} is null when the sheet was opened after the bring back. */
    static String broughtBack(String when) {
        return "Brought back " + (when == null ? "an older save" : when) + ". Present save copied first.";
    }
}
