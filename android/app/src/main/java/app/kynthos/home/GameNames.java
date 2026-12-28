package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The names of the PC's games by their host app uuid, kept on the TV so lists that only hold the uuid (a game's own
 * stream quality) can say which game they mean, on the TV's Settings and on the phone's page, even when the PC is off.
 */
final class GameNames {
    private static final String PREFS = "kynthos_game_names";

    private GameNames() {}

    /** Remembers every game that has a uuid and a title. */
    static void remember(Context c, KynthosApi.LibraryEntry[] library) {
        if (library == null) return;
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        for (KynthosApi.LibraryEntry g : library) {
            if (g != null && g.apollo_uuid != null && !g.apollo_uuid.isEmpty() && g.title != null) {
                e.putString(g.apollo_uuid, KynthosLaunch.cleanName(g));
            }
        }
        e.apply();
    }

    /** The game's name, or "A game" when it is not known (yet). */
    static String name(Context c, String key) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, "A game");
    }
}
