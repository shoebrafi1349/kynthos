package app.kynthos.home;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;

/**
 * Long-press a game: everything in one sheet, as screen 3 of
 * pc/doc/mockups/phone-ui.html. Launch in either shape (Relaunch
 * while it runs), default shape, save backup, resolution boost, quit on
 * disconnect, and Cover / Exe / Shortcut / More (other posters, Hide,
 * Uninstall behind a plan and a 3-second hold).
 */
final class GameSheet {
    interface Host {
        void launch(KynthosApi.LibraryEntry game, String orientation, boolean oneOff);
        void changed();

        /** True while the PC is asleep and can be woken from here: the sheet offers Wake and play (round 16, 2c). */
        default boolean pcAsleep() {
            return false;
        }

        /** Wakes the PC and starts the game once it is ready. */
        default void wakeAndPlay(KynthosApi.LibraryEntry game) {
        }
    }

    private static final long[] BOOSTS = {100, 130, 150};
    private static final String[][] OTHER_SHAPES = {
            {"square", "Square"}, {"landscape", "Landscape"}};
    /** The mock-up's segment width in list rows. */
    private static final int SEG_DP = 196;

    private final Activity activity;
    private final KynthosApi api;
    private final KynthosApi.LibraryEntry game;
    private final Host host;
    private final LinearLayout body;
    private final BottomSheetDialog dialog;
    private KynthosApi.GameOptions options;
    private KynthosApi.PlayedGame played;

    static void open(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, Host host) {
        new GameSheet(activity, api, game, host).show();
    }

    private GameSheet(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, Host host) {
        this.activity = activity;
        this.api = api;
        this.game = game;
        this.host = host;
        body = new LinearLayout(activity);
        dialog = KynthosUi.sheet(activity, body);
    }

    private void show() {
        if (host.pcAsleep()) {
            // The PC cannot tell us this game's settings while it sleeps: offer to wake it instead.
            renderAsleep();
            dialog.show();
            return;
        }
        render();
        dialog.show();
        KynthosTasks.run(activity, () -> {
            Object[] r = new Object[2];
            r[0] = api.gameOptions(game.game_key);
            try { r[1] = Widgets.stats(api.history(50), game); } catch (Exception ignored) { }
            return r;
        }, r -> {
            options = (KynthosApi.GameOptions) r[0];
            played = (KynthosApi.PlayedGame) r[1];
            render();
        });
    }

    private int dp(int v) {
        return KynthosUi.dp(activity, v);
    }

    // ---------------------------------------------------------------- Layout

    /** The game's name, one line saying the PC sleeps, and "Wake and play" with a quiet "Not now". */
    private void renderAsleep() {
        TextView title = KynthosUi.text(activity, KynthosLaunch.shownName(game), 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2);
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.bottomMargin = dp(6);
        body.addView(title, tp);
        body.addView(KynthosUi.tiny(activity, KynthosPcState.WAKE_SHEET_TEXT), KynthosUi.matchWidth());
        TextView wake = KynthosUi.button(activity, KynthosPcState.WAKE_AND_PLAY, KynthosUi.Kind.PRIMARY);
        wake.setOnClickListener(v -> {
            dialog.dismiss();
            host.wakeAndPlay(game);
        });
        TextView later = KynthosUi.button(activity, "Not now", KynthosUi.Kind.NORMAL);
        later.setOnClickListener(v -> dialog.dismiss());
        LinearLayout buttons = KynthosUi.buttons(activity, wake, later);
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = dp(16);
        body.addView(buttons, bp);
    }

