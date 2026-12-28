package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Windows Desktop tile of the TV (round 64, tab 4, option b): last on the Games home wheel (the Family home
 * stays game-free). It is the host's "Windows Desktop" entry, the one the
 * phone's Desktop card opens. This class holds the pure rules (when it shows, where it goes, what hold OK
 * offers); the homes draw it and the launcher starts it. Unit tested.
 */
final class DesktopTile {
    /** The blue of the Windows tile (the mock-up's gradient: deep, mid and light). */
    static final int BLUE_DEEP = 0xFF0A3D91;
    static final int BLUE_MID = 0xFF0078D4;
    static final int BLUE_LIGHT = 0xFF4CC2FF;

    /** What hold OK on the tile offers, in order. */
    enum Option {
        SHARPER("Sharper picture"),
        QUIT("Quit the session");

        final String label;

        Option(String label) {
            this.label = label;
        }
    }

    private DesktopTile() {}

    /** The host's Windows Desktop entry's uuid, or null: the built-in Desktop alone does not count (the tile hides). */
    static String uuidFrom(List<KynthosApi.ApolloApp> hostApps) {
        KynthosApi.ApolloApp app = appFrom(hostApps);
        return app == null ? null : app.uuid;
    }

    /** The app behind {@link #uuidFrom}: a desktop that is not the built-in one. */
    static KynthosApi.ApolloApp appFrom(List<KynthosApi.ApolloApp> hostApps) {
        if (hostApps == null) return null;
        for (KynthosApi.ApolloApp app : hostApps) {
            if (KynthosLaunch.isDesktopEntry(app) && app.uuid != null && !app.uuid.isEmpty()
                    && KynthosLaunch.desktopRank(app.name) != 1) return app;
        }
        return null;
    }

    /** The entry the tile launches, or null when the host has no Windows Desktop (no tile). */
    static KynthosApi.LibraryEntry entry(String uuid) {
        return entry(uuid, null, null);
    }

    /** {@code isDesktop} and {@code displayName} are what the PC said of the app (null from an older PC). */
    static KynthosApi.LibraryEntry entry(String uuid, Boolean isDesktop, String displayName) {
        if (uuid == null || uuid.isEmpty()) return null;
        KynthosApi.LibraryEntry e = new KynthosApi.LibraryEntry();
        e.apollo_uuid = uuid;
        e.title = KynthosLaunch.WINDOWS_DESKTOP;
        e.orientation = "landscape";
        e.is_desktop = isDesktop;
        e.display_name = displayName;
        return e;
    }

    /** True for the entry {@link #entry} made: an app of the host, not a library game (no game key). */
    static boolean isTile(KynthosApi.LibraryEntry e) {
        return e != null && e.game_key == null && KynthosLaunch.isDesktopEntry(e);
    }

    /**
     * The key to ask the PC for the entry's pictures by, or null to ask for none. The tile asks only a PC that
     * sends is_desktop: an older one would answer with whatever matches the name.
     */
    static String artKey(KynthosApi.LibraryEntry e) {
        if (!isTile(e)) return e.game_key;
        return Boolean.TRUE.equals(e.is_desktop) ? "apollo:" + e.apollo_uuid : null;
    }

    /** {@code items} with {@code tile} added last; unchanged when there is no tile. The input list is not touched. */
    static <T> List<T> withTileLast(List<T> items, T tile) {
        List<T> out = new ArrayList<>(items);
        if (tile != null) out.add(tile);
        return out;
    }

    /** The games with the tile last; the library's own row for the same desktop is left out, so it shows once. */
    static List<KynthosApi.LibraryEntry> gamesWithTile(List<KynthosApi.LibraryEntry> games, KynthosApi.LibraryEntry tile) {
        List<KynthosApi.LibraryEntry> out = new ArrayList<>();
        for (KynthosApi.LibraryEntry g : games) {
            if (tile == null || g.apollo_uuid == null || !g.apollo_uuid.equalsIgnoreCase(tile.apollo_uuid)) out.add(g);
        }
        return withTileLast(out, tile);
    }

    static List<Option> options() {
        return Collections.unmodifiableList(java.util.Arrays.asList(Option.SHARPER, Option.QUIT));
    }
}
