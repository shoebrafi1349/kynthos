package app.kynthos.home;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The "what went wrong" sheet of round 84: a title, one sentence, a short checklist, Try again and Not now.
 * A plain Dialog docked to the bottom, because the stream screen has no Material theme.
 */
public final class FailSheet {
    private FailSheet() {}

    /** The sheet's widest size, so it stays phone-shaped on a landscape screen. */
    private static final int MAX_WIDTH_DP = 520;

    /** Shows the sheet for a failed start; {@code stage}, {@code errorCode} and {@code portFlags} come from the connection callback. */
    public static Dialog showFor(Activity a, int errorCode, int portFlags, String stage, String gameName, Runnable onRetry, Runnable onClose) {
        FailCopy copy = FailCopy.forError(errorCode, portFlags, stage, gameName)
                .localized(PcWord.isLaptopInUse(a));
        return show(a, copy, onRetry, secondAction(a, copy.second), onClose);
    }

    /**
     * What the second button does, or null when this phone cannot do it (the button is then left out):
     * wake sends the wake-up signal; Open it on the laptop shows the laptop's screen; Show me how opens the pairing steps.
     */
    private static Runnable secondAction(Activity a, FailCopy.Second second) {
        if (second == null) return null;
        switch (second) {
            case WAKE:
                KynthosConfig config = KynthosConfig.load(a);
                if (config == null || !KynthosWake.canWake(a)) return null;
                return () -> {
                    new Thread(() -> {
                        KynthosWake.send(a);
                    }, "kynthos-wake-send").start();
                    android.widget.Toast.makeText(a, PcWord.word(a, "Waking your laptop. Try the game again in about 20 seconds."),
                            android.widget.Toast.LENGTH_LONG).show();
                    a.finish();
                };
            case OPEN_LAPTOP:
                return () -> {
                    a.startActivity(new android.content.Intent(a, PcLiveActivity.class));
                    a.finish();
                };
            default:
                return () -> {
                    a.startActivity(new android.content.Intent(a, PairActivity.class));
                    a.finish();
                };
        }
    }

    static Dialog show(Activity a, FailCopy copy, Runnable onRetry, Runnable onSecond, Runnable onClose) {
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        float r = KynthosUi.dp(a, 26);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(KynthosBlocks.SHEET); // opaque: the stream's touch controls must not show through
        bg.setStroke(1, KynthosUi.BORDER);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        body.setBackground(bg);
        int pad = KynthosUi.dp(a, 20);
        body.setPadding(pad, pad, pad, pad + KynthosUi.dp(a, 6));

        body.addView(KynthosUi.text(a, copy.title, 18, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2), KynthosUi.matchWidth());
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosUi.dp(a, 6);
        body.addView(KynthosUi.text(a, copy.body, 14, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 4), bp);
        for (String check : copy.checks) {
            LinearLayout.LayoutParams cp = KynthosUi.matchWidth();
            cp.topMargin = KynthosUi.dp(a, 6);
            body.addView(KynthosUi.text(a, "•  " + check, 14, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 2), cp);
        }

        TextView retry = pill(a, "Try again", true);
        retry.setOnClickListener(v -> {
            d.dismiss();
            onRetry.run();
        });
        LinearLayout.LayoutParams rp = KynthosUi.matchWidth();
        rp.topMargin = KynthosUi.dp(a, 16);
        body.addView(retry, rp);

        final boolean[] acted = {false};
        if (onSecond != null && copy.second != null) {
            TextView second = pill(a, PcWord.word(a, copy.second.label), false);
            second.setOnClickListener(v -> {
                acted[0] = true; // the action leaves this screen itself: no second finish
                d.dismiss();
                onSecond.run();
            });
            LinearLayout.LayoutParams sp = KynthosUi.matchWidth();
            sp.topMargin = KynthosUi.dp(a, 8);
            body.addView(second, sp);
        }

        TextView close = pill(a, "Not now", false);
        close.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams cl = KynthosUi.matchWidth();
        cl.topMargin = KynthosUi.dp(a, 8);
        body.addView(close, cl);

        // In landscape the sheet would run off the bottom: it scrolls, and it never grows wider than a phone.
        android.widget.ScrollView scroll = new android.widget.ScrollView(a);
        scroll.addView(body);
        d.setContentView(scroll);
        d.setOnDismissListener(x -> {
            if (!acted[0]) onClose.run();
        });
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = a.getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.min(screenW, KynthosUi.dp(a, MAX_WIDTH_DP)), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.6f);
        }
        d.show();
        KynthosMotion.enter(body, 0);
        return d;
    }

    private static TextView pill(Activity a, String label, boolean primary) {
        TextView t = KynthosUi.text(a, label, 15, primary ? KynthosUi.DAY_INK : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setGravity(Gravity.CENTER);
        t.setBackground(primary ? KynthosUi.rounded(KynthosUi.DAY, 0, 99, a) : KynthosUi.rounded(KynthosUi.SURFACE_2, KynthosUi.BORDER, 99, a));
        t.setPadding(0, KynthosUi.dp(a, 14), 0, KynthosUi.dp(a, 14));
        KynthosViews.focusable(t);
        KynthosMotion.press(t);
        return t;
    }
}
