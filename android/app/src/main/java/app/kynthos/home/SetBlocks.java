package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The pieces the round 57 prototype's Settings screens share (.group h4, .who, .row with its value and chevron, .para,
 * .typebox), built from {@link KynthosBlocks} sizes. Settings and every page it opens use these and nothing of their own.
 */
final class SetBlocks {
    private SetBlocks() {}

    /** The page: lamp, back button and title, a scrolling body, no tab bar (the Settings tree has none). */
    private static final java.util.Set<Activity> ENTERED = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    static void show(Activity a, String title, View body) {
        a.setContentView(SubPage.wrap(a, title, body, -1));
        KynthosMotion.pressAll(body);
        // The rows settle in once when the screen opens, not again each time it redraws after a tap.
        if (body instanceof android.view.ViewGroup && ENTERED.add(a)) KynthosMotion.enterChildren((android.view.ViewGroup) body);
    }

    /** .group h4: a 3.2cqw muted medium label, 4.6cqw above and 1cqw below. */
    static TextView groupLabel(Activity a, String title) {
        if (PhoneTheme.look()) {
            TextView h = KynthosBlocks.text(a, title, 4.4f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
            h.setPadding(0, KynthosBlocks.cqw(a, 4.6f), 0, KynthosBlocks.cqw(a, 2f));
            return h;
        }
        TextView t = KynthosBlocks.text(a, title, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.MEDIUM);
        t.setPadding(0, KynthosBlocks.cqw(a, 4.6f), 0, KynthosBlocks.cqw(a, 1f));
        return t;
    }

    /** A group: its label, then the hairline rows container, both added to {@code body}. */
    static LinearLayout group(Activity a, LinearLayout body, String title) {
        LinearLayout rows = KynthosBlocks.rows(a);
        if (rows instanceof KynthosBlocks.Rows) {
            ((KynthosBlocks.Rows) rows).heading(title);
            body.addView(rows, SubPage.top(a, 3.6f));
            return rows;
        }
        body.addView(groupLabel(a, title), KynthosUi.matchWidth());
        body.addView(rows, KynthosUi.matchWidth());
        return rows;
    }

    /** A row that opens something: the label and a muted value with a chevron. Returns the value to update later. */
    static TextView nav(Activity a, LinearLayout rows, String label, String value, Runnable go) {
        TextView v = KynthosBlocks.value(a, chevron(value));
        LinearLayout row = KynthosBlocks.row(a, rows, label, null, v);
        row.setOnClickListener(x -> go.run());
        return v;
    }

    /** The text a nav row's value shows. */
    static String chevron(String value) {
        return value == null || value.isEmpty() ? "›" : value + " ›";
    }

    /**
     * The one clearly named row that holds what the prototype's page does not show ("More details", "Advanced").
     * It sits in a hairline group at the end of {@code body}; the returned column is hidden until the row is tapped,
     * and the row's value flips between a chevron and "hide". Put the page's extra rows and cards in the column.
     */
    static LinearLayout more(Activity a, LinearLayout body, String label) {
        LinearLayout rows = KynthosBlocks.rows(a);
        TextView value = KynthosBlocks.value(a, "›");
        LinearLayout row = KynthosBlocks.row(a, rows, label, null, value);
        body.addView(rows, PhoneTheme.look() ? SubPage.top(a, 3.6f) : KynthosUi.matchWidth());
        LinearLayout extra = new LinearLayout(a);
        extra.setOrientation(LinearLayout.VERTICAL);
        extra.setVisibility(View.GONE);
        body.addView(extra, SubPage.top(a, 2.4f));
        row.setContentDescription(label);
        row.setOnClickListener(x -> {
            boolean open = extra.getVisibility() != View.VISIBLE;
            extra.setVisibility(open ? View.VISIBLE : View.GONE);
            value.setText(open ? "hide ⌃" : "›");
            // It often opens below the edge of the screen: bring the row and what it opened into view.
            if (open) row.post(() -> row.requestRectangleOnScreen(new android.graphics.Rect(0, 0, row.getWidth(),
                    Math.min(a.getResources().getDisplayMetrics().heightPixels * 2 / 3, row.getHeight() + extra.getHeight()))));
        });
        return extra;
    }

    /** A row with a switch. */
    static LinearLayout toggleRow(Activity a, LinearLayout rows, String label, boolean on, KynthosUi.OnToggle onToggle) {
        return KynthosBlocks.row(a, rows, label, null, KynthosBlocks.toggle(a, on, onToggle));
    }

    /** .para with the prototype's 2cqw above and below. */
    static TextView para(Activity a, String text) {
        TextView t = SubPage.para(a, text);
        t.setPadding(0, KynthosBlocks.cqw(a, 2f), 0, KynthosBlocks.cqw(a, 2f));
        return t;
    }

    /** .who: the glass card with the accent avatar tile, the name and a muted line. */
    static View who(Activity a, String name, String line) {
        LinearLayout card = KynthosUi.row(a);
        card.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3.4f, a));
        int p = KynthosBlocks.cqw(a, 3.4f);
        card.setPadding(p, p, p, p);
        String letter = name == null || name.isEmpty() ? "D" : name.substring(0, 1).toUpperCase(java.util.Locale.US);
        TextView av = KynthosBlocks.text(a, letter, 4.6f, PhoneTheme.look() ? KynthosUi.DAY_INK : Color.WHITE, KynthosUi.Weight.BOLD);
        av.setGravity(android.view.Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, PhoneTheme.look() ? new int[]{KynthosUi.DAY, KynthosUi.DAY} : new int[]{KynthosUi.ACCENT, KynthosUi.ACCENT_DEEP});
        g.setCornerRadius(KynthosBlocks.cqw(a, 3f));
        av.setBackground(g);
        int s = KynthosBlocks.cqw(a, 12f);
        card.addView(av, new LinearLayout.LayoutParams(s, s));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, name, 3.8f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD));
        words.addView(KynthosBlocks.text(a, line, 3.1f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        LinearLayout.LayoutParams wp = KynthosUi.grow();
        wp.setMarginStart(KynthosBlocks.cqw(a, 3f));
        card.addView(words, wp);
        return card;
    }

    /** .typebox: a 12cqw glass field with a 3cqw radius. */
    static EditText typebox(Activity a, String hint) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setHintTextColor(KynthosUi.MUTED);
        e.setTextColor(KynthosUi.TEXT);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, KynthosBlocks.cqw(a, 4f));
        e.setTypeface(KynthosUi.font(a, KynthosUi.Weight.MEDIUM));
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setBackground(PhoneTheme.look() ? KynthosBlocks.shape(Color.argb(102, 0, 0, 0), Color.argb(48, 255, 255, 255), 3f, a)
                : KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3f, a));
        e.setPadding(KynthosBlocks.cqw(a, 4f), 0, KynthosBlocks.cqw(a, 4f), 0);
        e.setMinHeight(KynthosBlocks.cqw(a, 12f));
        e.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, KynthosBlocks.cqw(a, 12f)));
        return e;
    }

    /** A body with the page's own side padding. */
    static LinearLayout body(Activity a) {
        return SubPage.body(a);
    }

    /** The sheet's title (.sheet h3, 5cqw semibold) as its first line. */
    static void sheetTitle(Activity a, LinearLayout body, String title) {
        LinearLayout.LayoutParams tp = KynthosUi.matchWidth();
        tp.bottomMargin = KynthosBlocks.cqw(a, 1.5f);
        body.addView(KynthosBlocks.text(a, title, 5f, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD), tp);
    }
}
