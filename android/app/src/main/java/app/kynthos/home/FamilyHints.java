package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The Family home's key hints (round 53): what the keys do where the focus is, at the bottom left, and
 * "hold Home  Games home" at the bottom right. People can hide both from the gear's Settings ("Key hints").
 * The words are the approved page's LEG table; there is no Menu key on this remote, so nothing needs one.
 */
final class FamilyHints {
    enum Where { APP, MOVE, BAR, PANEL, PLAYER_PAUSED, PLAYER_PLAYING }

    private static final String PREFS = "kynthos_family";
    private static final String KEY = "hints";
    private static final float TEXT = 1.4f;

    private final TvUi ui;
    private LinearLayout legend;
    private LinearLayout games;
    private Where shown;

    FamilyHints(TvUi ui) {
        this.ui = ui;
    }

    static boolean enabled(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply();
    }

    /** The pairs (key, what it does) for each place, as on the page. */
    static String[][] pairs(Where w) {
        switch (w) {
            case MOVE:
                return new String[][]{{"◀︎ ▶︎", "move"}, {"OK", "done"}};
            case BAR:
                return new String[][]{{"OK", "open"}, {"Back", "back to your apps"}};
            case PANEL:
                return new String[][]{{"OK", "choose"}, {"Back", "close"}};
            case PLAYER_PAUSED:
                return new String[][]{{"OK", "play"}, {"Back", "back to your apps"}};
            case PLAYER_PLAYING:
                return new String[][]{{"OK", "pause"}, {"◀︎ ▶︎", "previous, next"}, {"Back", "back to your apps"}};
            default:
                return new String[][]{{"OK", "open"}, {"hold OK", "options"}, {"Back", "first app"}};
        }
    }

    View buildLegend() {
        legend = new LinearLayout(ui.a());
        legend.setOrientation(LinearLayout.HORIZONTAL);
        legend.setGravity(Gravity.CENTER_VERTICAL);
        return legend;
    }

    View buildGamesNote() {
        games = new LinearLayout(ui.a());
        games.setOrientation(LinearLayout.HORIZONTAL);
        games.setGravity(Gravity.CENTER_VERTICAL);
        games.addView(item("hold Home", "Games home"));
        return games;
    }

    void show(Where w) {
        if (legend == null || w == shown) return;
        shown = w;
        legend.removeAllViews();
        for (String[] p : pairs(w)) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (legend.getChildCount() > 0) lp.leftMargin = ui.cq(2.6f);
            legend.addView(item(p[0], p[1]), lp);
        }
    }

    /** Hidden by the Settings toggle: both the legend and the Games home note. */
    void setVisible(boolean on) {
        int v = on ? View.VISIBLE : View.INVISIBLE;
        if (legend != null) legend.setVisibility(v);
        if (games != null) games.setVisibility(v);
    }

    private View item(String key, String words) {
        LinearLayout it = new LinearLayout(ui.a());
        it.setOrientation(LinearLayout.HORIZONTAL);
        it.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = ui.text(key, 1.3f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        k.setPadding(ui.cq(0.8f), ui.cq(0.25f), ui.cq(0.8f), ui.cq(0.25f));
        GradientDrawable box = new GradientDrawable();
        box.setColor(TvUi.page(71));
        box.setStroke(Math.max(1, ui.cq(0.1f)), Color.argb(102, 255, 255, 255));
        box.setCornerRadius(ui.cq(0.6f));
        k.setBackground(box);
        it.addView(k);
        TextView w = ui.text(words, TEXT, (TvUi.TEXT & 0x00FFFFFF) | (214 << 24), KynthosUi.Weight.REGULAR, 1);
        w.setShadowLayer(ui.cq(0.6f), 0, ui.cq(0.1f), Color.argb(178, 0, 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = ui.cq(0.8f);
        it.addView(w, lp);
        return it;
    }
}
