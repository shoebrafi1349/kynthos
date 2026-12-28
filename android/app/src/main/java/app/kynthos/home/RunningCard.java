package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The small card on the Play tab for the open desktop, or a running program that is not in the library. */
final class RunningCard {
    private RunningCard() {}

    static LinearLayout build(Activity a, boolean desktop, String name, String line, Runnable resume, Runnable quit) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosUi.dp(a, 14);
        card.setPadding(p, p, p, p);

        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(KynthosBlocks.icon(a, KynthosBlocks.Icon.MONITOR, 6f, KynthosUi.ACCENT));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosUi.text(a, LeftRunning.cardTitle(desktop, name), 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2));
        words.addView(KynthosUi.text(a, line, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2));
        LinearLayout.LayoutParams wp = KynthosUi.grow();
        wp.setMarginStart(KynthosUi.dp(a, 12));
        top.addView(words, wp);
        card.addView(top, KynthosUi.matchWidth());

        LinearLayout buttons = new LinearLayout(a);
        TextView back = KynthosBlocks.button(a, LeftRunning.resumeLabel(desktop), true);
        back.setOnClickListener(v -> resume.run());
        KynthosMotion.press(back);
        buttons.addView(back, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView end = KynthosBlocks.button(a, LeftRunning.quitLabel(desktop), false);
        end.setOnClickListener(v -> quit.run());
        KynthosMotion.press(end);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ep.setMarginStart(KynthosUi.dp(a, 8));
        buttons.addView(end, ep);
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosUi.dp(a, 12);
        card.addView(buttons, bp);
        return card;
    }
}
