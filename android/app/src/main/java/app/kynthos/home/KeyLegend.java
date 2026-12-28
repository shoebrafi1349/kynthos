package app.kynthos.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The key legend along the bottom of the home screen (round-14 mock-up, "the key legend in every
 * screen"): a small key chip and a plain word for each thing the remote can do right now. It
 * only names keys every remote has: OK, hold OK, Back, hold Back, Home, drawer key and the arrows.
 */
final class KeyLegend {
    /** What is focused, which decides the words. */
    enum Mode { TILE, APP, NOW_PLAYING, GAMES }

    /** The focus tag a Now Playing card carries, so the legend can follow it (set by the music card). */
    static final String NOW_PLAYING_TAG = "nowplaying";

    private KeyLegend() {}

    /** The (key, text) pairs for a focus. */
    static String[][] entries(Mode mode, String padKind) {
        boolean remote = PadHints.REMOTE.equals(padKind);
        boolean ps = PadHints.PLAYSTATION.equals(padKind);
        String ok = remote ? "OK" : ps ? "✕" : "A";
        String hold = "hold " + ok;
        String back = remote ? "Back" : ps ? "○" : "B";
        String quick = quickKey(padKind);
        String drawer = drawerKey(padKind);
        switch (mode) {
            case NOW_PLAYING:
                return new String[][]{{ok, "play or pause"}, {hold, "open player"}, {"◀︎ ▶︎", "skip"}, {quick, "quick menu"}, {drawer, "all apps"}};
            case GAMES:
                return new String[][]{{"◀︎ ▶︎ ▲ ▼", "move"}, {ok, "play"}, {hold, "options"}, {quick, "quick menu"}, {drawer, "all apps"}};
            case APP:
                return new String[][]{{ok, "open"}, {hold, "options"}, {back, "to top"}, {quick, "quick menu"}, {drawer, "all apps"}};
            default:
                return new String[][]{{ok, "play"}, {hold, "options"}, {back, "to top"}, {quick, "quick menu"}, {drawer, "all apps"}};
        }
    }

    /** The key that opens the all apps drawer: ☰ on the remote, Y on Xbox pad, △ on PlayStation pad. */
    static String drawerKey(String padKind) {
        if (PadHints.REMOTE.equals(padKind)) return "☰";
        return PadHints.PLAYSTATION.equals(padKind) ? "△" : "Y";
    }

    /** The key that opens the quick menu: hold Back on the remote, Start (Options on a PlayStation pad) on a pad. */
    static String quickKey(String padKind) {
        if (PadHints.REMOTE.equals(padKind)) return "hold Back";
        return PadHints.PLAYSTATION.equals(padKind) ? "Options" : "Start";
    }

    /**
     * The legend of the quick menu (design system section 8): hold OK for options, the quick menu
     * key, hold Home to switch homes, and the drawer key.
     */
    static String[][] quickPanel(String padKind, boolean homesSwitchable) {
        boolean remote = PadHints.REMOTE.equals(padKind);
        boolean ps = PadHints.PLAYSTATION.equals(padKind);
        String ok = remote ? "OK" : ps ? "✕" : "A";
        String home = remote ? "Home" : ps ? "PS" : "Guide";
        String drawer = drawerKey(padKind);
        if (!homesSwitchable) {
            return new String[][]{{"hold " + ok, "options"}, {quickKey(padKind), "quick menu"}, {drawer, "all apps"}};
        }
        return new String[][]{{"hold " + ok, "options"}, {quickKey(padKind), "quick menu"}, {"hold " + home, "switch homes"}, {drawer, "all apps"}};
    }

    /** One legend line from (key, text) pairs, right aligned like the mock-up's .legend. */
    static LinearLayout row(Context c, TvUi ui, String[][] pairs) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        for (int i = 0; i < pairs.length; i++) {
            TextView key = ui.info(pairs[i][0], TvTokens.INFO_MIN_CQ, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
            key.setPadding(ui.cq(0.5f), ui.cq(0.1f), ui.cq(0.5f), ui.cq(0.1f));
            GradientDrawable box = new GradientDrawable();
            box.setColor(android.graphics.Color.argb(31, 255, 255, 255));
            box.setCornerRadius(ui.cq(0.4f));
            key.setBackground(box);
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) kp.setMarginStart(ui.cq(2f));
            row.addView(key, kp);
            TextView what = ui.info(pairs[i][1], TvTokens.INFO_MIN_CQ, TvUi.MUTED, KynthosUi.Weight.MEDIUM, 1);
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wp.setMarginStart(ui.cq(0.5f));
            row.addView(what, wp);
        }
        return row;
    }
}
