package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * TV apps (round-23, frame 4B and 4C): big icons for the apps that are on the TV; one tap opens the
 * app there, then a short sheet offers the remote. Only apps the TV reports are listed.
 */
final class OnlyTvAppsScreen implements OnlyTvScreen {
    private static final int COLUMNS = 3;
    private static final int[] TILE_COLORS = {0xFFC4302B, 0xFF1D2B64, 0xFF1DB954, 0xFF6A3FB5, 0xFF2A6DF4, 0xFFE8742C};

    private Activity a;
    private TvRemote tv;
    private LinearLayout body;

    @Override
    public View build(Activity activity, TvRemote remote) {
        a = activity;
        tv = remote;
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(20));
        body.addView(OnlyTvScreens.note(a, "Looking for the apps on the TV..."));
        tv.listApps((apps, problem) -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            body.removeAllViews();
            if (problem != null || apps == null || apps.isEmpty()) {
                body.addView(OnlyTvScreens.note(a, problem != null ? problem : "No apps found on the TV."));
                return;
            }
            body.addView(OnlyTvScreens.note(a, "Tap an app to open it on the TV."));
            body.addView(grid(apps), top(14));
            body.addView(OnlyTvScreens.note(a, "These are the usual apps. One that is not on the TV opens its store page instead."), top(14));
        });
        return body;
    }

    private View grid(List<TvRemote.TvApp> apps) {
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        for (int i = 0; i < apps.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(a);
                grid.addView(row, top(i == 0 ? 0 : 12));
            }
            row.addView(tile(apps.get(i), i), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        // Pad the last row so its tiles keep the width of the others.
        int fill = (COLUMNS - apps.size() % COLUMNS) % COLUMNS;
        for (int i = 0; i < fill && row != null; i++) {
            row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        return grid;
    }

    /** .app: a rounded square with the app's first letters, its name under it. */
    private View tile(TvRemote.TvApp app, int index) {
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView icon = KynthosUi.text(a, initials(app.label), 22, Color.WHITE, KynthosUi.Weight.BOLD, 1);
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(KynthosUi.rounded(TILE_COLORS[index % TILE_COLORS.length], 0, 18, a));
        t.addView(icon, new LinearLayout.LayoutParams(dp(68), dp(68)));
        TextView name = KynthosUi.text(a, app.label, 11, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(6);
        t.addView(name, np);
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> open(app));
        return t;
    }

    private void open(TvRemote.TvApp app) {
        tv.openApp(app, (ok, problem) -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if (problem != null) {
                KynthosTasks.toast(a, problem);
                return;
            }
            LinearLayout sheet = new LinearLayout(a);
            com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosUi.sheet(a, sheet);
            sheet.addView(KynthosUi.text(a, "Opening " + app.label + " on the TV", 17, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 2));
            sheet.addView(OnlyTvScreens.note(a, "This takes a few seconds."), top(6));
            TextView remote = KynthosUi.button(a, "Open Remote", KynthosUi.Kind.PRIMARY);
            remote.setOnClickListener(v -> {
                d.dismiss();
                a.startActivity(OnlyTvEntryActivity.intent(a, OnlyTvRules.Entry.REMOTE));
            });
            sheet.addView(remote, top(14));
            d.show();
        });
    }

    /** "YouTube" becomes "Y", "MX Player" becomes "MP". */
    static String initials(String label) {
        if (label == null || label.trim().isEmpty()) return "?";
        String[] words = label.trim().split("\\s+");
        if (words.length == 1) return words[0].substring(0, 1).toUpperCase(Locale.US);
        return (words[0].substring(0, 1) + words[1].substring(0, 1)).toUpperCase(Locale.US);
    }

    private LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dp);
        return lp;
    }

    private int dp(int v) {
        return KynthosUi.dp(a, v);
    }
}
