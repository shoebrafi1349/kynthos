package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Games the TV home screen hides ("Hide from Games" on hold OK). The choice is kept on the TV only,
 * so it can be undone from the hidden panel; the PC's library is not touched. Game key -> title.
 */
final class HiddenGames {
    private static final String PREFS = "kynthos_hidden_games";

    private HiddenGames() {}

    /** The games without the hidden ones, in their order. Null-safe. */
    static List<KynthosApi.LibraryEntry> without(List<KynthosApi.LibraryEntry> all, Set<String> hiddenKeys) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        if (all == null) return out;
        for (KynthosApi.LibraryEntry g : all) {
            if (g != null && (hiddenKeys == null || g.game_key == null || !hiddenKeys.contains(g.game_key))) out.add(g);
        }
        return out;
    }

    /** One line of the hidden panel: a game hidden on this TV, on the PC, or both. */
    static final class Row {
        final String key;
        final String title;
        final boolean onTv;
        final boolean onPc;

        Row(String key, String title, boolean onTv, boolean onPc) {
            this.key = key;
            this.title = title;
            this.onTv = onTv;
            this.onPc = onPc;
        }
    }

    /** The PC's answer as key to title: empty keys and repeats dropped, a missing title becomes the key. Null-safe. */
    static Map<String, String> fromPc(KynthosApi.HiddenList answer) {
        Map<String, String> out = new LinkedHashMap<>();
        if (answer == null || answer.games == null) return out;
        for (KynthosApi.HiddenGame g : answer.games) {
            if (g == null || g.gameKey == null || g.gameKey.trim().isEmpty() || out.containsKey(g.gameKey)) continue;
            out.put(g.gameKey, g.title == null || g.title.trim().isEmpty() ? g.gameKey : g.title);
        }
        return out;
    }

    /**
     * Both lists as panel lines: the TV's own first (saved order), then games hidden only on the PC.
     * A game hidden in both places is one line, and showing it clears both. The TV's title wins.
     */
    static List<Row> merge(Map<String, String> tv, Map<String, String> pc) {
        List<Row> rows = new ArrayList<>();
        if (tv != null) {
            for (Map.Entry<String, String> e : tv.entrySet()) {
                rows.add(new Row(e.getKey(), e.getValue(), true, pc != null && pc.containsKey(e.getKey())));
            }
        }
        if (pc != null) {
            for (Map.Entry<String, String> e : pc.entrySet()) {
                if (tv == null || !tv.containsKey(e.getKey())) rows.add(new Row(e.getKey(), e.getValue(), false, true));
            }
        }
        return rows;
    }

    /** The line under the phone's Settings row: "none hidden", "1 hidden", "3 hidden". */
    static String countLine(int hidden) {
        return hidden <= 0 ? "none hidden" : hidden + " hidden";
    }

    /** True when the PC has no such route (an older PC): the section is then left out without a word. */
    static boolean isUnsupported(Throwable failure) {
        return failure instanceof KynthosApi.ApiException && ((KynthosApi.ApiException) failure).status == 404;
    }

    /** Game key to title, as saved. */
    static Map<String, String> all(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            out.put(e.getKey(), String.valueOf(e.getValue()));
        }
        return out;
    }

    static void hide(Context c, String gameKey, String title) {
        if (gameKey == null || gameKey.isEmpty()) return;
        prefs(c).edit().putString(gameKey, title == null ? gameKey : title).apply();
    }

    static void unhide(Context c, String gameKey) {
        if (gameKey == null) return;
        prefs(c).edit().remove(gameKey).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