    private void render() {
        // Keep the grab handle (child 0), rebuild the rest.
        while (body.getChildCount() > 1) {
            body.removeViewAt(1);
        }

        TextView title = KynthosUi.text(activity, KynthosLaunch.shownName(game), 16, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.bottomMargin = dp(16);
        body.addView(title, tp);

        if (options == null) {
            KynthosUi.sheetAdd(activity, body, KynthosUi.tiny(activity, "Loading the PC's settings for this game..."));
            return;
        }

        body.addView(settingsSection(), KynthosUi.matchWidth());
        body.addView(KynthosUi.sectionHeader(activity, "Pictures", null, null), KynthosUi.matchWidth());
        body.addView(picturesRow(), KynthosUi.matchWidth());
        body.addView(otherActionsRow(), KynthosUi.matchWidth());

        LinearLayout.LayoutParams ap = KynthosUi.matchWidth();
        ap.topMargin = dp(12);
        body.addView(apolloAppCard(), ap);
    }

    private View settingsSection() {
        LinearLayout wrapper = new LinearLayout(activity);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.addView(KynthosUi.sectionHeader(activity, "Stream settings", null, null));

        LinearLayout list = KynthosUi.list(activity);
        KynthosUi.marginTop(list, activity, 4);

        int boost = 0;
        for (int i = 0; i < BOOSTS.length; i++) {
            if (BOOSTS[i] == options.resolution_boost) boost = i;
        }
        KynthosUi.listRow(activity, list, "Sharper picture", sized(KynthosUi.seg(activity, new String[]{"100%", "130%", "150%"}, boost,
                i -> update(() -> api.setGameOptions(game.game_key, null, BOOSTS[i], null)))));

        KynthosUi.listRow(activity, list, "Back up saves before launch", KynthosUi.toggle(activity, options.save_backup_folder != null, on -> {
            if (on) {
                editBackup();
            } else {
                update(() -> api.setSaveBackup(game.game_key, "", ""));
            }
        }));

        KynthosUi.listRow(activity, list, "Quit when I disconnect", KynthosUi.toggle(activity, options.quit_on_disconnect,
                on -> update(() -> api.setGameOptions(game.game_key, null, null, on))));

        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.bottomMargin = dp(16);
        wrapper.addView(list, lp);
        return wrapper;
    }

    private View sized(View seg) {
        seg.setLayoutParams(new LinearLayout.LayoutParams(dp(SEG_DP), LinearLayout.LayoutParams.WRAP_CONTENT));
        return seg;
    }

    private View picturesRow() {
        LinearLayout row = KynthosUi.row(activity);
        row.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(18));

        row.addView(artThumbnail("portrait", "Cover", 60, 90, false));

        LinearLayout.LayoutParams middleLp = KynthosUi.wrap();
        middleLp.setMargins(dp(10), 0, dp(10), 0);
        row.addView(artThumbnail("logo", "Logo", 90, 60, true), middleLp);

        row.addView(artThumbnail("hero", "Hero", 90, 60, false));
        return row;
    }

