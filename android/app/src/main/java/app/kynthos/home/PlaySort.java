package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Play tab's sort chip (round 57, "Recent"): most recently played, A to Z, or most played. The choice is
 * remembered on this phone. The order comes from the PC's play history; a game never played goes last.
 */
final class PlaySort {
    private static final String PREFS = "kynthos_play_sort";
    private static final String KEY = "mode";

    enum Mode {
        RECENT("Recent", "Sorted by most recently played"),
        A_TO_Z("A to Z", "Sorted A to Z"),
        MOST_PLAYED("Most played", "Sorted by most played");

        final String label;
        final String message;

        Mode(String label, String message) {
            this.label = label;
            this.message = message;
        }

        /** The mode the chip shows after a tap. */
        Mode next() {
            Mode[] all = values();
            return all[(ordinal() + 1) % all.length];
        }

        /** The mode saved under a name; anything unknown is Recent. */
        static Mode of(String name) {
            for (Mode m : values()) {
                if (m.name().equals(name)) return m;
            }
            return RECENT;
        }
    }

    private PlaySort() {}

    /** The games in the order of the mode. The input is not changed. Null-safe. */
    static List<KynthosApi.LibraryEntry> sorted(List<KynthosApi.LibraryEntry> games, KynthosApi.History history, Mode mode) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        if (games == null) return out;
        out.addAll(games);
        Map<String, KynthosApi.PlayedGame> byUuid = new HashMap<>();
        if (history != null && history.games != null) {
            for (KynthosApi.PlayedGame p : history.games) {
                if (p != null && p.app_uuid != null) byUuid.put(p.app_uuid, p);
            }
        }
        Comparator<KynthosApi.LibraryEntry> byTitle = (a, b) -> title(a).compareToIgnoreCase(title(b));
        Comparator<KynthosApi.LibraryEntry> order;
        if (mode == Mode.A_TO_Z) {
            order = byTitle;
        } else if (mode == Mode.MOST_PLAYED) {
            order = (a, b) -> Long.compare(seconds(byUuid, b), seconds(byUuid, a));
            order = order.thenComparing(byTitle);
        } else {
            order = (a, b) -> Long.compare(last(byUuid, b), last(byUuid, a));
            order = order.thenComparing(byTitle);
        }
        Collections.sort(out, order);
        return out;
    }

    private static String title(KynthosApi.LibraryEntry g) {
        return g == null || g.title == null ? "" : g.title;
    }

    private static long seconds(Map<String, KynthosApi.PlayedGame> byUuid, KynthosApi.LibraryEntry g) {
        KynthosApi.PlayedGame p = g == null ? null : byUuid.get(g.apollo_uuid);
        return p == null ? 0L : p.total_seconds;
    }

    private static long last(Map<String, KynthosApi.PlayedGame> byUuid, KynthosApi.LibraryEntry g) {
        KynthosApi.PlayedGame p = g == null ? null : byUuid.get(g.apollo_uuid);
        return p == null || p.last_played == null ? 0L : GamePageLogic.parseIsoTimestamp(p.last_played);
    }

    static Mode saved(Context c) {
        return Mode.of(prefs(c).getString(KEY, null));
    }

    static void save(Context c, Mode mode) {
        prefs(c).edit().putString(KEY, mode.name()).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
