package app.kynthos.home;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The TV's pop-ups, from round-6-tv.html screens B and C: a glass card in the
 * middle of a dark scrim, with a mono eyebrow, a bold title, a muted line, an
 * optional neon-ringed text field the TV's keyboard types into, and .tvbtn
 * buttons. OK on a button does it, Back cancels. Sized in cq like the rest of
 * the TV, coloured from TvUi so every theme (E1-E8) follows.
 */
final class TvDialog {
    interface OnText {
        void done(String text);
    }

    private final Activity a;
    private final TvUi ui;
    private final Dialog dialog;
    private final LinearLayout card;
    private final LinearLayout actions;

    private TvDialog(Activity a, String eyebrow, boolean warn, String title, String about) {
        this.a = a;
        this.ui = new TvUi(a);
        dialog = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dialog.setCanceledOnTouchOutside(true);

        FrameLayout scrim = new FrameLayout(a);
        scrim.setBackgroundColor(TvUi.page(158));
        scrim.setClipChildren(false);
        scrim.setOnClickListener(v -> dialog.cancel());
        scrim.setFocusable(false); // clickable would make it focusable: the buttons hold the focus

        card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        int pad = ui.cq(2.2f);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable glass = round(TvUi.SHEET, 1.4f);
        glass.setStroke(Math.max(1, ui.cq(0.06f)), Color.argb(23, 255, 255, 255));
        card.setBackground(glass);
        card.setElevation(ui.cq(1.5f));
        card.setClickable(true); // a tap on the card is not a tap on the scrim
        card.setFocusable(false);

        boolean hasEyebrow = !eyebrow.isEmpty();
        if (hasEyebrow) {
            TextView eb = ui.text(eyebrow, 1.1f, warn ? TvUi.WARN : TvUi.ACCENT, KynthosUi.Weight.SEMIBOLD, 1);
            card.addView(eb);
        }
        TextView t = ui.text(title, 2f, TvUi.TEXT, KynthosUi.Weight.BOLD, 3);
        LinearLayout.LayoutParams tp = wrapWidth();
        tp.topMargin = hasEyebrow ? ui.cq(0.2f) : 0;
        card.addView(t, tp);
        if (about != null && !about.isEmpty()) {
            TextView d = ui.text(about, 1.15f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 4);
            d.setLineSpacing(0, 1.3f);
            LinearLayout.LayoutParams dp = wrapWidth();
            dp.topMargin = ui.cq(0.5f);
            card.addView(d, dp);
        }

        actions = new LinearLayout(a);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);

