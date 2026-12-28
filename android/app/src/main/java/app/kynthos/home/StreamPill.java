package app.kynthos.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The stats pill (round-9-stream-tools.html, frames 1 and 2): one quiet glass pill in the corner
 * with frame rate, total delay and bitrate, a dot that turns amber or red when the stream is in
 * trouble, and a tap to expand it into the detail card with a short bitrate history. Everything
 * shown is a value the stream engine measured; a number that was not measured is left out.
 */
final class StreamPill extends FrameLayout {
    private static final int HISTORY = 24;
    private static final float HOST_HOT_CELSIUS = 80f;

    private final StreamStyle st;
    private final Runnable onExpandChanged;
    private StreamStats.Snapshot last;
    private List<Float> history = new ArrayList<>();
    private Float hostGpu;
    private boolean expanded;

    StreamPill(Context c, StreamStyle st, boolean expanded, Runnable onExpandChanged) {
        super(c);
        this.st = st;
        this.expanded = expanded;
        this.onExpandChanged = onExpandChanged;
        setClickable(true);
        setFocusable(false);
        setOnClickListener(v -> setExpanded(!this.expanded));
        render();
    }

    boolean isExpanded() {
        return expanded;
    }

    void setExpanded(boolean on) {
        if (expanded == on) return;
        expanded = on;
        render();
        if (onExpandChanged != null) onExpandChanged.run();
    }

    void setHostGpuCelsius(Float celsius) {
        hostGpu = celsius;
        if (expanded) render();
    }

    void update(StreamStats.Snapshot s) {
        last = s;
        history = StreamStats.pushHistory(history, s.bitrateMbps >= 0 ? s.bitrateMbps : s.fps, HISTORY);
        render();
    }

    private int healthColor() {
        if (last == null) return st.muted;
        switch (StreamStats.health(last)) {
            case BAD: return st.danger;
            case WARN: return st.warn;
            default: return st.ok;
        }
    }

    private void render() {
        removeAllViews();
        if (expanded) renderCard(); else renderPill();
    }

    private View dot() {
        View d = new View(getContext());
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(healthColor());
        d.setBackground(g);
        d.setLayoutParams(new LinearLayout.LayoutParams(st.cq(0.9f), st.cq(0.9f)));
        return d;
    }

    private void renderPill() {
        LinearLayout pill = new LinearLayout(getContext());
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(st.cq(1.1f), st.cq(0.6f), st.cq(1.3f), st.cq(0.6f));
        pill.setBackground(st.round(st.glass, st.glassLine, 3f));
        pill.addView(dot());
        if (last == null) {
            TextView waiting = st.text("measuring", 1.45f, st.muted, KynthosUi.Weight.MONO);
            LinearLayout.LayoutParams lp = StreamStyle.wrap();
            lp.setMarginStart(st.cq(0.9f));
            pill.addView(waiting, lp);
        } else {
            List<String> parts = new ArrayList<>(StreamStats.pillParts(last));
            // The size the stream really asked for leads ("Native 720p 30 · 3.4 Mb/s"): after a game's
            // ceiling or 120 fps it differs from the plan's step. The bitrate beside it is the one the host
            // reports as running (StreamStats), not the plan's number. The delay follows the fps.
            StreamPlan.Step running = StreamQuality.sentStep();
            int delayAt = running == null ? 1 : 2;
            if (running != null) parts.add(0, StreamQualityText.pillStep(running));
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) {
                    TextView sep = st.text("·", 1.45f, st.muted, KynthosUi.Weight.MONO);
                    LinearLayout.LayoutParams sp = StreamStyle.wrap();
                    sp.setMarginStart(st.cq(0.9f));
                    pill.addView(sep, sp);
                }
                boolean isDelay = i == delayAt;
                int color = isDelay && StreamStats.delayIsHigh(last) ? st.warn : st.text;
                LinearLayout.LayoutParams lp = StreamStyle.wrap();
                lp.setMarginStart(st.cq(0.9f));
                pill.addView(st.text(parts.get(i), 1.45f, color, KynthosUi.Weight.MONO), lp);
            }
        }
        addView(pill, new FrameLayout.LayoutParams(-2, -2));
    }

    private void renderCard() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(st.cq(1.5f), st.cq(1.3f), st.cq(1.5f), st.cq(1.3f));
        card.setBackground(st.round(st.glass, st.glassLine, 1.6f));

        LinearLayout head = new LinearLayout(getContext());
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = st.text("STREAM", 1.25f, st.muted, KynthosUi.Weight.SEMIBOLD);
        title.setLetterSpacing(0.12f);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        if (last != null) {
            StreamStats.Health h = StreamStats.health(last);
            head.addView(st.text(StreamStats.healthWord(h), 1.25f, healthColor(), KynthosUi.Weight.MONO));
        }
        card.addView(head, StreamStyle.match());

        if (last == null) {
            TextView t = st.text("measuring the first second", 1.35f, st.muted, KynthosUi.Weight.MONO);
            LinearLayout.LayoutParams lp = StreamStyle.match();
            lp.topMargin = st.cq(0.8f);
            card.addView(t, lp);
        } else {
            for (String[] row : StreamStats.rows(last)) {
                card.addView(row(row[0], row[1], st.text));
            }
            if (hostGpu != null) {
                int color = hostGpu >= HOST_HOT_CELSIUS ? st.warn : st.text;
                card.addView(row("host", "GPU " + Math.round(hostGpu) + " °C", color));
            }
            card.addView(new Spark(getContext(), history, st), sparkParams());
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.min(st.cq(25f), st.screenWidth() * 6 / 10), -2);
        addView(card, lp);
    }

    private LinearLayout.LayoutParams sparkParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, st.cq(2.6f));
        lp.topMargin = st.cq(0.7f);
        return lp;
    }

    private View row(String label, String value, int valueColor) {
        LinearLayout r = new LinearLayout(getContext());
        r.setPadding(0, st.cq(0.38f), 0, st.cq(0.38f));
        TextView l = st.text(label, 1.35f, st.muted, KynthosUi.Weight.MONO);
        TextView v = st.text(value, 1.35f, valueColor, KynthosUi.Weight.MONO);
        v.setGravity(Gravity.END);
        r.addView(l, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        return r;
    }

    /** Bars of the recent history, scaled to its own peak. */
    private static final class Spark extends View {
        private final List<Float> values;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        Spark(Context c, List<Float> values, StreamStyle st) {
            super(c);
            this.values = values;
            paint.setColor(st.accent);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (values.isEmpty()) return;
            float peak = 1f;
            for (float v : values) peak = Math.max(peak, v);
            float gap = getWidth() * 0.01f;
            float w = (getWidth() - gap * (HISTORY - 1)) / HISTORY;
            int offset = HISTORY - values.size();
            for (int i = 0; i < values.size(); i++) {
                float h = Math.max(getHeight() * 0.08f, getHeight() * values.get(i) / peak);
                float x = (offset + i) * (w + gap);
                rect.set(x, getHeight() - h, x + w, getHeight());
                paint.setAlpha(120 + (int) (135f * (i + 1) / values.size()));
                canvas.drawRoundRect(rect, w / 4, w / 4, paint);
            }
        }
    }
}
