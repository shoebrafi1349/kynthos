package app.kynthos.home;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Round 96 "All PCs": the games of every paired PC as one list. The same game on two PCs is one entry that knows
 * which PCs have it (and the game key each PC uses), so Play can show a badge and the game page can offer "Play from".
 * Plain Java so it is unit tested.
 */
final class MergedLibrary {
    private MergedLibrary() {}

    /** One PC's game list. */
    static final class PcGames {
        final String pcId;
        final List<KynthosApi.LibraryEntry> games;

        PcGames(String pcId, List<KynthosApi.LibraryEntry> games) {
            this.pcId = pcId;
            this.games = games == null ? new ArrayList<KynthosApi.LibraryEntry>() : games;
        }
    }

    /** What two copies of one game have in common: its title without case, spaces and marks. */
    static String keyOf(KynthosApi.LibraryEntry g) {
        String t = g.title == null ? "" : g.title;
        String k = t.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
        return k.isEmpty() ? (g.game_key == null ? "" : g.game_key) : k;
    }

    /**
     * Merges the lists in the order given (the in-use PC first). The first copy of a game is the entry shown (its art,
     * its colour); {@code pc_ids} lists every PC with the game and {@code pc_keys} each PC's own game key.
     */
    static List<KynthosApi.LibraryEntry> merge(List<PcGames> lists) {
        Map<String, KynthosApi.LibraryEntry> byKey = new LinkedHashMap<>();
        for (PcGames pc : lists) {
            for (KynthosApi.LibraryEntry g : pc.games) {
                String k = keyOf(g);
                KynthosApi.LibraryEntry have = byKey.get(k);
                if (have == null) {
                    have = copy(g);
                    have.pc_ids = new ArrayList<>();
                    have.pc_keys = new LinkedHashMap<>();
                    byKey.put(k, have);
                }
                if (!have.pc_ids.contains(pc.pcId)) {
                    have.pc_ids.add(pc.pcId);
                    have.pc_keys.put(pc.pcId, g.game_key);
                }
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static KynthosApi.LibraryEntry copy(KynthosApi.LibraryEntry g) {
        KynthosApi.LibraryEntry c = new KynthosApi.LibraryEntry();
        c.game_key = g.game_key;
        c.title = g.title;
        c.is_desktop = g.is_desktop;
        c.display_name = g.display_name;
        c.apollo_uuid = g.apollo_uuid;
        c.orientation = g.orientation;
        c.exe_exists = g.exe_exists;
        c.kept = g.kept;
        c.can_reinstall = g.can_reinstall;
        c.store = g.store;
        c.cover = g.cover;
        c.update = g.update;
        c.light_color = g.light_color;
        c.lights_enabled = g.lights_enabled;
        c.light_mode = g.light_mode;
        c.light_profile_id = g.light_profile_id;
        c.collections = g.collections == null ? null : new ArrayList<>(g.collections);
        c.stream_profile = g.stream_profile;
        c.focus = g.focus == null ? null : g.focus.clone();
        c.logo_style = g.logo_style;
        return c;
    }

    /** "MY-PC", "Both PCs" (it is on every paired PC, two of them) or "3 PCs": the badge on a game's tile. */
    static String badge(KynthosApi.LibraryEntry g, Map<String, String> namesById) {
        if (g.pc_ids == null || g.pc_ids.isEmpty()) return null;
        if (g.pc_ids.size() == 1) {
            String n = namesById.get(g.pc_ids.get(0));
            return n == null ? "PC" : n;
        }
        return g.pc_ids.size() == 2 ? "Both PCs" : g.pc_ids.size() + " PCs";
    }

    /** The game key a given PC uses for this game, or null when that PC does not have it. */
    static String keyFor(KynthosApi.LibraryEntry g, String pcId) {
        if (g.pc_keys == null) return pcId == null ? g.game_key : null;
        return g.pc_keys.get(pcId);
    }

    /** The PC to open a tapped game on: the in-use PC when it has the game, else the first one that does. */
    static String pcToOpen(KynthosApi.LibraryEntry g, String inUseId) {
        if (g.pc_ids == null || g.pc_ids.isEmpty()) return inUseId;
        return g.pc_ids.contains(inUseId) ? inUseId : g.pc_ids.get(0);
    }
}
