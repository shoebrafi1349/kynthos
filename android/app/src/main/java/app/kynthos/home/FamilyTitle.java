package app.kynthos.home;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The Family home's title block (round 26): a small coloured kick line and the focused tile's name in big,
 * light type, in the band above the first row. The words come from HomeText; this class only draws
 * them and follows the focus. It is never focusable and rests while the Games home is up.
 */
final class FamilyTitle implements HomeText.Lookup {
    /** Where the block starts (cq from the top), just under the status line. */
    static final float TOP_CQ = 8.4f;
    private static final float KICK_CQ = 1.05f;
    private static final float NAME_CQ = 3.6f;

    private final HomeHost host;
    private LinearLayout block;
    private TextView kick;
    private TextView name;

    FamilyTitle(HomeHost host) {
        this.host = host;
    }

    /** Adds the block to the launcher's root at child position {@code index}. */
    void attach(FrameLayout root, int index) {
        TvUi ui = host.ui();
        block = new LinearLayout(host.activity());
        block.setOrientation(LinearLayout.VERTICAL);
        block.setFocusable(false);
        kick = ui.text("", KICK_CQ, TvUi.ACCENT, KynthosUi.Weight.MEDIUM, 1);
        name = ui.text("", NAME_CQ, TvUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        name.setIncludeFontPadding(false);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        block.addView(kick, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = ui.cq(0.3f);
        block.addView(name, np);
        int side = ui.cq(TvTokens.SAFE_MARGIN_CQ);
        root.addView(block, index, TvUi.at(side, ui.cq(TOP_CQ), ui.screenW - 2 * side, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** The Family home shows it; the Games home does not. */
    void setVisible(boolean on) {
        if (block != null) block.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** Focus moved: follow a home tile; anything else leaves the block as it is. */
    void onFocus(View now) {
        if (block == null || now == null || !(now.getTag() instanceof String)) return;
        HomeText.Title t = HomeText.forTag((String) now.getTag(), this);
        if (t == null) return;
        kick.setText(t.kick);
        name.setText(t.name);
    }

    @Override
    public String appName(String pkg) {
        if (LauncherStore.KYNTHOS_TILE.equals(pkg)) return "Kynthos";
        return host.store().apps.containsKey(pkg) ? host.store().label(pkg) : null;
    }

    @Override
    public String gameTitle(String gameKey) {
        for (KynthosApi.LibraryEntry g : host.games()) {
            if (gameKey != null && gameKey.equals(g.game_key)) return g.title == null ? null : KynthosLaunch.cleanName(g);
        }
        return null;
    }
}
