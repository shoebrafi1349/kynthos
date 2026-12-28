package app.kynthos.home;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import app.kynthos.home.KynthosPcState.Act;
import app.kynthos.home.KynthosPcState.Page;

/**
 * The round 16 empty and error pages (2a, 2b, 2d): a round mark, a title, a line of text and pill buttons,
 * all in the theme's tokens. {@link #loading} is the quiet progress line shown before the first answer.
 */
final class StatePage {
    interface OnAct {
        void act(Act act);
    }

    private StatePage() {}

    /** The page: the first button is the filled one, the others are quiet. */
    static LinearLayout build(Activity a, Page page, OnAct onAct) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(KynthosUi.dp(a, 28), KynthosUi.dp(a, 24), KynthosUi.dp(a, 28), KynthosUi.dp(a, 24));

        TextView orb = KynthosUi.text(a, page.mark, 30, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 1);
        orb.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(KynthosUi.ACCENT_DIM);
        ring.setStroke(KynthosUi.dp(a, 1), KynthosUi.ACCENT_DEEP);
        orb.setBackground(ring);
        box.addView(orb, new LinearLayout.LayoutParams(KynthosUi.dp(a, 72), KynthosUi.dp(a, 72)));

        TextView title = KynthosUi.text(a, page.title, 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.topMargin = KynthosUi.dp(a, 14);
        box.addView(title, tp);

        TextView body = KynthosUi.text(a, page.body, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 5);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosUi.dp(a, 6);
        box.addView(body, bp);

        if (!page.acts.isEmpty()) {
            LinearLayout row = KynthosUi.row(a);
            row.setGravity(Gravity.CENTER);
            for (int i = 0; i < page.acts.size(); i++) {
                Act act = page.acts.get(i);
                TextView b = KynthosUi.button(a, act.label, i == 0 ? KynthosUi.Kind.PRIMARY : KynthosUi.Kind.NORMAL);
                b.setPadding(KynthosUi.dp(a, 20), KynthosUi.dp(a, 10), KynthosUi.dp(a, 20), KynthosUi.dp(a, 10));
                b.setOnClickListener(v -> onAct.act(act));
                LinearLayout.LayoutParams lp = KynthosUi.wrap();
                if (i > 0) lp.setMarginStart(KynthosUi.dp(a, 8));
                row.addView(b, lp);
            }
            LinearLayout.LayoutParams rp = KynthosUi.wrap();
            rp.topMargin = KynthosUi.dp(a, 18);
            box.addView(row, rp);
        }
        return box;
    }

    /** A thin moving line with a small caption: nothing else on the page, so nothing flashes. */
    static View loading(Activity a, String caption) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(KynthosUi.dp(a, 40), KynthosUi.dp(a, 48), KynthosUi.dp(a, 40), KynthosUi.dp(a, 24));
        ProgressBar line = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        line.setIndeterminate(true);
        line.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(KynthosUi.ACCENT));
        box.addView(line, new LinearLayout.LayoutParams(KynthosUi.dp(a, 140), KynthosUi.dp(a, 4)));
        TextView text = KynthosUi.tiny(a, caption);
        text.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = KynthosUi.wrap();
        tp.topMargin = KynthosUi.dp(a, 10);
        box.addView(text, tp);
        return box;
    }
}
