package app.kynthos.home;

import android.content.Context;

/**
 * Which of the two TV homes is open (round 26): the Family home (apps first) or the Games home
 * (cinematic). The last one used is remembered through wake, reboot and updates; the very first start
 * opens the Family home and shows the key legend once. The choices are pure functions so they are unit
 * tested; load and save are thin wrappers over one SharedPreferences file.
 */
final class HomeChoice {
    static final String FAMILY = "family";
    static final String GAMES = "games";

    private static final String PREFS = "kynthos_home_choice";
    private static final String KEY_HOME = "home";
    private static final String KEY_LEGEND_SEEN = "legend_seen";

    private HomeChoice() {}

    /** The other home. Anything unknown counts as the Family home, so the other one is the Games home. */
    static String other(String home) {
        return GAMES.equals(home) ? FAMILY : GAMES;
    }

    /** The home to open for a saved value: the Games home only when it was saved, else Family (also for nothing saved). */
    /**
     * After a switch to {@code chosen}, the home that leaves (and is hidden once the motion ends). Decided
     * by the choice alone: during a switch both stages are on screen, so "which one is showing" cannot answer.
     */
    static String leavingAfterSwitchTo(String chosen) {
        return other(chosen);
    }

    static boolean isGames(String home) {
        return GAMES.equals(home);
    }

    static String initial(String saved) {
        return GAMES.equals(saved) ? GAMES : FAMILY;
    }

    /** Nothing saved yet: the first start on this TV. */
    static boolean isFirstRun(String saved) {
        return saved == null || saved.isEmpty();
    }

    /** The legend (OK options, Back quick menu, Home switch) is shown once, on the first run. */
    static boolean shouldShowLegend(boolean legendSeen) {
        return !legendSeen;
    }

    static String label(String home) {
        return GAMES.equals(home) ? "Games home" : "Family home";
    }

    /** The one line shown on first run: one meaning per button (design system section 8). */
    static final String LEGEND = "Hold OK for options, hold Back for the quick menu, hold Home to switch homes";

    /** The saved home, or null on the first run. */
    static String load(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HOME, null);
    }

    static void save(Context c, String home) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_HOME, initial(home)).apply();
    }

    static boolean legendSeen(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LEGEND_SEEN, false);
    }

    static void markLegendSeen(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_LEGEND_SEEN, true).apply();
    }
}
