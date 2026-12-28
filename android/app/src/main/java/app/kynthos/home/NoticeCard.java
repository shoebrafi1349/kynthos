package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Round 131: the one small card that says what is wrong with the PC and offers the way out. The games stay on the
 * screen around it; it takes the place of the full pages of {@link StatePage} on the Play tab.
 */
final class NoticeCard {
    private NoticeCard() {}

    static LinearLayout build(Activity a, int tone, KynthosPcState.Page page, StatePage.OnAct onAct) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosUi.cardShape(KynthosUi.SURFACE, KynthosBlocks.cqw(a, 4.4f)));
        int p = KynthosUi.dp(a, 16);
        card.setPadding(p, p, p, p);

        LinearLayout top = new LinearLayout(a);
        TextView dot = KynthosUi.text(a, "\u25CF", 14, tone, KynthosUi.Weight.REGULAR, 1);
        top.addView(dot);
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosUi.text(a, page.title, 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 3));
        if (page.body != null && !page.body.isEmpty()) {
            words.addView(KynthosUi.text(a, page.body, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 6));
        }
        LinearLayout.LayoutParams wp = KynthosUi.grow();
        wp.setMarginStart(KynthosUi.dp(a, 10));
        top.addView(words, wp);
        card.addView(top, KynthosUi.matchWidth());

        if (!page.acts.isEmpty()) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < page.acts.size(); i++) {
                KynthosPcState.Act act = page.acts.get(i);
                View b = KynthosBlocks.button(a, act.label, i == 0);
                b.setOnClickListener(v -> onAct.act(act));
                KynthosMotion.press(b);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) lp.setMarginStart(KynthosUi.dp(a, 8));
                row.addView(b, lp);
            }
            LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
            rp.topMargin = KynthosUi.dp(a, 12);
            card.addView(row, rp);
        }
        return card;
    }
}
