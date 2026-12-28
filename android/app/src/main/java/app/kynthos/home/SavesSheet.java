package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.TimeZone;
import java.util.function.Consumer;

/**
 * The saves sheet of a game's page (round 124): the switch, notes, Copy now and the kept copies. Messages and
 * the PC's refusals show inside the sheet, where the page's notice bar would be covered.
 */
final class SavesSheet {
    private final Activity activity;
    private final KynthosApi api;
    private final String key;
    private final String title;
    private final String pc;
    private final Consumer<KynthosApi.SavesView> changed;
    private final LinearLayout content;
    private final BottomSheetDialog dialog;
    private KynthosApi.SavesView view;
    private String message;
    /** When the copy just brought back was made, for the undo bar. */
    private String broughtBack;
    private boolean undone;
    private boolean busy;

    private SavesSheet(Activity activity, KynthosApi api, String key, String title, KynthosApi.SavesView view,
                       Consumer<KynthosApi.SavesView> changed) {
        this.activity = activity;
        this.api = api;
        this.key = key;
        this.title = title;
        this.view = view;
        this.changed = changed;
        this.pc = pcName(activity);
        LinearLayout body = new LinearLayout(activity);
        dialog = KynthosBlocks.sheet(activity, body);
        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        body.addView(content, KynthosUi.matchWidth());
    }

    static void open(Activity activity, KynthosApi api, String key, String title, KynthosApi.SavesView view,
                     Consumer<KynthosApi.SavesView> changed) {
        SavesSheet s = new SavesSheet(activity, api, key, title, view, changed);
        s.draw();
        s.dialog.show();
        s.refresh();
    }

    static String pcName(Activity activity) {
        KynthosPcs.Pc pc = KynthosPcs.inUse(activity);
        return pc == null || pc.name == null || pc.name.trim().isEmpty() ? "the PC" : pc.name.trim();
    }

    private void refresh() {
        call(() -> api.saves(key), v -> null);
    }

    /** Runs one call; {@code said} gives the message to show for its answer (null for none). */
    private void call(KynthosTasks.Work<KynthosApi.SavesView> work, java.util.function.Function<KynthosApi.SavesView, String> said) {
        if (busy) {
            draw(); // puts a switch tapped meanwhile back
            return;
        }
        busy = true;
        KynthosTasks.runQuietWith(activity, work, v -> {
            busy = false;
            if (v == null) return;
            view = v;
            message = said.apply(v);
            changed.accept(v);
            draw();
        }, e -> {
            busy = false;
            message = KynthosTasks.failureText(e);
            draw();
        });
    }

    private void draw() {
        content.removeAllViews();
        long now = System.currentTimeMillis();
        TimeZone zone = TimeZone.getDefault();
        add(KynthosBlocks.text(activity, "Saves", 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), 0);

        LinearLayout top = KynthosBlocks.rows(activity);
        KynthosBlocks.row(activity, top, "Copy saves automatically", "Before launch and after closing",
                KynthosBlocks.toggle(activity, view.on, on -> call(() -> api.setSavesOn(key, on), v -> v.on
                        ? "Kynthos will copy saves before launch and after closing."
                        : "Automatic save copies switched off. Saved copies are kept.")));
        KynthosBlocks.row(activity, top, SavesLogic.lastCopy(view, now, zone), SavesLogic.whereLive(view, pc), null);
        add(top, 3);

        if (SavesLogic.folderMissing(view)) {
            note("Save folder not found on " + pc + ".", SavesLogic.folderNote(pc));
        }
        if (view.running) {
            note(title + " is running on " + pc + ".", "Quit the game before bringing back an older save.");
        }
        if (SavesLogic.serverOffline(view)) {
            LinearLayout box = note("Home server not reachable.",
                    "Copies are kept on " + pc + " and will copy to the home server later.");
            TextView again = KynthosBlocks.button(activity, "Check server again", false);
            again.setOnClickListener(v -> refresh());
            LinearLayout.LayoutParams lp = KynthosUi.wrap();
            lp.topMargin = KynthosBlocks.cqw(activity, 2);
            box.addView(again, lp);
        }
        if (view.cloud) {
            note("Steam cloud saves are on for this game.",
                    "Save keeper is still allowed. If Steam asks which save to keep after you bring one back, choose the one on " + pc + ".");
        }

        if (!SavesLogic.folderMissing(view)) {
            TextView copy = KynthosBlocks.button(activity, "Copy now", true);
            if (view.running) {
                copy.setAlpha(0.45f);
                copy.setEnabled(false);
            }
            copy.setOnClickListener(v -> call(() -> api.copySaves(key), a -> SavesLogic.copied(a, pc)));
            add(copy, 3);
        }
        if (message != null) {
            add(KynthosBlocks.text(activity, message, 3.3f, KynthosUi.TEXT, KynthosUi.Weight.MEDIUM), 3);
        }
        if (view.undo != null && !undone) undoBar();
        copies(now, zone);
    }

