package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Round 69: the notice above the remote's pad when the TV has forgotten this phone. Before it, the phone only said
 * "Set the remote up again" in a toast and offered no way to do that (the S24, 2026-11-15). "Pair again" opens the
 * existing set up screen. The notice goes away by itself once the TV answers again.
 */
final class RemoteForgotNotice {
    static final String TITLE = "The TV forgot this phone";
    static final String LINE = "Type a new code once and the remote works again.";
    static final String BUTTON = "Show a code on the TV";
    static final String TOAST = "The TV does not know this phone any more.";
    static final float PAD_ALPHA = 0.4f;

    interface Show {
        void show(boolean visible);
    }

    private RemoteForgotNotice() {}

    static View build(Activity a, Runnable pair) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = KynthosBlocks.cqw(a, 3.8f);
        box.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Color.argb(41, 255, 181, 71), Color.argb(26, 255, 45, 85)});
        bg.setCornerRadius(KynthosBlocks.cqw(a, 4.4f));
        bg.setStroke(Math.max(1, KynthosBlocks.cqw(a, 0.3f)), Color.argb(89, 255, 181, 71));
        box.setBackground(bg);
        box.addView(KynthosBlocks.text(a, TITLE, 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), KynthosUi.matchWidth());
        TextView line = KynthosBlocks.text(a, LINE, 3.6f, 0xFFE2DBE9, KynthosUi.Weight.REGULAR);
        line.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosBlocks.cqw(a, 0.8f);
        lp.bottomMargin = KynthosBlocks.cqw(a, 3f);
        box.addView(line, lp);
        TextView button = KynthosUi.button(a, BUTTON, KynthosUi.Kind.PRIMARY);
        button.setOnClickListener(v -> pair.run());
        box.addView(button, KynthosUi.matchWidth());
        box.setContentDescription(TITLE + ". " + LINE);
        return box;
    }

    /**
     * When the screen comes back into focus (after the set up screen closes) with the notice showing, asks the TV once:
     * a TV that answers on or off knows the phone again, so the notice and the dimmed pad go away.
     */
    static void hideWhenPaired(View notice, TvRemote tv, Show show) {
        ViewTreeObserver.OnWindowFocusChangeListener listener = hasFocus -> {
            if (!hasFocus || notice.getVisibility() != View.VISIBLE) return;
            tv.status((status, problem) -> {
                if (status != null && knowsPhone(status.state)) show.show(false);
            });
        };
        notice.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.getViewTreeObserver().addOnWindowFocusChangeListener(listener);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.getViewTreeObserver().removeOnWindowFocusChangeListener(listener);
            }
        });
    }

    /** True when the TV's answer means it accepted the phone (it answered on or off). Pure. */
    static boolean knowsPhone(TvRemote.State state) {
        return state == TvRemote.State.ON || state == TvRemote.State.OFF;
    }
}
