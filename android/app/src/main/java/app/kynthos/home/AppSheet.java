package app.kynthos.home;

import app.kynthos.stream.R;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

/**
 * The long-press sheet for an Apollo app in the Library (Desktop, Zelda,
 * Restart PC...): the same look as a game's sheet, with what applies to an
 * app. Play or Resume; for Desktop, the shape it opens in (remembered);
 * Add to home screen; Quit on the PC while it runs.
 */
final class AppSheet {
    private static final long[] BOOSTS = {100, 130, 150};

    interface Host {
        void play(KynthosApi.LibraryEntry app);
        void changed();
    }

    private final Activity a;
    private final KynthosApi api;
    private final String hostUuid;
    private final KynthosApi.LibraryEntry app;
    private final String imageUrl;
    private final Host host;
    private final LinearLayout body;
    private final com.google.android.material.bottomsheet.BottomSheetDialog dialog;

    private KynthosApi.PlayedGame played;
    private boolean running;
    private ImageView cover;
    private KynthosApi.AppOptions options;
    private boolean optionsFailed;

    private AppSheet(Activity a, KynthosApi api, String hostUuid, KynthosApi.LibraryEntry app, String imageUrl, Host host) {
        this.a = a;
        this.api = api;
        this.hostUuid = hostUuid;
        this.app = app;
        this.imageUrl = imageUrl;
        this.host = host;
        body = new LinearLayout(a);
        dialog = KynthosUi.sheet(a, body);
    }

    static void open(Activity a, KynthosApi api, String hostUuid, KynthosApi.LibraryEntry app, String imageUrl, Host host) {
        AppSheet s = new AppSheet(a, api, hostUuid, app, imageUrl, host);
        s.render();
        s.dialog.show();
        KynthosTasks.run(a, () -> {
            Object[] r = new Object[4];
            try { r[0] = Widgets.stats(api.history(50), app); } catch (Exception ignored) { }
            try {
                KynthosApi.CurrentSession cur = api.session();
                r[1] = cur != null && app.apollo_uuid != null && app.apollo_uuid.equals(cur.app_uuid);
            } catch (Exception ignored) {
                r[1] = false;
            }
            try {
                if (app.apollo_uuid != null) r[2] = api.appOptions(app.apollo_uuid);
            } catch (Exception ignored) {
                r[3] = true; // an older PC app has no options route
            }
            return r;
        }, r -> {
            s.played = (KynthosApi.PlayedGame) r[0];
            s.running = Boolean.TRUE.equals(r[1]);
            s.options = (KynthosApi.AppOptions) r[2];
            s.optionsFailed = Boolean.TRUE.equals(r[3]);
            s.render();
        });
    }

    private boolean isDesktop() {
        return KynthosLaunch.isDesktopEntry(app);
    }

    private int dp(int v) {
        return KynthosUi.dp(a, v);
    }

    private void render() {
        // Keep the grab handle (child 0), rebuild the rest.
        while (body.getChildCount() > 1) {
            body.removeViewAt(1);
        }
        KynthosUi.sheetAdd(a, body, titleRow());
        KynthosUi.sheetAdd(a, body, KynthosUi.sectionHeader(a, "Stream settings", null, null));
        KynthosUi.sheetAdd(a, body, settingsList());
        if (options == null && optionsFailed) {
            KynthosUi.sheetAdd(a, body, KynthosUi.tiny(a, "Update the PC app to change the boost and quit settings."));
        }
        KynthosUi.sheetAdd(a, body, KynthosUi.sectionHeader(a, "Pictures", null, null));
        KynthosUi.sheetAdd(a, body, picturesRow());
        KynthosUi.sheetAdd(a, body, appCard());
        KynthosUi.sheetAdd(a, body, actionsRow());
    }

