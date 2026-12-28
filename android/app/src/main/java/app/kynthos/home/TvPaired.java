package app.kynthos.home;

import android.content.Context;

/**
 * Round 90: whether this phone has a TV, and what that changes. With no TV paired the tab bar shows only Play and
 * Home, Home offers a "Have an Android TV?" card (until it is closed for good), and Settings has "Connect a TV".
 * "Paired" is read from state that already exists: the phone's remote pairing with the TV, or a TV address saved
 * after a pairing. The rules are pure; the context helpers only read and write the two saved values.
 */
final class TvPaired {
    private static final String PREFS = "kynthos_phone";
    private static final String KEY_CARD_HIDDEN = "tv_card_hidden";

    /** KynthosActivity's tab ids. */
    static final int TAB_PLAY = 0;
    static final int TAB_TV = 1;
    static final int TAB_HOME = 2;

    private TvPaired() {}

    /** The tab ids the bar shows, in order: the TV tab only once a TV is paired. */
    static int[] visibleTabs(boolean tvPaired) {
        return tvPaired ? new int[]{TAB_PLAY, TAB_TV, TAB_HOME} : new int[]{TAB_PLAY, TAB_HOME};
    }

    /** The tab to land on: a request for the TV tab with no TV paired goes to Home. */
    static int landingTab(int wanted, boolean tvPaired) {
        return wanted == TAB_TV && !tvPaired ? TAB_HOME : wanted;
    }

    /** The Home card shows while no TV is paired and it was not closed. */
    static boolean cardShown(boolean tvPaired, boolean cardHidden) {
        return !tvPaired && !cardHidden;
    }

    /** "Open the full guide" needs an address. */
    static boolean hasGuide(String url) {
        return url != null && !url.trim().isEmpty();
    }

    static boolean isPaired(Context c) {
        return GoogleRemoteIdentity.of(c).isPaired();
    }

    static boolean cardHidden(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CARD_HIDDEN, false);
    }

    static void hideCard(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CARD_HIDDEN, true).apply();
    }
}
