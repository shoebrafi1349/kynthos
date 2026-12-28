package app.kynthos.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;

/** The TV side of the "lost its screen" check (round-18 frames 2a and 2b). */
final class ScreenLostTv {
    private ScreenLostTv() {}

    /** 2a: the question. "Start again" has the focus; Cancel and Back leave everything as it was. */
    static void ask(Activity a, String game, Runnable startAgain, Runnable cancel) {
        TvDialog.choose(a, ScreenGuard.title(game), ScreenGuard.TEXT,
                ScreenGuard.START_AGAIN, ScreenGuard.CANCEL, startAgain, cancel);
    }

    /** 2b: a small centred pill with a spinner. Back dismisses it and runs {@code onBack}. */
    static Dialog progress(Activity a, String line, Runnable onBack) {
        TvUi ui = new TvUi(a);
        Dialog d = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar);
        d.setCanceledOnTouchOutside(false);
        d.setOnCancelListener(x -> onBack.run());

        LinearLayout pill = new LinearLayout(a);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(ui.cq(2.6f), ui.cq(1.3f), ui.cq(2.6f), ui.cq(1.3f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((TvUi.SURFACE & 0x00FFFFFF) | (245 << 24));
        bg.setCornerRadius(ui.cq(10f));
        bg.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(23, 255, 255, 255));
        pill.setBackground(bg);
        pill.setElevation(ui.cq(1.5f));

        ProgressBar spin = new ProgressBar(a);
        spin.setIndeterminate(true);
        spin.setIndeterminateTintList(ColorStateList.valueOf(TvUi.ACCENT));
        pill.addView(spin, new LinearLayout.LayoutParams(ui.cq(1.8f), ui.cq(1.8f)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(ui.cq(1.2f));
        pill.addView(ui.text(line, 1.7f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 2), tp);

        FrameLayout root = new FrameLayout(a);
        root.addView(pill, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));
        root.setPadding(0, 0, 0, ui.cq(7f));
        root.setClipChildren(false);
        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        if (!a.isFinishing()) d.show();
        return d;
    }
}
