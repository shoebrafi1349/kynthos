package app.kynthos.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Step;
import app.kynthos.home.StreamQualityText.KynthosNote;

import java.util.List;

/**
 * The TV's Custom screen (round-27-stream-quality-everywhere.html, section 3), drawn into the panel's
 * column: resolution, frame rate (30, 45, 60) and a top bitrate set with the remote's left and right keys
 * (a tap on the minus or plus works too), a summary line, the link check and the detail-per-frame hint.
 * Every change is saved at once as the TV's Custom step; Apply now rejoins the same game with one
 * Reconnect (the host reads the bitrate only at stream start). What each choice means is decided in
 * {@link StreamCustom}, {@link StreamQualityText} and {@link StreamDetail}. The phone never uses this class.
 */
final class StreamTvCustom {
    private static final float BAR_HEIGHT_CQ = 0.6f;

    private StreamTvCustom() {}

    /** "1080p · 45 fps · 11 Mb/s": the line under the three controls. */
    static String summary(Step s) {
        return s.sizeLabel() + " · " + s.fps + " fps · " + StreamQualityText.mbps(s.kbps) + " Mb/s";
    }

    static void build(StreamPanel panel, StreamStyle st, StreamHost host, LinearLayout column, Runnable apply) {
        Context c = host.activity();
        Network tv = Network.TV;
        Step step = StreamCustom.initial(StreamChoice.custom(c, tv), StreamChoice.cap(c, tv));
        int downlink = StreamChoice.downlinkKbps(c);
        panel.buildSubHeader("Custom", "‹ Quality");

        String link = StreamQualityText.tvLinkLine(downlink);
        if (link != null) column.addView(muted(st, link, 1.25f), below(st, 0f));

        column.addView(label(st, "Resolution"), below(st, 1.0f));
        StreamFlow sizes = new StreamFlow(c, st.cq(0.55f));
        List<StreamCustom.Size> offered = StreamCustom.tvSizes();
        for (int i = 0; i < offered.size(); i++) {
            StreamCustom.Size size = offered.get(i);
            sizes.addView(chip(st, size.label(), size.matches(step), "tvc-size-" + i,
                    () -> change(panel, c, tv, StreamCustom.withSize(step, size))));
        }
        column.addView(sizes, below(st, 0.6f));

        column.addView(label(st, "Frame rate"), below(st, 1.0f));
        StreamFlow rates = new StreamFlow(c, st.cq(0.55f));
        for (int fps : StreamCustom.fpsChoices(step.height)) {
            rates.addView(chip(st, String.valueOf(fps), fps == step.fps, "tvc-fps-" + fps,
                    () -> change(panel, c, tv, StreamCustom.withFps(step, fps))));
        }
        column.addView(rates, below(st, 0.6f));

        column.addView(bitrateRow(panel, st, c, tv, step), below(st, 1.0f));

        TextView sum = st.text(summary(step), 1.7f, st.text, KynthosUi.Weight.MEDIUM);
        column.addView(sum, below(st, 1.0f));
        KynthosNote note = StreamQualityText.fit(step, downlink);
        int noteColor = note.fit == StreamQualityText.Fit.FITS ? st.ok
                : note.fit == StreamQualityText.Fit.TIGHT ? st.warn : st.muted;
        column.addView(infoLine(st, note.word(), noteColor, note.text), below(st, 0.8f));
        StreamDetail.Level level = StreamDetail.level(step);
        int levelColor = level == StreamDetail.Level.GOOD ? st.ok : level == StreamDetail.Level.OK ? st.warn : st.danger;
        column.addView(infoLine(st, level.word, levelColor, StreamDetail.tvLine(step)), below(st, 0.6f));

        column.addView(muted(st, "Rejoins the same game, about 4 seconds.", 1.2f), below(st, 1.0f));
        LinearLayout buttons = new LinearLayout(c);
        int gap = st.cq(0.35f);
        buttons.addView(button(st, "Apply now", true, "tvc-apply", () -> {
            StreamChoice.saveCustom(c, tv, step); // a person who changed nothing still gets Custom
            apply.run();
        }), st.weight(gap));
        buttons.addView(button(st, "Save for later", false, "tvc-later", () -> {
            StreamChoice.saveCustom(c, tv, step);
            panel.back();
        }), st.weight(gap));
        column.addView(buttons, below(st, 0.8f));
    }

    private static void change(StreamPanel panel, Context c, Network tv, Step next) {
        StreamChoice.saveCustom(c, tv, next);
        panel.render();
    }