    private View artThumbnail(String shape, String label, int wDp, int hDp, boolean contain) {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(android.view.Gravity.CENTER_HORIZONTAL);

        ImageView img = KynthosUi.cover(activity, wDp, hDp);
        if (contain) {
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            img.setBackground(null);
            FocalCrop.applyLogoStyle(img, game.logo_style);
        } else if ("portrait".equals(shape)) {
            img.setScaleType(ImageView.ScaleType.FIT_XY); // covers stay whole, never cropped
        } else {
            FocalCrop.apply(img, game.focus);
        }
        KynthosImages.load(activity, api, KynthosApi.artPath(game.game_key, shape, dp(Math.max(wDp, hDp))), img, dp(Math.max(wDp, hDp)));
        col.addView(img);

        TextView change = KynthosUi.text(activity, "Change", 11, KynthosUi.SHINE, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams cp = KynthosUi.wrap();
        cp.topMargin = dp(6);
        col.addView(change, cp);

        col.setOnClickListener(v -> pickArt(shape, label));
        KynthosViews.focusable(col);
        return col;
    }

    private View otherActionsRow() {
        TextView exe = KynthosUi.button(activity, "Exe", KynthosUi.Kind.OUTLINE);
        exe.setOnClickListener(v -> GameAdvanced.editExe(activity, api, game, host::changed));
        TextView shortcut = KynthosUi.button(activity, "Shortcut", KynthosUi.Kind.OUTLINE);
        shortcut.setOnClickListener(v -> KynthosTasks.run(activity, () -> api.makeShortcut(game.game_key),
                path -> KynthosTasks.toast(activity, "Start menu shortcut made" + (path.isEmpty() ? "" : ": " + path))));
        TextView more = KynthosUi.button(activity, "More", KynthosUi.Kind.OUTLINE);
        more.setOnClickListener(v -> showMore());

        LinearLayout row = KynthosUi.buttons(activity, exe, shortcut, more);
        row.setPadding(0, 0, 0, dp(18));
        return row;
    }

    private View apolloAppCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(android.view.Gravity.CENTER);
        card.setPadding(dp(12), dp(11), dp(12), dp(11));
        card.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 14, activity));

        String name = played != null && played.app_name != null ? played.app_name : game.title;

        TextView text = KynthosUi.text(activity, "Host app: ", 13, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 0);
        android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder("Host app: ");
        int start = ssb.length();
        ssb.append(name);
        ssb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, ssb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setText(ssb);
        card.addView(text);

        TextView edit = KynthosUi.text(activity, "Edit on PC", 11, KynthosUi.SHINE, KynthosUi.Weight.REGULAR, 1);
        KynthosUi.marginTop(edit, activity, 6);
        card.addView(edit);

        return card;
    }

    private void showMore() {
        String[] items = {"Other posters (square, landscape, hero, logo)", "Hide from Kynthos", "Uninstall..."};
        new AlertDialog.Builder(activity).setTitle(KynthosLaunch.shownName(game)).setItems(items, (d, which) -> {
            if (which == 0) {
                String[] names = new String[OTHER_SHAPES.length];
                for (int i = 0; i < names.length; i++) names[i] = OTHER_SHAPES[i][1];
                new AlertDialog.Builder(activity).setTitle("Posters").setItems(names,
                        (d2, w) -> pickArt(OTHER_SHAPES[w][0], OTHER_SHAPES[w][1])).show();
            } else if (which == 1) {
                new AlertDialog.Builder(activity)
                        .setTitle("Hide " + KynthosLaunch.shownName(game) + "?")
                        .setMessage("It leaves the Kynthos library. The streaming host keeps it, and nothing is deleted.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Hide", (d3, w) -> KynthosTasks.run(activity, () -> { api.hideGame(game.game_key); return null; }, r -> {
                            dialog.dismiss();
                            host.changed();
                        }))
                        .show();
            } else {
                GameAdvanced.planUninstall(activity, api, game, () -> {
                    dialog.dismiss();
                    host.changed();
                });
            }
        }).show();
    }

    private void update(KynthosTasks.Work<KynthosApi.GameOptions> work) {
        KynthosTasks.run(activity, work, o -> {
            options = o;
            render();
            host.changed();
        });
    }

    // ---------------------------------------------------------------- Save backup

    private void editBackup() {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        EditText source = field("Save folder on the PC, e.g. C:\\Users\\...\\Saved Games\\Game");
        EditText dest = field("Backup folder, e.g. C:\\Backups\\Saves\\My game");
        if (options.save_backup_folder != null) {
            dest.setText(options.save_backup_folder);
        }
        form.addView(source);
        form.addView(dest);
        new AlertDialog.Builder(activity)
                .setTitle("Save backup")
                .setView(form)
                .setNegativeButton("Cancel", (d, w) -> render())
                .setOnCancelListener(d -> render())
                .setPositiveButton("Save", (d, w) -> {
                    String from = source.getText().toString().trim();
                    String to = dest.getText().toString().trim();
                    if (from.isEmpty() || to.isEmpty()) {
                        KynthosTasks.toast(activity, "Both folders are needed");
                        return;
                    }
                    update(() -> api.setSaveBackup(game.game_key, from, to));
                })
                .show();
    }

    private EditText field(String hint) {
        EditText e = new EditText(activity);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(14);
        return e;
    }

    // ---------------------------------------------------------------- Posters

    private void pickArt(String shape, String label) {
        KynthosTasks.run(activity, () -> api.artCandidates(game.game_key, shape), list -> {
            if (list.isEmpty()) {
                KynthosTasks.toast(activity, "No " + label.toLowerCase(java.util.Locale.US) + " picture was found for this game");
                return;
            }
            showCandidates(shape, label, list);
        });
    }

    private void showCandidates(String shape, String label, List<KynthosApi.ArtCandidate> list) {
        AlertDialog[] holder = new AlertDialog[1];
        View grid = KynthosUi.artGrid(activity, api, list, c -> KynthosTasks.run(activity, () -> {
            if ("portrait".equals(shape)) {
                api.setCover(game.game_key, c.url);
            } else {
                api.setArt(game.game_key, shape, c.url);
            }
            return null;
        }, r -> {
            KynthosImages.forget(KynthosApi.artPath(game.game_key, shape, 0));
            if (game.cover != null) KynthosImages.forget(game.cover);
            KynthosTasks.toast(activity, label + " saved");
            if (holder[0] != null) holder[0].dismiss();
            host.changed();
            render();
        }));
        holder[0] = new AlertDialog.Builder(activity).setTitle(label + " art").setView(grid).setNegativeButton("Close", null).show();
    }
}
