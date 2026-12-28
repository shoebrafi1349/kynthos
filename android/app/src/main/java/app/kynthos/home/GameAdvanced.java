package app.kynthos.home;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The rare fixes of one game, shared by the game's Advanced page and the older game sheet: point the host at another
 * exe, and uninstall (behind a plan and a 3 second hold).
 */
final class GameAdvanced {
    private static final long HOLD_MS = 3000;

    private GameAdvanced() {}

    static void editExe(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, Runnable changed) {
        EditText path = field(activity, "Full path, e.g. C:\\Games\\My game\\game.exe");
        LinearLayout box = new LinearLayout(activity);
        box.setPadding(KynthosUi.dp(activity, 20), KynthosUi.dp(activity, 8), KynthosUi.dp(activity, 20), 0);
        box.addView(path, KynthosUi.matchWidth());
        new AlertDialog.Builder(activity)
                .setTitle("The game's exe on the PC")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String exe = path.getText().toString().trim();
                    if (exe.isEmpty()) return;
                    KynthosTasks.run(activity, () -> { api.setExe(game.game_key, exe); return null; }, r -> {
                        KynthosTasks.toast(activity, "The host now starts " + exe);
                        changed.run();
                    });
                })
                .show();
    }

    private static EditText field(Activity activity, String hint) {
        EditText e = new EditText(activity);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(14);
        return e;
    }

    static void planUninstall(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, Runnable done) {
        KynthosTasks.run(activity, () -> api.uninstallPlan(game.game_key), plan -> {
            if (plan.refused != null) {
                new AlertDialog.Builder(activity).setTitle("Cannot uninstall here").setMessage(plan.refused)
                        .setPositiveButton("OK", null).show();
                return;
            }
            confirmUninstall(activity, api, game, plan, done);
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private static void confirmUninstall(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.UninstallPlan plan, Runnable done) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(KynthosUi.dp(activity, 24), KynthosUi.dp(activity, 8), KynthosUi.dp(activity, 24), 0);
        TextView what = new TextView(activity);
        what.setTextSize(14);
        what.setText("Deletes " + plan.folder + " (" + KynthosText.bytes(plan.size_bytes) + ").\n"
                + plan.drive + " will have " + KynthosText.bytes(plan.free_after_bytes) + " free.\n"
                + "Also removes it from the streaming host and the Start menu. This cannot be undone.");
        box.addView(what);
        CheckBox saves = new CheckBox(activity);
        if (plan.save_backup_folder != null) {
            saves.setText("Also delete save backups in " + plan.save_backup_folder);
            box.addView(saves);
        }
        Button hold = KynthosViews.button(activity, "Hold to uninstall", true);
        hold.setBackgroundTintList(android.content.res.ColorStateList.valueOf(KynthosViews.DANGER));
        box.addView(hold);
        AlertDialog confirm = new AlertDialog.Builder(activity)
                .setTitle("Uninstall " + plan.title + "?")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .show();

        Handler handler = new Handler(Looper.getMainLooper());
        long[] started = {0};
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!confirm.isShowing()) {
                    started[0] = 0;
                    return;
                }
                long left = HOLD_MS - (System.currentTimeMillis() - started[0]);
                if (left <= 0) {
                    started[0] = 0;
                    hold.setText("Uninstalling...");
                    hold.setEnabled(false);
                    runUninstall(activity, api, game, plan, saves.isChecked(), confirm, done);
                    return;
                }
                hold.setText(String.format(java.util.Locale.US, "Keep holding... %.1f s", left / 1000.0));
                handler.postDelayed(this, 100);
            }
        };
        // Backing out mid-hold must never finish the countdown.
        confirm.setOnDismissListener(d -> {
            started[0] = 0;
            handler.removeCallbacks(tick);
        });
        hold.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN && hold.isEnabled()) {
                started[0] = System.currentTimeMillis();
                handler.post(tick);
            } else if ((e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) && started[0] != 0) {
                started[0] = 0;
                handler.removeCallbacks(tick);
                hold.setText("Hold to uninstall");
            }
            return true;
        });
        // A controller has no "hold": a long press of A starts the same countdown.
        hold.setOnKeyListener((v, keyCode, e) -> {
            boolean confirmKey = keyCode == android.view.KeyEvent.KEYCODE_BUTTON_A || keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER;
            if (!confirmKey || !hold.isEnabled()) return false;
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                started[0] = System.currentTimeMillis();
                handler.post(tick);
            } else if (e.getAction() == android.view.KeyEvent.ACTION_UP && started[0] != 0) {
                started[0] = 0;
                handler.removeCallbacks(tick);
                hold.setText("Hold to uninstall");
            }
            return true;
        });
    }

    private static void runUninstall(Activity activity, KynthosApi api, KynthosApi.LibraryEntry game, KynthosApi.UninstallPlan plan, boolean deleteSaves, AlertDialog confirm, Runnable done) {
        KynthosTasks.run(activity, () -> api.uninstall(game.game_key, plan.folder, deleteSaves), finished -> {
            confirm.dismiss();
            KynthosTasks.toast(activity, plan.title + " uninstalled, " + KynthosText.bytes(plan.size_bytes) + " freed");
            done.run();
        });
    }

    /** The two folders of "Back up saves first": where the game keeps its saves and where the copy goes. */
    static void editBackup(Activity activity, KynthosApi.GameOptions options, Runnable onCancel, java.util.function.BiConsumer<String, String> onSave) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(KynthosUi.dp(activity, 20), KynthosUi.dp(activity, 8), KynthosUi.dp(activity, 20), 0);
        EditText source = field(activity, "Save folder on the PC, e.g. C:\\Users\\...\\Saved Games\\Game");
        EditText dest = field(activity, "Backup folder, e.g. C:\\Backups\\Saves\\My game");
        if (options != null && options.save_backup_folder != null) {
            dest.setText(options.save_backup_folder);
        }
        form.addView(source);
        form.addView(dest);
        new AlertDialog.Builder(activity)
                .setTitle("Save backup")
                .setView(form)
                .setNegativeButton("Cancel", (d, w) -> onCancel.run())
                .setOnCancelListener(d -> onCancel.run())
                .setPositiveButton("Save", (d, w) -> {
                    String from = source.getText().toString().trim();
                    String to = dest.getText().toString().trim();
                    if (from.isEmpty() || to.isEmpty()) {
                        KynthosTasks.toast(activity, "Both folders are needed");
                        return;
                    }
                    onSave.accept(from, to);
                })
                .show();
    }
}
