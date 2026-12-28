package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Picks the screen for an Only TV entry, and the small pieces the screens share. */
final class OnlyTvScreens {
    private OnlyTvScreens() {}

    static OnlyTvScreen create(OnlyTvRules.Entry entry) {
        switch (entry) {
            case REMOTE: return new OnlyTvRemoteScreen();
            case TV_APPS: return new OnlyTvAppsScreen();
            case DRAW: return new OnlyTvDrawScreen();
            case PHOTOS: return new OnlyTvPhotosScreen();
            case MESSAGE: return new OnlyTvMessageScreen();
            case WALLPAPER: return new WallpaperScreen();
            default: return new OnlyTvTypeScreen();
        }
    }

    /** A quiet line of help text (.note). */
    static TextView note(Activity a, String text) {
        return KynthosUi.text(a, text, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 0);
    }

    /** The stand-in body of a feature that is not built yet: its name and one plain line. */
    static View placeholder(Activity a, String title, String line) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(KynthosUi.dp(a, 24), KynthosUi.dp(a, 40), KynthosUi.dp(a, 24), KynthosUi.dp(a, 40));
        TextView t = KynthosUi.text(a, title, 18, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setGravity(Gravity.CENTER);
        box.addView(t, KynthosUi.matchWidth());
        TextView n = note(a, line);
        n.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, 8);
        box.addView(n, lp);
        return box;
    }
}
