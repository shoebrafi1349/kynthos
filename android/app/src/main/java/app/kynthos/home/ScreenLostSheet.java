package app.kynthos.home;

import android.app.Activity;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/** The phone side of the "lost its screen" check (round-18 frame 3a): a bottom sheet with two pills. */
final class ScreenLostSheet {
    private ScreenLostSheet() {}

    static void show(Activity a, String game, Runnable startAgain, Runnable cancel) {
        if (a.isFinishing()) return;
        LinearLayout body = new LinearLayout(a);
        BottomSheetDialog dialog = KynthosUi.sheet(a, body);
        boolean[] answered = {false};
        dialog.setOnDismissListener(x -> {
            if (!answered[0]) cancel.run(); // swiped away or Back: same as Cancel
        });

        TextView title = KynthosUi.text(a, ScreenGuard.title(game), 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.bottomMargin = KynthosUi.dp(a, 6);
        body.addView(title, tp);
        body.addView(KynthosUi.tiny(a, ScreenGuard.TEXT), KynthosUi.matchWidth());

        TextView again = KynthosUi.button(a, ScreenGuard.START_AGAIN, KynthosUi.Kind.PRIMARY);
        again.setOnClickListener(v -> {
            answered[0] = true;
            dialog.dismiss();
            startAgain.run();
        });
        TextView no = KynthosUi.button(a, ScreenGuard.CANCEL, KynthosUi.Kind.NORMAL);
        no.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosUi.dp(a, 16);
        body.addView(KynthosUi.buttons(a, again, no), bp);
        dialog.show();
    }
}
