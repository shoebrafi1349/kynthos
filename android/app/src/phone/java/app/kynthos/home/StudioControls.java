package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.google.gson.JsonPrimitive;

/**
 * The small controls of the Wall Studio's side panel, in dp because the phone is sideways there (round 65, 67):
 * section labels, wrapping chip rows, colour swatches, a slider, nudge buttons and the segmented choices that write
 * one key of a widget. Plain views; the owner decides what a tap does.
 */
final class StudioControls {
    interface IntConsumer {
        void accept(int v);
    }

    /** What a widget segment writes back: the changed widget goes to the owner's edit. */
    interface WidgetEdit {
        void edit(KynthosLayout.Widget w);
    }

    private final Context c;

    StudioControls(Context c) {
        this.c = c;
    }

    int dp(float v) {
        return KynthosUi.dp(c, v);
    }

    TextView label(String s) {
        TextView t = KynthosUi.text(c, s.toUpperCase(), 10, KynthosUi.MUTED, KynthosUi.Weight.MONO, 1);
        t.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(5);
        t.setLayoutParams(lp);
        return t;
    }

    View swatch(int color, boolean on, View.OnClickListener l) {
        View v = new View(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(dp(on ? 2.5f : 1f), on ? Color.WHITE : 0x33FFFFFF);
        v.setBackground(d);
        v.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
        lp.rightMargin = dp(8);
        v.setLayoutParams(lp);
        return v;
    }

    FlowRow flow() {
        return new FlowRow(c);
    }

    TextView chip(String label, boolean on, String family, View.OnClickListener l) {
        TextView t = KynthosUi.text(c, label, 12, on ? Color.WHITE : KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        if (family != null) t.setTypeface(Fonts.typeface(c, family, false));
        t.setPadding(dp(11), dp(6), dp(11), dp(6));
        t.setBackground(KynthosBlocks.shape(on ? Color.argb(40, 255, 45, 85) : Color.argb(15, 255, 255, 255),
                on ? KynthosUi.ACCENT : KynthosBlocks.LINE, 4, c));
        t.setOnClickListener(l);
        return t;
    }

    /** A chip row for one string key of a widget. */
    View seg(KynthosLayout.Widget w, String key, String[][] opts, String fallback, WidgetEdit edit) {
        FlowRow row = new FlowRow(c);
        String cur = w.str(key, fallback);
        for (String[] o : opts) row.addView(chip(o[1], o[0].equals(cur), null, v -> edit.edit(w.with(key, new JsonPrimitive(o[0])))));
        return row;
    }

    View slider(int min, int max, int value, IntConsumer onDone) {
        SeekBar bar = new SeekBar(c);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.getProgressDrawable().setTint(KynthosUi.ACCENT);
        bar.getThumb().setTint(KynthosUi.ACCENT);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {}
            @Override public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                onDone.accept(min + s.getProgress());
            }
        });
        return bar;
    }

    /** The "Move and size" buttons (prototype): four arrows by 1 percent and width, height by 2. */
    View nudge(KynthosLayout.Widget w, WidgetEdit edit) {
        FlowRow row = new FlowRow(c);
        Object[][] buttons = {
                {"◀", -1.0, 0.0, 0.0, 0.0}, {"▲", 0.0, -1.0, 0.0, 0.0},
                {"▼", 0.0, 1.0, 0.0, 0.0}, {"▶", 1.0, 0.0, 0.0, 0.0},
                {"width −", 0.0, 0.0, -2.0, 0.0}, {"width +", 0.0, 0.0, 2.0, 0.0},
                {"height −", 0.0, 0.0, 0.0, -2.0}, {"height +", 0.0, 0.0, 0.0, 2.0}};
        for (Object[] b : buttons) {
            double dx = (Double) b[1], dy = (Double) b[2], dw = (Double) b[3], dh = (Double) b[4];
            TextView t = chip((String) b[0], false, null, v -> edit.edit(StudioLogic.nudged(w, dx, dy, dw, dh)));
            t.setContentDescription("Move and size " + b[0]);
            row.addView(t);
        }
        return row;
    }

    /** A wrapping row: the panel is narrow, so chips flow onto the next line. */
    static final class FlowRow extends ViewGroup {
        private final int gap;

        FlowRow(Context c) {
            super(c);
            gap = KynthosUi.dp(c, 5);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int maxW = MeasureSpec.getSize(wSpec);
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                ch.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
                if (x > 0 && x + ch.getMeasuredWidth() > maxW) {
                    x = 0;
                    y += rowH + gap;
                    rowH = 0;
                }
                x += ch.getMeasuredWidth() + gap;
                rowH = Math.max(rowH, ch.getMeasuredHeight());
            }
            setMeasuredDimension(maxW, y + rowH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int maxW = r - l;
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
                if (x > 0 && x + w > maxW) {
                    x = 0;
                    y += rowH + gap;
                    rowH = 0;
                }
                ch.layout(x, y, x + w, y + h);
                x += w + gap;
                rowH = Math.max(rowH, h);
            }
        }
    }

    /** A line of three-column rows for thumbnail tiles; {@code tiles} are laid out left to right, top to bottom. */
    LinearLayout grid(java.util.List<View> tiles, int columns) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        for (int i = 0; i < tiles.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(c);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                rp.bottomMargin = dp(6);
                col.addView(row, rp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMarginEnd(i % columns == columns - 1 ? 0 : dp(6));
            row.addView(tiles.get(i), lp);
        }
        if (row != null) {
            for (int i = tiles.size() % columns; i != 0 && i < columns; i++) {
                row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }
        return col;
    }
}