        scrim.addView(card, new FrameLayout.LayoutParams(ui.cq(46), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dialog.setContentView(scrim);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            // Full screen like the TV home: no system bars over the scrim.
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                if (w.getInsetsController() != null) {
                    w.getInsetsController().hide(android.view.WindowInsets.Type.systemBars());
                    w.getInsetsController().setSystemBarsBehavior(
                            android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams wa = w.getAttributes();
                wa.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(wa);
            }
        }
    }

    /** Screen B: a name to type (New row, Rename). OK on the keyboard or the primary button saves. */
    static void ask(Activity a, String eyebrow, String title, String about, String start, String okLabel, OnText done) {
        ask(a, eyebrow, title, about, start, okLabel, false, done);
    }

    /** As above, for a network address: no word suggestions and no capital first letter. */
    static void askAddress(Activity a, String eyebrow, String title, String about, String okLabel, OnText done) {
        ask(a, eyebrow, title, about, "", okLabel, false, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, done);
    }

    /** As above; with {@code allowEmpty} an empty field is an answer too (an app's own name back). */
    static void ask(Activity a, String eyebrow, String title, String about, String start, String okLabel,
                    boolean allowEmpty, OnText done) {
        ask(a, eyebrow, title, about, start, okLabel, allowEmpty,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, done);
    }

    private static void ask(Activity a, String eyebrow, String title, String about, String start, String okLabel,
                            boolean allowEmpty, int inputType, OnText done) {
        if (a.isFinishing()) return;
        TvDialog d = new TvDialog(a, eyebrow, false, title, about);
        EditText input = d.field(start);
        input.setInputType(inputType);
        Runnable save = () -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty() && !allowEmpty) return; // nothing to save yet: the card stays
            d.dialog.dismiss();
            done.done(text);
        };
        input.setOnEditorActionListener((v, action, e) -> {
            boolean enter = e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN;
            if (action != EditorInfo.IME_ACTION_DONE && !enter) return false;
            save.run();
            return true;
        });
        d.button("Cancel", false, () -> d.dialog.cancel());
        d.button(okLabel, false, save);
        d.finish();
        Window w = d.dialog.getWindow();
        if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.dialog.show();
        input.requestFocus();
    }

    /**
     * A short list to pick from (the city results): one button per label, stacked, the first has the focus; the last
     * button, and Back, say none of them ({@code onNone}).
     */
    static void pick(Activity a, String eyebrow, String title, String about, String[] labels, String none,
                     java.util.function.IntConsumer onPick, Runnable onNone) {
        pick(a, eyebrow, title, about, null, 0, 0, labels, none, onPick, onNone);
    }

    /** As {@link #pick}, with a picture under the words (a game's cover). {@code art} may be null. */
    static void pick(Activity a, String eyebrow, String title, String about, View art, int artW, int artH,
                     String[] labels, String none, java.util.function.IntConsumer onPick, Runnable onNone) {
        if (a.isFinishing()) return;
        TvDialog d = new TvDialog(a, eyebrow, false, title, about);
        if (art != null) {
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(artW, artH);
            ap.topMargin = d.ui.cq(0.8f);
            d.card.addView(art, ap);
        }
        d.actions.setOrientation(LinearLayout.VERTICAL);
        d.dialog.setOnCancelListener(x -> onNone.run());
        TextView first = null;
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView b = d.button(labels[i], false, () -> {
                d.dialog.dismiss();
                onPick.accept(index);
            });
            if (first == null) first = b;
        }
        d.button(none, false, () -> d.dialog.cancel());
        d.finish();
        d.dialog.show();
        if (first != null) first.requestFocus();
    }

    /**
     * Screen C: a yes-or-no about something that cannot be taken back. The
     * safe button comes first and has the focus; the other is in red.
     */
    static void confirm(Activity a, String eyebrow, String title, String about, String safe, String go, Runnable onGo) {
        two(a, eyebrow, title, about, safe, go, true, onGo);
    }

    /** Something to know with a helpful next step: like {@link #confirm}, but nothing here is dangerous, so nothing is red. */
    static void advise(Activity a, String eyebrow, String title, String about, String close, String go, Runnable onGo) {
        two(a, eyebrow, title, about, close, go, false, onGo);
    }

    private static void two(Activity a, String eyebrow, String title, String about, String safe, String go, boolean danger, Runnable onGo) {
        if (a.isFinishing()) return;
        TvDialog d = new TvDialog(a, eyebrow, true, title, about);
        TextView keep = d.button(safe, false, () -> d.dialog.cancel());
        d.button(go, danger, () -> {
            d.dialog.dismiss();
            onGo.run();
        });
        d.finish();
        d.dialog.show();
        keep.requestFocus();
    }

    /** An offer (the Kynthos update): the primary button has the focus, Back or the other one says later. */
    static void offer(Activity a, String eyebrow, String title, String about, String later, String go, Runnable onLater, Runnable onGo) {
        if (a.isFinishing()) return;
        TvDialog d = new TvDialog(a, eyebrow, false, title, about);
        d.dialog.setOnCancelListener(x -> onLater.run());
        d.button(later, false, () -> d.dialog.cancel());
        TextView yes = d.button(go, false, () -> {
            d.dialog.dismiss();
            onGo.run();
        });
        d.finish();
        d.dialog.show();
        yes.requestFocus();
    }

    /** A two-way question with no eyebrow: the first button has the focus, the second (or Back) is the way out. */
    static void choose(Activity a, String title, String about, String first, String second, Runnable onFirst, Runnable onSecond) {
        if (a.isFinishing()) return;
        TvDialog d = new TvDialog(a, "", false, title, about);
        d.dialog.setOnCancelListener(x -> onSecond.run());
        TextView go = d.button(first, false, () -> {
            d.dialog.dismiss();
            onFirst.run();
        });
        d.button(second, false, () -> d.dialog.cancel());
        d.finish();
        d.dialog.show();
        go.requestFocus();
    }

    /**
     * A numbered guide (round-13 screen 8): steps of {title, small line} and three buttons. The first
     * button keeps the card open, "check" dismisses it only when it answers true, "later" dismisses.
     */
    static void guide(Activity a, String eyebrow, String title, String about, String[][] steps,
                      String[] labels, Runnable first, java.util.function.BooleanSupplier check, Runnable later) {
        if (a.isFinishing()) return;
        TvDialog d = new TvDialog(a, eyebrow, false, title, about);
        for (int i = 0; i < steps.length; i++) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(d.round(Color.argb(15, 255, 255, 255), 0.9f));
            int p = d.ui.cq(1.1f);
            row.setPadding(p, p, p, p);
            TextView n = d.ui.text(String.valueOf(i + 1), 1.1f, TvUi.DARK_TEXT, KynthosUi.Weight.BOLD, 1);
            n.setGravity(Gravity.CENTER);
            n.setBackground(d.round(TvUi.DAY, 1.2f));
            row.addView(n, new LinearLayout.LayoutParams(d.ui.cq(2.4f), d.ui.cq(2.4f)));
            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(d.ui.text(steps[i][0], 1.1f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 3));
            col.addView(d.ui.text(steps[i][1], 1.05f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 3));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cp.setMarginStart(d.ui.cq(1.1f));
            row.addView(col, cp);
            LinearLayout.LayoutParams rp = d.wrapWidth();
            rp.topMargin = d.ui.cq(0.8f);
            d.card.addView(row, rp);
        }
        d.actions.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        TextView open = d.button(labels[0], false, first);
        d.button(labels[1], false, () -> {
            if (check.getAsBoolean()) d.dialog.dismiss();
        });
        d.button(labels[2], false, () -> d.dialog.cancel());
        d.dialog.setOnCancelListener(x -> later.run());
        d.finish();
        d.dialog.show();
        open.requestFocus();
    }

    private void finish() {
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.topMargin = ui.cq(1.8f);
        card.addView(actions, ap);
    }

    private LinearLayout.LayoutParams wrapWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private GradientDrawable round(int fill, float radiusCq) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(ui.cq(radiusCq));
        return d;
    }

    /** The text box: a soft fill and one clear line, text at 1.3. */
    private EditText field(String start) {
        EditText input = new EditText(a);
        input.setText(start == null ? "" : start);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.cq(1.3f));
        input.setTextColor(TvUi.TEXT);
        input.setHighlightColor((TvUi.ACCENT & 0x00FFFFFF) | (90 << 24));
        input.setTypeface(KynthosUi.font(a, KynthosUi.Weight.MEDIUM));
        input.setGravity(Gravity.CENTER_VERTICAL);
        if (android.os.Build.VERSION.SDK_INT >= 26) input.setDefaultFocusHighlightEnabled(false);
        int halo = ui.cq(0.3f);
        GradientDrawable outer = round(Color.TRANSPARENT, 1.1f);
        GradientDrawable inner = round(Color.argb(15, 255, 255, 255), 0.8f);
        inner.setStroke(Math.max(1, ui.cq(0.15f)), TvUi.ACCENT);
        LayerDrawable bg = new LayerDrawable(new Drawable[]{outer, inner});
        bg.setLayerInset(1, halo, halo, halo, halo);
        input.setBackground(bg);
        input.setPadding(halo + ui.cq(1.1f), 0, halo + ui.cq(1.1f), 0);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(TvUi.TEXT);
            cursor.setSize(Math.max(2, ui.cq(0.1f)), ui.cq(1.6f));
            input.setTextCursorDrawable(cursor);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.cq(3.6f) + 2 * halo);
        lp.topMargin = ui.cq(1.4f) - halo;
        lp.leftMargin = -halo;
        lp.rightMargin = -halo;
        card.addView(input, lp);
        return input;
    }

    /** A soft fill; focused, white with dark words, a little bigger. */
    private TextView button(String label, boolean danger, Runnable go) {
        int idle = danger ? TvUi.DANGER : TvUi.TEXT;
        TextView b = ui.text(label, 1.2f, idle, KynthosUi.Weight.SEMIBOLD, 1);
        b.setPadding(ui.cq(1.7f), ui.cq(0.8f), ui.cq(1.7f), ui.cq(0.8f));
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        // The focus look is ours; without this the dialog window adds Android's grey box.
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setDefaultFocusHighlightEnabled(false);
        GradientDrawable off = round(Color.argb(26, 255, 255, 255), 0.8f);
        b.setBackground(off);
        b.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable on = round(TvUi.TEXT, 0.8f);
                b.setBackground(on);
                b.setTextColor(danger ? 0xFFA3142F : TvUi.DARK_TEXT);
            } else {
                b.setBackground(off);
                b.setTextColor(idle);
            }
            TvUi.grow(v, has, 1.06f);
        });
        b.setOnClickListener(v -> go.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (actions.getChildCount() > 0) {
            if (actions.getOrientation() == LinearLayout.VERTICAL) lp.topMargin = ui.cq(0.7f);
            else lp.setMarginStart(ui.cq(0.9f));
        }
        actions.addView(b, lp);
        return b;
    }
}
