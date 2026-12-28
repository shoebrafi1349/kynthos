package app.kynthos.home;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.TimeZone;

/**
 * "Pick for me" (round 126): which of the games that can be played now to suggest, and the plain reason for it.
 * Pure, so it is tested. Every reason comes from the PC's own play history and collections; with no history it
 * says nothing about the past.
 */
final class PickLogic {
    enum Time {
        HALF_HOUR("30 minutes", "A short run or a quick round"),
        HOUR("An hour", "Enough for a chapter or a few hunts"),
        EVENING("All evening", "Settle in without watching the clock");

        final String label;
        final String hint;

        Time(String label, String hint) {
            this.label = label;
            this.hint = hint;
        }
    }

    /** After this many "Another one" the list is offered instead. */
    static final int MAX_SKIPS = 3;
    /** What the sheet says under "How does it choose?". Keep it true to {@link Round#score}. */
    static final String[] RULES = {
            "Only games that are installed and ready on your PC.",
            "It compares the time you have with how long you usually play each game.",
            "Games you left a few days ago get a push, so you can pick up where you stopped.",
            "Together looks in your Co-op collection.",
            "It shows each game once, and after three skips it offers the list.",
    };
    /** Fewer plays than this say nothing about how long a session usually is. */
    static final int MIN_PLAYS_FOR_AVERAGE = 3;

    private PickLogic() {}

    /** One suggestion. */
    static final class Pick {
        final KynthosApi.LibraryEntry game;
        final String reason;
        /** "22 h played · 2 days ago", or "Ready on your PC" when there is nothing to tell. */
        final String meta;

        Pick(KynthosApi.LibraryEntry game, String reason, String meta) {
            this.game = game;
            this.reason = reason;
            this.meta = meta;
        }
    }

