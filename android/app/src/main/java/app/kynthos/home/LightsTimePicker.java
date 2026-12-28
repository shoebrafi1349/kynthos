package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.Locale;
import java.util.function.IntConsumer;

/**
 * Reusable 24-hour day timeline bar, hour ticks, and clock bottom sheet shared by
 * {@link LightsPage} and {@link LightsScheduleSheet}.
 */
final class LightsTimePicker {
    private LightsTimePicker() {}

    static View dayBarView(Context c, float[] seg, int nowMin, String contentDescription) {
        final float[] segments = seg == null ? new float[0] : seg;
        int dayH = KynthosUi.dp(c, 12);
        View bar = new View(c) {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int w = getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec);
                int h = resolveSize(dayH, heightMeasureSpec);
                setMeasuredDimension(w, h);
            }

            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                float w = getWidth();
                float h = getHeight();
                paint.setColor(Color.argb(31, 255, 255, 255));
                canvas.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
                paint.setColor(KynthosUi.ACCENT);
                for (int i = 0; i + 1 < segments.length; i += 2) {
                    canvas.drawRoundRect(segments[i] * w, 0, segments[i + 1] * w, h, h / 2, h / 2, paint);
                }
                if (nowMin >= 0) {
                    paint.setColor(Color.WHITE);
                    float x = nowMin / 1440f * w;
                    canvas.drawRect(x - 1.5f, -2, x + 1.5f, h + 2, paint);
                }
            }
        };
        bar.setLayoutParams(new LinearLayout.LayoutParams(-1, dayH));
        if (contentDescription != null) bar.setContentDescription(contentDescription);
        return bar;
    }

    static View dayTicksView(Context c) {
        LinearLayout t = KynthosUi.row(c);
        String[] marks = {"12 am", "6 am", "12 pm", "6 pm", "12 am"};
        for (int i = 0; i < marks.length; i++) {
            TextView m = KynthosBlocks.text(c, marks[i], 2.8f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR);
            m.setGravity(i == 0 ? Gravity.START : i == marks.length - 1 ? Gravity.END : Gravity.CENTER);
            t.addView(m, KynthosUi.grow());
        }
        return t;
    }

    static void openTimeSheet(
            Activity a,
            String title,
            String subtitle,
            int initialMinutes,
            int[] quickOptions,
            IntConsumer onPick) {
        LinearLayout sheetBody = new LinearLayout(a);
        BottomSheetDialog d = KynthosBlocks.sheet(a, sheetBody);
        int[] tmp = {initialMinutes < 0 ? 0 : initialMinutes % 1440};
        sheetBody.addView(KynthosBlocks.text(a, title, 5f, KynthosUi.TEXT, KynthosUi.Weight.BOLD));
        if (subtitle != null && !subtitle.isEmpty()) {
            sheetBody.addView(KynthosBlocks.text(a, subtitle, 3.2f, KynthosUi.MUTED, KynthosUi.Weight.REGULAR));
        }
        LinearLayout holder = new LinearLayout(a);
        holder.setOrientation(LinearLayout.VERTICAL);
        sheetBody.addView(holder, SubPage.top(a, 3));
        Runnable[] redraw = new Runnable[1];
        redraw[0] = () -> {
            holder.removeAllViews();
            holder.addView(clockRow(a, tmp, redraw[0]), KynthosUi.matchWidth());
            if (quickOptions != null && quickOptions.length > 0) {
                holder.addView(quickRow(a, quickOptions, tmp, redraw[0]), SubPage.top(a, 3));
            }
            TextView ok = KynthosBlocks.button(a, "Set " + LightsLogic.formatMinutes(tmp[0]), true);
            ok.setMinHeight(KynthosUi.dp(a, 48));
            ok.setOnClickListener(v -> {
                d.dismiss();
                if (onPick != null) onPick.accept(tmp[0]);
            });
            holder.addView(ok, SubPage.top(a, 4));
            KynthosMotion.pressAll(holder);
        };
        redraw[0].run();
        d.show();
    }

    private static View clockRow(Context a, int[] tmp, Runnable redraw) {
        int m = tmp[0];
        int h = m / 60;
        int h12 = h % 12 == 0 ? 12 : h % 12;
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER);
        row.addView(stepper(a, String.valueOf(h12), 60, tmp, redraw));
        row.addView(KynthosBlocks.text(a, ":", 8f, KynthosUi.MUTED, KynthosUi.Weight.BOLD));
        row.addView(stepper(a, String.format(Locale.US, "%02d", m % 60), 15, tmp, redraw));
        LinearLayout ap = new LinearLayout(a);
        ap.setOrientation(LinearLayout.VERTICAL);
        ap.addView(chip(a, "am", h < 12, v -> {
            if (tmp[0] >= 720) tmp[0] -= 720;
            redraw.run();
        }));
        ap.addView(chip(a, "pm", h >= 12, v -> {
            if (tmp[0] < 720) tmp[0] += 720;
            redraw.run();
        }), chipTopMargin(a));
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(-2, -2);
        apLp.setMarginStart(KynthosBlocks.cqw(a, 4f));
        row.addView(ap, apLp);
        return row;
    }

    private static LinearLayout.LayoutParams chipTopMargin(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = KynthosBlocks.cqw(c, 1.5f);
        return lp;
    }

    private static View stepper(Context a, String value, int step, int[] tmp, Runnable redraw) {
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(arrow(a, "▲", "Up", step, tmp, redraw, step));
        TextView v = KynthosBlocks.text(a, value, 9f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        v.setGravity(Gravity.CENTER);
        v.setMinWidth(KynthosBlocks.cqw(a, 16f));
        col.addView(v);
        col.addView(arrow(a, "▼", "Down", -step, tmp, redraw, step));
        return col;
    }

    private static View arrow(Context a, String glyph, String word, int delta, int[] tmp, Runnable redraw, int step) {
        TextView t = KynthosBlocks.text(a, glyph, 4f, KynthosUi.TEXT, KynthosUi.Weight.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(KynthosUi.dp(a, 64));
        t.setMinHeight(KynthosUi.dp(a, 48));
        t.setBackground(KynthosBlocks.shape(KynthosUi.SURFACE_2, KynthosUi.BORDER, 3f, a));
        t.setContentDescription((step == 60 ? "Hour " : "Minutes ") + word.toLowerCase(Locale.US));
        KynthosViews.focusable(t);
        t.setOnClickListener(v -> {
            tmp[0] = LightsLogic.stepMinutes(tmp[0], delta);
            redraw.run();
        });
        return t;
    }

    private static View quickRow(Context a, int[] options, int[] tmp, Runnable redraw) {
        LinearLayout row = KynthosUi.row(a);
        row.setGravity(Gravity.CENTER);
        for (int q : options) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginEnd(KynthosBlocks.cqw(a, 1.6f));
            row.addView(chip(a, LightsLogic.formatMinutes(q), tmp[0] == q, v -> {
                tmp[0] = q;
                redraw.run();
            }), lp);
        }
        return row;
    }

    static View chip(Context a, String text, boolean selected, View.OnClickListener click) {
        TextView t = KynthosBlocks.text(a, text, 3.4f, selected ? Color.WHITE : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(KynthosUi.dp(a, 48));
        t.setMinHeight(KynthosUi.dp(a, 48));
        t.setPadding(KynthosBlocks.cqw(a, 3), 0, KynthosBlocks.cqw(a, 3), 0);
        t.setBackground(KynthosBlocks.shape(selected ? KynthosUi.ACCENT : KynthosUi.SURFACE_2, selected ? KynthosUi.ACCENT : KynthosUi.BORDER, 3f, a));
        KynthosViews.focusable(t);
        t.setOnClickListener(click);
        return t;
    }
}