    private void undoBar() {
        LinearLayout bar = KynthosUi.row(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, activity));
        int pad = KynthosBlocks.cqw(activity, 3);
        bar.setPadding(pad, pad, pad, pad);
        bar.addView(KynthosBlocks.text(activity, SavesLogic.broughtBack(broughtBack), 3.2f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR),
                KynthosUi.grow());
        TextView undo = KynthosBlocks.button(activity, "Undo", false);
        String file = view.undo;
        undo.setOnClickListener(v -> call(() -> api.bringBackSaves(key, file), a -> {
            undone = true;
            return "Undone. Your previous save is back.";
        }));
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginStart(KynthosBlocks.cqw(activity, 2));
        bar.addView(undo, lp);
        add(bar, 3);
    }

    private void copies(long now, TimeZone zone) {
        int count = view.copies == null ? 0 : view.copies.size();
        add(KynthosBlocks.section(activity, "Saved copies (last 10)", count + " of 10 kept", null), 0);
        if (count == 0) return;
        LinearLayout rows = KynthosBlocks.rows(activity);
        for (KynthosApi.SaveCopy c : view.copies) {
            String when = SavesLogic.when(c.at, now, zone);
            String refusal = SavesLogic.refusal(view, c);
            String small = SavesLogic.meta(view, c, pc);
            if (c.waiting && view.server != null) small = "Waiting for server\n" + small;
            if (refusal != null) small = small + "\n" + refusal;
            TextView back = KynthosBlocks.button(activity, "Bring back", false);
            back.setContentDescription("Bring back save from " + when);
            if (refusal != null) {
                back.setAlpha(0.45f);
                back.setEnabled(false);
            } else {
                back.setOnClickListener(v -> confirm(c.file, when));
            }
            KynthosBlocks.row(activity, rows, when, small, back);
        }
        add(rows, 0);
    }

    private void confirm(String file, String when) {
        KynthosBlocks.confirm(activity, "Bring back this save?",
                "Kynthos will copy your present saves first, then replace them with the copy from " + when + ".",
                "Cancel", "Bring this save back",
                () -> call(() -> api.bringBackSaves(key, file), a -> {
                    broughtBack = when;
                    undone = false;
                    return null; // the undo bar says it
                })).show();
    }

    /** A card with a bold first sentence; returns it so a button can be added. */
    private LinearLayout note(String head, String text) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 4, activity));
        int pad = KynthosBlocks.cqw(activity, 3.6f);
        box.setPadding(pad, pad, pad, pad);
        box.addView(KynthosBlocks.text(activity, head, 3.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        box.addView(KynthosBlocks.text(activity, text, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        add(box, 3);
        return box;
    }

    private void add(View v, float topCqw) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = KynthosBlocks.cqw(activity, topCqw);
        content.addView(v, lp);
    }
}
