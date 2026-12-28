package app.kynthos.home;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The ⋮ button and sheet while Only TV is on (round-23, frame 3D): the same look as the real menu,
 * only three rows: Remote, Settings and Updates. Nothing here asks the PC anything the person can see.
 */
final class OnlyTvMenu {
    private OnlyTvMenu() {}

    /** .kebab: a 32dp surface square with ⋮. */
    static View button(Activity a) {
        FrameLayout box = new FrameLayout(a);
        box.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 10, a));
        TextView dots = KynthosUi.text(a, "⋮", 20, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1);
        dots.setGravity(Gravity.CENTER);
        box.addView(dots, new FrameLayout.LayoutParams(KynthosUi.dp(a, 32), KynthosUi.dp(a, 32)));
        box.setContentDescription("Menu");
        KynthosViews.focusable(box);
        box.setOnClickListener(v -> open(a));
        return box;
    }

    static void open(Activity a) {
        LinearLayout body = new LinearLayout(a);
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosUi.sheet(a, body);
        body.addView(eyebrow(a, TvRemotes.TV_NAME));
        LinearLayout tv = KynthosUi.list(a);
        TextView remote = item(a, d, tv, "◉", "Remote",
                () -> a.startActivity(OnlyTvEntryActivity.intent(a, OnlyTvRules.Entry.REMOTE)));
        remote.setText("keys, volume, power");
        body.addView(tv, KynthosUi.matchWidth());
        LinearLayout.LayoutParams mp = KynthosUi.matchWidth();
        mp.topMargin = KynthosUi.dp(a, 14);
        body.addView(eyebrow(a, "Kynthos"), mp);
        LinearLayout kynthos = KynthosUi.list(a);
        TextView settings = item(a, d, kynthos, "⚙", "Settings", () -> a.startActivity(new Intent(a, SettingsActivity.class)));
        settings.setText("Only TV, theme");
        TextView updates = item(a, d, kynthos, "⇧", "Updates", () -> OnlyTvUpdates.checkNow(a));
        updates.setText("check now");
        body.addView(kynthos, KynthosUi.matchWidth());
        d.show();
    }

    /** The Kynthos mark and name. */
    static LinearLayout wordmark(android.content.Context c) {
        LinearLayout r = KynthosUi.row(c);
        android.widget.ImageView logo = new android.widget.ImageView(c);
        int id = c.getResources().getIdentifier("ic_kynthos_" + KynthosPalettes.iconKey(false, PhoneTheme.palette(c).key).toLowerCase(java.util.Locale.US), "mipmap", c.getPackageName());
        logo.setImageResource(id != 0 ? id : app.kynthos.stream.R.mipmap.ic_kynthos_e1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(KynthosUi.dp(c, 26), KynthosUi.dp(c, 26));
        lp.setMarginEnd(KynthosUi.dp(c, 8));
        r.addView(logo, lp);
        r.addView(KynthosUi.text(c, "Kynthos", 20, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1));
        return r;
    }

    private static TextView eyebrow(android.content.Context c, String s) {
        TextView t = KynthosUi.text(c, s.toUpperCase(java.util.Locale.US), 10.5f, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1);
        t.setLetterSpacing(0.14f);
        t.setPadding(KynthosUi.dp(c, 4), KynthosUi.dp(c, 4), 0, KynthosUi.dp(c, 8));
        return t;
    }

    /** A sheet row: the glyph in a small tile, the name, and a hint on the right (returned, to fill in). */
    private static TextView item(Activity a, android.app.Dialog d, LinearLayout list, String glyph, String name, Runnable go) {
        LinearLayout row = KynthosUi.listRow(a, list, null, null);
        row.setPadding(KynthosUi.dp(a, 6), KynthosUi.dp(a, 11), KynthosUi.dp(a, 6), KynthosUi.dp(a, 11));
        TextView mi = KynthosUi.text(a, glyph, 14, KynthosUi.SHINE, KynthosUi.Weight.REGULAR, 1);
        mi.setGravity(Gravity.CENTER);
        mi.setBackground(KynthosUi.rounded(KynthosUi.SURFACE_2, 0, 8, a));
        row.addView(mi, new LinearLayout.LayoutParams(KynthosUi.dp(a, 28), KynthosUi.dp(a, 28)));
        LinearLayout.LayoutParams np = KynthosUi.grow();
        np.setMarginStart(KynthosUi.dp(a, 12));
        row.addView(KynthosUi.text(a, name, 14, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 1), np);
        TextView hint = KynthosUi.tiny(a, "");
        row.addView(hint);
        KynthosViews.focusable(row);
        row.setOnClickListener(v -> {
            if (d != null) d.dismiss();
            go.run();
        });
        return hint;
    }
}
