package app.kynthos.home;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The row frame both homes use for the rows they add (Tonight, the one Games row): a label line (with an
 * optional control beside it, like the Watch / Play switch) over one horizontal strip of cards. The
 * strip is the second child, as KynthosLauncherActivity.itemsOf expects. Sizes follow the design system.
 */
final class HomeRows {
    /** Height (cq) of the label line, label top to the cards' top. */
    static final float LABEL_LINE_CQ = 3.4f;
    /** Gap (cq) between cards in a strip. */
    static final float CARD_GAP_CQ = 1.6f;

    private HomeRows() {}

    /** A row: {@code title}, then {@code beside} (may be null) on the same line, then the cards in {@code items}. */
    static LinearLayout section(HomeHost host, String title, View beside, LinearLayout items) {
        TvUi ui = host.ui();
        android.content.Context c = host.activity();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClipChildren(false);
        TextView t = ui.text(title, TvTokens.ROW_LABEL_CQ, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1);
        t.setIncludeFontPadding(false);
        head.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (beside != null) {
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.setMarginStart(ui.cq(1.6f));
            head.addView(beside, bp);
        }
        box.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(LABEL_LINE_CQ)));
        HorizontalScrollView sv = new HorizontalScrollView(c);
        sv.setHorizontalScrollBarEnabled(false);
        sv.setClipChildren(false);
        sv.setClipToPadding(false);
        items.setClipChildren(false);
        items.setClipToPadding(false);
        items.setPadding(ui.cq(0.4f), ui.cq(0.6f), ui.cq(4), ui.cq(0.6f));
        sv.addView(items);
        box.addView(sv);
        return box;
    }

    static void addCard(TvUi ui, LinearLayout items, View card, float wCq, float hCq) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.cq(wCq), ui.cq(hCq));
        if (items.getChildCount() > 0) lp.setMarginStart(ui.cq(CARD_GAP_CQ));
        items.addView(card, lp);
    }
}
