package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The shared skeleton of the first-run screens (round-12-first-run.html, screens 6 and 7): a
 * title, a plain sentence, a few rows to choose from and buttons. One API, drawn as the phone
 * (KynthosUi tokens, set by PhoneTheme) or as the TV (TvUi, so every TV theme follows), so
 * each screen is written once.
 */
final class SetupView {
    final Activity a;
    final boolean tv;
    private final TvUi ui;
    private final LinearLayout column;
    private View firstFocus;

    SetupView(Activity a) {
        this.a = a;
        this.tv = KynthosTv.isTv(a);
        FrameLayout root = new FrameLayout(a);
        column = new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setClipChildren(false);
        column.setClipToPadding(false);
        if (tv) {
            ui = new TvUi(a);
            root.setBackgroundColor(TvUi.PAGE);
            View scene = new View(a);
            scene.setBackground(new KynthosScene.Land(TvUi.PAIR, KynthosScene.timeNow(), 1f));
            root.addView(scene, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            column.setClipChildren(false); // a selected button grows: its round ends must not be cut off
            root.setClipChildren(false);
            root.addView(column, TvUi.at(ui.cq(8), ui.cq(7), ui.cq(54), ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            PhoneTheme.ensure(a);
            ui = null;
            root.setBackgroundColor(KynthosUi.PAGE);
            int pad = KynthosUi.dp(a, 20);
            boolean look = PhoneTheme.look();
            column.setPadding(pad, KynthosUi.dp(a, look ? 96 : 48), pad, pad);
            FrameLayout page = new FrameLayout(a);
            if (look) {
                a.getWindow().setStatusBarColor(PhoneTheme.current().night[3]); // the sky carries on under the clock
                View strip = new View(a);
                strip.setBackground(new KynthosScene.Strip(PhoneTheme.current(), KynthosScene.Time.DUSK, 0));
                page.addView(strip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosUi.dp(a, 132)));
            }
            page.addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            ScrollView scroll = new ScrollView(a);
            scroll.setFillViewport(true);
            scroll.addView(page, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        a.setContentView(root);
    }

    /** Empties the screen so the next state can be drawn. */
    void clear() {
        column.removeAllViews();
        firstFocus = null;
    }

    TvUi tvUi() {
        return ui;
    }

    /** A gap in the layout: 1 unit is 4dp on the phone and 0.4 of the TV's grid. */
    private int units(float u) {
        return tv ? ui.cq(u * 0.4f) : KynthosUi.dp(a, u * 4);
    }

    void add(View v, float topUnits) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = units(topUnits);
        column.addView(v, lp);
    }

    void title(String s) {
        TextView t = tv ? ui.text(s, 2.8f, TvUi.TEXT, KynthosUi.Weight.BOLD, 3)
                : KynthosUi.text(a, s, 24, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 3);
        add(t, 0);
    }

    void desc(String s) {
        TextView t = tv ? ui.text(s, 1.4f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 6)
                : KynthosUi.text(a, s, 14, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 8);
        t.setLineSpacing(0, 1.3f);
        add(t, 2);
    }

    /** A small muted line (a hint, or a status under a button). */
    TextView note(String s, float topUnits) {
        TextView t = tv ? ui.text(s, 1.2f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 4)
                : KynthosUi.text(a, s, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 4);
        t.setLineSpacing(0, 1.25f);
        add(t, topUnits);
        return t;
    }

    /** A line in the warm warning colour, for what went wrong. */
    TextView warn(String s, float topUnits) {
        TextView t = tv ? ui.text(s, 1.3f, TvUi.WARN, KynthosUi.Weight.MEDIUM, 4)
                : KynthosUi.text(a, s, 13, KynthosUi.WARN, KynthosUi.Weight.MEDIUM, 4);
        t.setLineSpacing(0, 1.25f);
        add(t, topUnits);
        return t;
    }

    /** A row to choose: a name, a muted second line (on a TV, shown at the right) and what OK does. */
    View choice(String name, String sub, Runnable onPick) {
        View v;
        if (tv) {
            v = ui.menuItem(name, sub);
        } else {
            LinearLayout card = KynthosUi.card(a);
            LinearLayout row = KynthosUi.row(a);
            LinearLayout texts = new LinearLayout(a);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(KynthosUi.text(a, name, 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
            texts.addView(KynthosUi.text(a, sub, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1));
            row.addView(texts, KynthosUi.grow());
            row.addView(KynthosUi.text(a, "Choose ›", 12, KynthosUi.SHINE, KynthosUi.Weight.MEDIUM, 1));
            card.addView(row);
            KynthosViews.focusable(card);
            v = card;
        }
        v.setOnClickListener(x -> onPick.run());
        add(v, 3);
        if (firstFocus == null) firstFocus = v;
        return v;
    }

    /** "Looking for more...": a spinner and a line, not something to press. */
    TextView waitRow(String text) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar bar = new ProgressBar(a);
        bar.setIndeterminate(true);
        if (tv) bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        int size = tv ? ui.cq(1.8f) : KynthosUi.dp(a, 18);
        row.addView(bar, new LinearLayout.LayoutParams(size, size));
        TextView t = tv ? ui.text(text, 1.3f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 2)
                : KynthosUi.text(a, text, 13, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(units(3));
        row.addView(t, tp);
        add(row, 4);
        return t;
    }

    /** A numbered check ("1  Is your PC on and awake?") with a muted line under it. */
    void step(int number, String title, String small) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int disc = tv ? ui.cq(2.6f) : KynthosUi.dp(a, 28);
        TextView n = tv ? ui.text(String.valueOf(number), 1.3f, TvUi.ACCENT, KynthosUi.Weight.BOLD, 1)
                : KynthosUi.text(a, String.valueOf(number), 13, KynthosUi.SHINE, KynthosUi.Weight.BOLD, 1);
        n.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(Math.max(2, disc / 14), tv ? TvUi.ACCENT : KynthosUi.ACCENT);
        n.setBackground(ring);
        row.addView(n, new LinearLayout.LayoutParams(disc, disc));
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(tv ? ui.text(title, 1.5f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2)
                : KynthosUi.text(a, title, 15, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2));
        texts.addView(tv ? ui.text(small, 1.2f, TvUi.MUTED, KynthosUi.Weight.REGULAR, 2)
                : KynthosUi.text(a, small, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.setMarginStart(units(3));
        row.addView(texts, tp);
        add(row, 4);
    }

    /** A button: the main choice on the screen is {@code primary}. */
    TextView button(String label, boolean primary, Runnable onClick) {
        TextView b = tv ? ui.button(label)
                : KynthosUi.button(a, label, primary ? KynthosUi.Kind.PRIMARY : KynthosUi.Kind.NORMAL);
        b.setOnClickListener(x -> onClick.run());
        add(b, 3);
        if (firstFocus == null) firstFocus = b;
        return b;
    }

    /** A row of {@code count} boxes, one per digit, added to the screen. */
    TextView[] codeBoxes(int count) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView[] boxes = new TextView[count];
        int w = tv ? ui.cq(5f) : KynthosUi.dp(a, 44);
        int h = tv ? ui.cq(6.4f) : KynthosUi.dp(a, 54);
        for (int i = 0; i < count; i++) {
            TextView b = tv ? ui.text("", 3f, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 1)
                    : KynthosUi.text(a, "", 24, KynthosUi.TEXT, KynthosUi.Weight.MONO, 1);
            b.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            if (i > 0) lp.setMarginStart(units(2));
            row.addView(b, lp);
            boxes[i] = b;
        }
        add(row, 4);
        showCode(boxes, "");
        return boxes;
    }

    /** The 4 digit matching number as two pairs ("47  31"), every box filled. */
    TextView[] numberBoxes(String number) {
        TextView[] boxes = codeBoxes(number.length());
        showCode(boxes, number);
        if (boxes.length > 2) {
            ViewGroup.LayoutParams lp = boxes[boxes.length / 2].getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) lp).setMarginStart(units(5));
            }
        }
        return boxes;
    }

    /** Fills the boxes with the digits typed so far; the next empty box is outlined in the accent. */
    void showCode(TextView[] boxes, String digits) {
        for (int i = 0; i < boxes.length; i++) {
            boolean filled = i < digits.length();
            boxes[i].setText(filled ? String.valueOf(digits.charAt(i)) : "");
            int line = i == digits.length() ? (tv ? TvUi.ACCENT : KynthosUi.ACCENT) : (tv ? KynthosUi.BORDER : KynthosUi.BORDER);
            GradientDrawable box = new GradientDrawable();
            box.setColor(tv ? Color.argb(26, 255, 255, 255) : KynthosUi.SURFACE);
            box.setCornerRadius(tv ? ui.cq(0.7f) : KynthosUi.dp(a, 10));
            box.setStroke(tv ? Math.max(2, ui.cq(0.15f)) : KynthosUi.dp(a, 2), line);
            boxes[i].setBackground(box);
        }
    }

    /** What a key of {@link #keypad} sends. */
    interface OnKey {
        void key(int digit);
    }

    static final int KEY_DELETE = -1;
    static final int KEY_CLEAR = -2;

    /** A 3 by 4 number pad: 1 to 9, then Delete, 0 and Clear. Works with touch and with the remote's D-pad. */
    void keypad(OnKey onKey) {
        String[][] labels = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"Delete", "0", "Clear"}};
        int[][] codes = {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}, {KEY_DELETE, 0, KEY_CLEAR}};
        LinearLayout pad = new LinearLayout(a);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setClipChildren(false);
        for (int r = 0; r < labels.length; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setClipChildren(false);
            for (int c = 0; c < labels[r].length; c++) {
                TextView k = tv ? ui.button(labels[r][c]) : KynthosUi.button(a, labels[r][c], KynthosUi.Kind.NORMAL);
                final int code = codes[r][c];
                k.setOnClickListener(x -> onKey.key(code));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) lp.setMarginStart(units(2));
                row.addView(k, lp);
                if (r == 1 && c == 1 && firstFocus == null) firstFocus = k;
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rp.topMargin = units(2);
            pad.addView(row, rp);
        }
        add(pad, 4);
    }

    /** Puts the remote's focus on the first thing to press (the main button when there is one). */
    void focusFirst() {
        if (firstFocus != null) firstFocus.requestFocus();
    }

    /** The remote hints at the bottom of a TV screen; nothing on a phone. */
    void hints(String... keyThenAction) {
        if (!tv) return;
        add(ui.hints(keyThenAction), 12);
    }
}