    private View titleRow() {
        LinearLayout row = KynthosUi.row(a);
        row.addView(KynthosUi.text(a, KynthosLaunch.shownName(app), 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        LinearLayout.LayoutParams cp = KynthosUi.wrap();
        cp.setMarginStart(dp(8));
        row.addView(KynthosUi.chip(a, "Host app", KynthosUi.Kind.GHOST), cp);
        if (running) {
            LinearLayout.LayoutParams rp = KynthosUi.wrap();
            rp.setMarginStart(dp(6));
            row.addView(KynthosUi.chip(a, "Running now", KynthosUi.Kind.NORMAL), rp);
        }
        row.setPadding(0, 0, 0, dp(16));
        return row;
    }

    private View picturesRow() {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(14));
        cover = KynthosUi.cover(a, 64, 64);
        if (imageUrl != null) {
            KynthosImages.load(a, api, imageUrl, cover, dp(64));
        } else {
            cover.setScaleType(ImageView.ScaleType.CENTER);
            cover.setImageResource(R.drawable.ic_nav_pc);
        }
        row.addView(pictureColumn(cover));
        TextView banner = KynthosUi.text(a, KynthosLaunch.shownName(app).toUpperCase(java.util.Locale.US), 14, KynthosUi.MUTED, KynthosUi.Weight.BOLD, 1);
        banner.setGravity(android.view.Gravity.CENTER);
        banner.setBackground(KynthosUi.rounded(KynthosUi.SURFACE_2, KynthosUi.BORDER, 12, a));
        banner.setLayoutParams(new LinearLayout.LayoutParams(dp(144), dp(64)));
        LinearLayout.LayoutParams bp = KynthosUi.wrap();
        bp.setMarginStart(dp(20));
        row.addView(pictureColumn(banner), bp);
        return row;
    }

    /** A picture with its Change line. The PC only takes pictures from its own covers folder, so Change stays on the PC for now. */
    private View pictureColumn(View picture) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        col.addView(picture);
        TextView change = KynthosUi.text(a, "Change on PC", 11, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.topMargin = dp(6);
        col.addView(change, lp);
        return col;
    }

    private View appCard() {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(android.view.Gravity.CENTER);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 14, a));
        android.text.SpannableStringBuilder name = new android.text.SpannableStringBuilder("Host app: ");
        int start = name.length();
        name.append(app.title);
        name.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, name.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView label = KynthosUi.text(a, "", 13, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 2);
        label.setText(name);
        card.addView(label);
        TextView edit = KynthosUi.text(a, "Edit on PC", 11, KynthosUi.SHINE, KynthosUi.Weight.REGULAR, 1);
        KynthosUi.marginTop(edit, a, 6);
        card.addView(edit);
        return card;
    }

    private View actionsRow() {
        TextView play = KynthosUi.button(a, running ? "Resume" : "Play", KynthosUi.Kind.PRIMARY);
        play.setOnClickListener(v -> {
            dialog.dismiss();
            host.play(app);
        });
        LinearLayout row = KynthosUi.buttons(a, play);
        row.setPadding(0, dp(14), 0, 0);
        return row;
    }

    private View settingsList() {
        LinearLayout list = KynthosUi.list(a);
        KynthosUi.marginTop(list, a, 4);
        if (isDesktop()) {
            boolean portrait = "portrait".equals(KynthosLaunch.desktopShape(a));
            LinearLayout seg = KynthosUi.seg(a, new String[]{"Landscape", "Portrait"}, portrait ? 1 : 0,
                    i -> {
                        KynthosLaunch.setDesktopShape(a, i == 1 ? "portrait" : "landscape");
                        render(); // the switch shows the new choice
                        KynthosTasks.toast(a, "Desktop will open in " + (i == 1 ? "portrait" : "landscape"));
                    });
            seg.setLayoutParams(new LinearLayout.LayoutParams(dp(160), LinearLayout.LayoutParams.WRAP_CONTENT));
            KynthosUi.listRow(a, list, "Shape", seg);
        }
        boolean usable = options != null;
        int boost = 0;
        for (int i = 0; i < BOOSTS.length; i++) {
            if (usable && BOOSTS[i] == options.resolution_boost) boost = i;
        }
        LinearLayout boostSeg = KynthosUi.seg(a, new String[]{"100%", "130%", "150%"}, boost,
                i -> updateOptions(BOOSTS[i], null));
        boostSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(140), LinearLayout.LayoutParams.WRAP_CONTENT));
        View quit = KynthosUi.toggle(a, usable && options.quit_on_disconnect, on -> updateOptions(null, on));
        if (!usable) {
            boostSeg.setAlpha(0.4f);
            quit.setAlpha(0.4f);
            for (int i = 0; i < boostSeg.getChildCount(); i++) {
                boostSeg.getChildAt(i).setOnClickListener(null);
                boostSeg.getChildAt(i).setClickable(false);
            }
            quit.setOnClickListener(null);
            quit.setClickable(false);
        }
        KynthosUi.listRow(a, list, "Resolution boost", boostSeg);
        KynthosUi.listRow(a, list, "Quit when the stream disconnects", quit);
        TextView pin = KynthosUi.chip(a, "Add", KynthosUi.Kind.GHOST);
        LinearLayout pinRow = KynthosUi.listRow(a, list, "Add to home screen", pin);
        KynthosViews.focusable(pinRow);
        pinRow.setOnClickListener(v -> addShortcut());
        if (running) {
            TextView quitChip = KynthosUi.chip(a, "Quit", KynthosUi.Kind.WARN);
            LinearLayout quitRow = KynthosUi.listRow(a, list, "Quit it on the PC", quitChip);
            KynthosViews.focusable(quitRow);
            quitRow.setOnClickListener(v -> new AlertDialog.Builder(a)
                    .setTitle("Quit " + KynthosLaunch.shownName(app) + " on the PC?")
                    .setMessage("The streaming host closes it. Anything not saved is lost.")
                    .setNegativeButton("Keep it", null)
                    .setPositiveButton("Quit", (d, w) -> KynthosTasks.run(a, () -> { api.endSession(); return null; }, r -> {
                        dialog.dismiss();
                        host.changed();
                    }))
                    .show());
        }
        return list;
    }

    /** Sends one changed option to the PC and shows what it now holds. */
    private void updateOptions(Long boost, Boolean quit) {
        KynthosTasks.run(a, () -> api.setAppOptions(app.apollo_uuid, boost, quit), o -> {
            options = o;
            render();
        });
    }

    /** A home-screen shortcut that opens this app straight away. */
    private void addShortcut() {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(a)) {
            KynthosTasks.toast(a, "This launcher cannot add shortcuts");
            return;
        }
        IconCompat icon = null;
        if (cover != null && cover.getDrawable() instanceof BitmapDrawable) {
            Bitmap b = ((BitmapDrawable) cover.getDrawable()).getBitmap();
            if (b != null) icon = IconCompat.createWithBitmap(Bitmap.createScaledBitmap(b, 192, 192 * b.getHeight() / Math.max(1, b.getWidth()), true));
        }
        if (icon == null) icon = IconCompat.createWithResource(a, R.mipmap.ic_launcher);
        // Desktop follows whichever shape it was last opened in; the rest stream in landscape.
        String shape = isDesktop() ? KynthosLaunch.REMEMBERED : "landscape";
        String label = KynthosLaunch.shownName(app);
        ShortcutInfoCompat info = new ShortcutInfoCompat.Builder(a, "app-" + app.apollo_uuid)
                .setShortLabel(label.length() > 20 ? label.substring(0, 20) : label)
                .setLongLabel(label)
                .setIcon(icon)
                .setIntent(KynthosLaunch.intent(a, hostUuid, app.apollo_uuid, app.title, shape).setAction(android.content.Intent.ACTION_VIEW))
                .build();
        ShortcutManagerCompat.requestPinShortcut(a, info, null);
    }
}