    /**
     * The top bitrate: a bar and a value. The row is one focus stop; the remote's left and right keys step the
     * value (StreamCustom.nudgeKbps), and the minus and plus beside it do the same for a finger.
     */
    private static View bitrateRow(StreamPanel panel, StreamStyle st, Context c, Network tv, Step step) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(st.cq(1f), st.cq(0.8f), st.cq(1f), st.cq(0.8f));

        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(st.text("Top bitrate", 1.5f, st.text, KynthosUi.Weight.REGULAR), new LinearLayout.LayoutParams(0, -2, 1f));
        top.addView(stepper(st, "−", () -> change(panel, c, tv, StreamCustom.withKbps(step, StreamCustom.nudgeKbps(step.kbps, -1)))),
                StreamStyle.wrap());
        TextView value = st.text(StreamQualityText.mbps(step.kbps) + " Mb/s", 1.4f, st.shine, KynthosUi.Weight.MEDIUM);
        value.setGravity(Gravity.CENTER);
        value.setMinWidth(st.cq(9f));
        top.addView(value, StreamStyle.wrap());
        top.addView(stepper(st, "+", () -> change(panel, c, tv, StreamCustom.withKbps(step, StreamCustom.nudgeKbps(step.kbps, 1)))),
                StreamStyle.wrap());
        row.addView(top, StreamStyle.match());

        int at = StreamCustom.kbpsToProgress(step.kbps);
        int max = StreamCustom.sliderMax();
        LinearLayout bar = new LinearLayout(c);
        bar.addView(fill(st, st.accent), new LinearLayout.LayoutParams(0, st.cq(BAR_HEIGHT_CQ), Math.max(1, at)));
        bar.addView(fill(st, st.border), new LinearLayout.LayoutParams(0, st.cq(BAR_HEIGHT_CQ), Math.max(1, max - at)));
        LinearLayout.LayoutParams bp = StreamStyle.match();
        bp.topMargin = st.cq(0.9f);
        row.addView(bar, bp);

        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, null);
        row.setContentDescription("tvc-kbps");
        row.setOnKeyListener((v, keyCode, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            int direction = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
            change(panel, c, tv, StreamCustom.withKbps(step, StreamCustom.nudgeKbps(step.kbps, direction)));
            return true;
        });
        return row;
    }

    private static View fill(StreamStyle st, int color) {
        View v = new View(st.a);
        v.setBackground(st.round(color, 0, 1f));
        return v;
    }

    /** A minus or plus for a finger; not a focus stop, the row's own keys do the same. */
    private static TextView stepper(StreamStyle st, String sign, Runnable click) {
        TextView t = st.text(sign, 1.8f, st.text, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(st.cq(1.2f), st.cq(0.2f), st.cq(1.2f), st.cq(0.2f));
        t.setClickable(true);
        t.setOnClickListener(v -> click.run());
        return t;
    }

    private static TextView chip(StreamStyle st, String label, boolean on, String key, Runnable pick) {
        TextView t = st.chip(label, on);
        GradientDrawable bg = st.round(on ? st.accentDim : st.surface2, on ? StreamStyle.withAlpha(st.accent, 90) : st.border, 3f);
        st.button(t, bg, 3f, pick);
        t.setContentDescription(key);
        return t;
    }

    private static View button(StreamStyle st, String text, boolean primary, String key, Runnable click) {
        TextView t = st.text(text, 1.4f, primary ? st.shine : st.text, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, st.cq(1.0f), 0, st.cq(1.0f));
        st.button(t, st.round(primary ? st.accentDim : st.surface2, primary ? StreamStyle.withAlpha(st.accent, 120) : st.border, 1.2f), 1.2f, click);
        t.setContentDescription(key);
        return t;
    }

    /** A status word in a ring, then a sentence, as the mock-up's two lines under the summary. */
    private static View infoLine(StreamStyle st, String word, int color, String text) {
        LinearLayout line = new LinearLayout(st.a);
        TextView w = st.text(word, 1.2f, color, KynthosUi.Weight.MEDIUM);
        w.setGravity(Gravity.CENTER);
        w.setPadding(st.cq(0.9f), st.cq(0.25f), st.cq(0.9f), st.cq(0.25f));
        w.setBackground(st.round(StreamStyle.withAlpha(color, 24), StreamStyle.withAlpha(color, 120), 3f));
        line.addView(w, StreamStyle.wrap());
        TextView t = muted(st, text, 1.2f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.setMarginStart(st.cq(1f));
        line.addView(t, tp);
        return line;
    }

    private static TextView label(StreamStyle st, String text) {
        return st.text(text, 1.5f, st.text, KynthosUi.Weight.SEMIBOLD);
    }

    private static TextView muted(StreamStyle st, String text, float size) {
        TextView t = st.text(text, size, st.muted, KynthosUi.Weight.REGULAR);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private static LinearLayout.LayoutParams below(StreamStyle st, float cq) {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(cq);
        return p;
    }
}