    /** The games that can be started now: on the PC, linked to the host, not the desktop, a host tool or hidden. */
    static List<KynthosApi.LibraryEntry> playable(List<KynthosApi.LibraryEntry> games, Set<String> hiddenKeys) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : HiddenGames.without(games, hiddenKeys)) {
            if (g.exe_exists && g.apollo_uuid != null && !g.apollo_uuid.isEmpty()
                    && !KynthosLaunch.isDesktopEntry(g) && !HostApps.isHidden(g.title)) {
                out.add(g);
            }
        }
        return out;
    }

    /** The name of the game's collection for playing with someone, or null. */
    static String togetherCollection(KynthosApi.LibraryEntry g, List<KynthosApi.LibraryCollection> collections) {
        if (g == null || g.collections == null || collections == null) return null;
        for (KynthosApi.LibraryCollection c : collections) {
            if (c == null || c.id == null || c.name == null || !g.collections.contains(c.id)) continue;
            String n = c.name.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
            if (n.contains("coop") || n.contains("together") || n.contains("2player") || n.contains("twoplayer")) {
                return c.name.trim();
            }
        }
        return null;
    }

    /** One run through the sheet: the answers so far never come back until "Pick again". */
    static final class Round {
        private final List<KynthosApi.LibraryEntry> pool;
        private final KynthosApi.History history;
        private final List<KynthosApi.LibraryCollection> collections;
        private final String runningUuid;
        private final long nowMs;
        private final Random random;
        private final Time time;
        private final boolean together;
        private final Set<String> shown = new HashSet<>();
        private int skips;
        /** True when Together was asked for and no game is in a collection that says so. */
        final boolean togetherUnknown;

        /** {@code games} must already be {@link #playable}; {@code history} and {@code collections} may be null. */
        Round(List<KynthosApi.LibraryEntry> games, KynthosApi.History history, List<KynthosApi.LibraryCollection> collections,
              String runningUuid, Time time, boolean together, long nowMs, Random random) {
            this.history = history;
            this.collections = collections;
            this.runningUuid = runningUuid;
            this.time = time;
            this.together = together;
            this.nowMs = nowMs;
            this.random = random;
            List<KynthosApi.LibraryEntry> all = new ArrayList<>(games);
            boolean unknown = false;
            if (together) {
                List<KynthosApi.LibraryEntry> two = new ArrayList<>();
                for (KynthosApi.LibraryEntry g : all) {
                    if (togetherCollection(g, collections) != null) two.add(g);
                }
                if (two.isEmpty()) unknown = !all.isEmpty();
                else all = two;
            }
            togetherUnknown = unknown;
            // The running game is already there to go back to: suggest another one while there is one.
            List<KynthosApi.LibraryEntry> idle = new ArrayList<>();
            for (KynthosApi.LibraryEntry g : all) {
                if (!g.apollo_uuid.equals(runningUuid)) idle.add(g);
            }
            pool = idle.isEmpty() ? all : idle;
        }

        int size() {
            return pool.size();
        }

        /** The best game not shown yet (ties by chance), or null when every one has been shown. */
        Pick next() {
            List<KynthosApi.LibraryEntry> left = new ArrayList<>();
            for (KynthosApi.LibraryEntry g : pool) {
                if (!shown.contains(g.apollo_uuid)) left.add(g);
            }
            if (left.isEmpty()) return null;
            Collections.shuffle(left, random);
            KynthosApi.LibraryEntry best = left.get(0);
            for (KynthosApi.LibraryEntry g : left) {
                if (score(g) > score(best)) best = g;
            }
            shown.add(best.apollo_uuid);
            return new Pick(best, reason(best), meta(best));
        }

        /** Counts an "Another one"; true when it is time to offer the list instead. */
        boolean skip() {
            return ++skips >= MAX_SKIPS;
        }

        int score(KynthosApi.LibraryEntry g) {
            boolean two = togetherCollection(g, collections) != null;
            int score = together ? (two ? 200 : -50) : (two ? 10 : 40);
            if (history == null) return score;
            KynthosApi.PlayedGame p = Widgets.stats(history, g);
            boolean never = p == null;
            int avg = averageMinutes(p);
            long hours = p == null ? 0 : p.total_seconds / 3600;
            if (time == Time.HALF_HOUR) {
                if (avg > 0 && avg <= 45) score += 120;
                else if (never) score += 45;
            } else if (time == Time.HOUR) {
                if (avg >= 35 && avg <= 90) score += 90;
                else if (never) score += 70;
            } else {
                if (avg >= 75 || hours >= 20) score += 100;
                if (never) score += 40;
            }
            int days = daysAgo(p, nowMs);
            if (days >= 3 && days <= 20) score += 30;
            return score;
        }

        private String reason(KynthosApi.LibraryEntry g) {
            String two = together ? togetherCollection(g, collections) : null;
            String lead = two == null ? "" : "In your " + two + " collection. ";
            if (g.apollo_uuid.equals(runningUuid)) return lead + "It is still running on your PC.";
            if (history == null) return lead + "Ready to play on your PC.";
            KynthosApi.PlayedGame p = Widgets.stats(history, g);
            if (p == null) return lead + "You have not played this one on Kynthos yet.";
            int days = daysAgo(p, nowMs);
            String stopped = days < 0 ? "" : "You stopped " + agoWords(days) + ".";
            int avg = averageMinutes(p);
            String usual = avg > 0 ? "Your sessions usually last " + lengthWords(avg) + "." : "";
            String text = (stopped + " " + usual).trim();
            return lead + (text.isEmpty() ? "Ready to play on your PC." : text);
        }

        private String meta(KynthosApi.LibraryEntry g) {
            KynthosApi.PlayedGame p = history == null ? null : Widgets.stats(history, g);
            if (p == null) return "Ready on your PC";
            long hours = PlaytimeFormat.wholeHours(p.total_seconds);
            String played = hours >= 1 ? hours + " h played" : Math.max(1, p.total_seconds / 60) + " min played";
            int days = daysAgo(p, nowMs);
            return days < 0 ? played : played + " · " + agoWords(days);
        }
    }

    /** The person's own usual play in minutes, or 0 when there is too little history to say. */
    static int averageMinutes(KynthosApi.PlayedGame p) {
        if (p == null || p.plays < MIN_PLAYS_FOR_AVERAGE) return 0;
        int minutes = (int) (p.total_seconds / p.plays / 60);
        return minutes < 5 ? 0 : minutes;
    }

    static String lengthWords(int minutes) {
        if (minutes < 50) return "about " + Math.max(5, Math.round(minutes / 5f) * 5) + " minutes";
        if (minutes < 75) return "about an hour";
        if (minutes < 105) return "about an hour and a half";
        return "about " + Math.round(minutes / 60f) + " hours";
    }

    /** Calendar days in the device's time since the last play (the PC sends UTC), or -1 when unknown. */
    static int daysAgo(KynthosApi.PlayedGame p, long nowMs) {
        if (p == null || p.last_played == null || p.last_played.length() < 19) return -1;
        SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        in.setTimeZone(TimeZone.getTimeZone("UTC"));
        try {
            long then = in.parse(p.last_played.substring(0, 19)).getTime();
            return (int) Math.max(0, dayNumber(nowMs) - dayNumber(then));
        } catch (ParseException e) {
            return -1;
        }
    }

    private static long dayNumber(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        long offset = c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET);
        return (ms + offset) / 86_400_000L;
    }

    static String agoWords(int days) {
        if (days <= 0) return "today";
        if (days == 1) return "yesterday";
        if (days < 7) return days + " days ago";
        if (days < 14) return "last week";
        if (days < 60) return (days / 7) + " weeks ago";
        return (days / 30) + " months ago";
    }
}
