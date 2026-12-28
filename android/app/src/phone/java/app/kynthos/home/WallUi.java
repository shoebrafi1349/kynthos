package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.gson.JsonObject;

import java.util.function.Consumer;

/**
 * Small building blocks shared by the two round 58 phone screens (Family wall editor, Screensaver settings),
 * in the round 57 look: section titles, a row of choice chips, a switch row, a text box, and the one call that
 * sends a change to the TV. Every change goes out as it is tapped; the TV answers by changing.
 */
final class WallUi {
    private WallUi() {}

    static LinearLayout.LayoutParams top(Activity a, int dp) {
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        lp.topMargin = KynthosUi.dp(a, dp);
        return lp;
    }

    /** .sec (round 58): a muted 3.2cqw medium title, an optional count at the right, 5cqw above. */
    static View section(Activity a, String title, String right) {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(KynthosBlocks.text(a, title, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.MEDIUM), KynthosUi.grow());
        if (right != null) row.addView(KynthosBlocks.text(a, right, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.MEDIUM));
        row.setPadding(0, KynthosBlocks.cqw(a, 5), 0, KynthosBlocks.cqw(a, 1.4f));
        return row;
    }

    /** .row (round 58): a label (3.5cqw) and a smaller line (2.7cqw) on the left, a control on the right, on a hairline. */
    static LinearLayout line(Activity a, String label, String sub, View control) {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(KynthosBlocks.text(a, label, 3.5f, KynthosUi.TEXT, KynthosUi.Weight.REGULAR));
        if (sub != null && !sub.isEmpty()) words.addView(KynthosBlocks.text(a, sub, 2.7f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        row.addView(words, KynthosUi.grow());
        if (control != null) row.addView(control);
        row.setPadding(0, KynthosBlocks.cqw(a, 2.8f), 0, KynthosBlocks.cqw(a, 2.8f));
        LinearLayout.LayoutParams lp = KynthosUi.matchWidth();
        row.setLayoutParams(lp);
        row.setBackground(new Hairline());
        return row;
    }

    /** A one pixel line along the bottom edge. */
    private static final class Hairline extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint p = new android.graphics.Paint();

        Hairline() {
            p.setColor(KynthosBlocks.LINE);
        }

        @Override
        public void draw(android.graphics.Canvas c) {
            android.graphics.Rect r = getBounds();
            c.drawRect(r.left, r.bottom - 1, r.right, r.bottom, p);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** A .seg of choices (2.7cqw mono, the chosen one lit); {@code onPick} gets the index tapped. */
    static View chips(Activity a, String[] labels, int selected, Consumer<Integer> onPick) {
        LinearLayout box = new LinearLayout(a);
        box.setGravity(Gravity.END);
        TextView[] all = new TextView[labels.length];
        LinearLayout seg = KynthosUi.row(a);
        seg.setBackground(KynthosBlocks.shape(Color.argb(15, 255, 255, 255), 0, 4, a));
        int p = KynthosBlocks.cqw(a, 0.7f);
        seg.setPadding(p, p, p, p);
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView c = KynthosBlocks.text(a, labels[i], 2.7f, KynthosUi.MUTED, KynthosUi.Weight.MONO);
            c.setSingleLine(true);
            c.setPadding(KynthosBlocks.cqw(a, 1.9f), KynthosBlocks.cqw(a, 1.1f), KynthosBlocks.cqw(a, 1.9f), KynthosBlocks.cqw(a, 1.1f));
            all[i] = c;
            KynthosViews.focusable(c);
            c.setOnClickListener(v -> {
                light(a, all, index);
                onPick.accept(index);
            });
            seg.addView(c, KynthosUi.wrap());
        }
        light(a, all, selected);
        box.addView(seg);
        return box;
    }

    private static void light(Activity a, TextView[] all, int on) {
        for (int i = 0; i < all.length; i++) {
            boolean sel = i == on;
            all[i].setBackground(sel ? KynthosBlocks.shape(KynthosUi.ACCENT, 0, 3, a) : null);
            all[i].setTextColor(sel ? Color.WHITE : KynthosUi.MUTED);
        }
    }

    static EditText input(Activity a, String hint, int maxChars) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(KynthosUi.TEXT);
        e.setHintTextColor(KynthosUi.MUTED);
        e.setTextSize(14);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxChars)});
        e.setBackground(KynthosBlocks.shape(KynthosBlocks.GLASS, KynthosBlocks.LINE, 3, a));
        e.setPadding(KynthosUi.dp(a, 12), KynthosUi.dp(a, 10), KynthosUi.dp(a, 12), KynthosUi.dp(a, 10));
        return e;
    }

    /** One change to the TV: {@code kind} with {@code data}. A refusal or a missing PC shows in plain words. */
    static void send(Activity a, String kind, JsonObject data, Runnable ok) {
        TvEvents.send(a, kind, data.toString(), ok, words -> KynthosTasks.toast(a, words == null ? "The TV could not be reached." : words));
    }

    static JsonObject one(String key, Object value) {
        JsonObject o = new JsonObject();
        if (value instanceof Boolean) o.addProperty(key, (Boolean) value);
        else if (value instanceof Number) o.addProperty(key, (Number) value);
        else o.addProperty(key, String.valueOf(value));
        return o;
    }

    static ViewGroup.LayoutParams matchWrap() {
        return new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
