package app.kynthos.home;

import android.app.Activity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Ready check on the TV (round 128): one line in a game's hold OK panel. OK runs the check, the line says how it
 * went, and a card offers the one fix. Back closes the card or the panel, which also stops the check.
 */
final class ReadyTv {
    /** What the launcher does for the card. */
    interface Home {
        void play();

        void wake();
    }

    private ReadyTv() {}

    /** Runs the check for {@code appUuid} from the panel row {@code row}; a second OK while it runs does nothing. */
    static void run(Activity a, KynthosApi api, String appUuid, LinearLayout row, Home home) {
        if (Boolean.TRUE.equals(row.getTag())) return;
        row.setTag(Boolean.TRUE);
        value(row, "Checking...");
        new Thread(() -> {
            ReadyLogic.Facts f = ReadyCheck.run(a, api, appUuid, () -> gone(a, row), step -> {});
            a.runOnUiThread(() -> {
                row.setTag(Boolean.FALSE);
                if (f == null || gone(a, row)) return;
                ReadyLogic.Verdict v = ReadyLogic.decide(f);
                value(row, v.line);
                card(a, api, appUuid, row, home, v);
            });
        }, "kynthos-ready-tv").start();
    }

    /** The panel closed or home was left: the row is no longer on screen. */
    private static boolean gone(Activity a, View row) {
        return a.isFinishing() || a.isDestroyed() || !row.isAttachedToWindow() || row.getWindowVisibility() != View.VISIBLE;
    }

    private static void card(Activity a, KynthosApi api, String appUuid, LinearLayout row, Home home, ReadyLogic.Verdict v) {
        TvDialog.advise(a, "Ready check", v.line, v.sentence(), "Close", v.fix.label, () -> {
            switch (v.fix) {
                case PLAY:
                    home.play();
                    break;
                case WAKE:
                    home.wake();
                    break;
                case LIGHTER:
                    String said = ReadyCheck.useLighter(a, appUuid);
                    if (said != null) KynthosTasks.toast(a, said);
                    run(a, api, appUuid, row, home);
                    break;
                case SWITCH_5G:
                case MOVE_CLOSER:
                    TvDialog.advise(a, "Ready check", v.fix == ReadyLogic.Fix.SWITCH_5G ? "Switch to 5 GHz" : "Get a stronger signal",
                            ReadyLine.guide(v.fix), "Close", "Check again", () -> run(a, api, appUuid, row, home));
                    break;
                default:
                    run(a, api, appUuid, row, home);
                    break;
            }
        });
    }

    /** The row's right-hand words ({@link TvUi#menuItem}: the last text in the row). */
    private static void value(LinearLayout row, String text) {
        View last = row.getChildAt(row.getChildCount() - 1);
        if (row.getChildCount() > 1 && last instanceof TextView) ((TextView) last).setText(text);
    }
}
