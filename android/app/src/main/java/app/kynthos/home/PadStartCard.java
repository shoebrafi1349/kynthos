package app.kynthos.home;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * The card for starting a game straight from the controller (round 24, 3b): which game and which PC
 * with a bar while the stream starts and B to cancel; or, when the PC is asleep, a choice to wake it
 * first (A) or cancel (B). The caller owns what happens after the card.
 */
final class PadStartCard {
    private static final int BAR_MAX = 1000;

    private PadStartCard() {}

    /** "Starting" card; {@code onCancel} runs when B, Back or a tap outside closes it. Returns the dialog; dismiss it when the stream starts. */
    static Dialog starting(Activity a, String pcName, String title, long startsInMs, Runnable onCancel) {
        LinearLayout card = card(a);
        card.addView(KynthosUi.text(a, ("Starting on " + pcName).toUpperCase(java.util.Locale.US), 10.5f, KynthosUi.SHINE, KynthosUi.Weight.MONO, 1));
        card.addView(KynthosUi.text(a, title, 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2), top(a, 4));
        card.addView(KynthosUi.tiny(a, "Stream starts in about " + Math.max(1, Math.round(startsInMs / 1000f)) + " s"), top(a, 2));
        ProgressBar bar = KynthosUi.bar(a, 0, false);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(a, 6));
        barLp.topMargin = KynthosUi.dp(a, 10);
        card.addView(bar, barLp);
        ObjectAnimator.ofInt(bar, "progress", 0, BAR_MAX).setDuration(startsInMs).start();
        TextView cancel = KynthosUi.button(a, "B  Cancel", KynthosUi.Kind.DANGER);
        card.addView(cancel, top(a, 12));
        Dialog d = dialog(a, card, onCancel, null);
        cancel.setOnClickListener(v -> d.cancel());
        return d;
    }

    /** "Asleep" card: A wakes the PC and starts the game, B cancels. */
    static Dialog asleep(Activity a, String pcName, String title, Runnable onWake, Runnable onCancel) {
        LinearLayout card = card(a);
        card.addView(KynthosUi.text(a, (pcName + " is asleep").toUpperCase(java.util.Locale.US), 10.5f, KynthosUi.WARN, KynthosUi.Weight.MONO, 1));
        card.addView(KynthosUi.text(a, "Wake the PC and start " + title + "?", 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 3), top(a, 4));
        card.addView(KynthosUi.tiny(a, "This takes about 30 seconds"), top(a, 2));
        TextView cancel = KynthosUi.button(a, "B  Cancel", KynthosUi.Kind.NORMAL);
        TextView wake = KynthosUi.button(a, "A  Wake and start", KynthosUi.Kind.PRIMARY);
        card.addView(KynthosUi.buttons(a, cancel, wake), top(a, 14));
        Dialog d = dialog(a, card, onCancel, onWake);
        cancel.setOnClickListener(v -> d.cancel());
        wake.setOnClickListener(v -> {
            d.dismiss();
            onWake.run();
        });
        return d;
    }

    private static LinearLayout card(Activity a) {
        LinearLayout card = KynthosUi.card(a);
        card.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 20, a));
        int p = KynthosUi.dp(a, 20);
        card.setPadding(p, p, p, p);
        return card;
    }

    private static LinearLayout.LayoutParams top(Activity a, int dp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, dp);
        return lp;
    }

    /** A centred card over a dimmed screen. B closes it (cancel); A runs {@code onA} when there is one. */
    private static Dialog dialog(Activity a, LinearLayout card, Runnable onCancel, Runnable onA) {
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(card);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            d.getWindow().setLayout(KynthosUi.dp(a, 340), android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            d.getWindow().setDimAmount(0.66f);
        }
        d.setCanceledOnTouchOutside(true);
        d.setOnCancelListener(x -> onCancel.run());
        d.setOnKeyListener((x, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_BUTTON_B) {
                d.cancel();
                return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_A && onA != null) {
                d.dismiss();
                onA.run();
                return true;
            }
            return false;
        });
        return d;
    }
}
