package app.kynthos.home;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Step;

import java.util.List;

/**
 * The quality part of the phone's quick panel (round-15-stream-plan-l3r3.html, section 3): the
 * ladder of real steps in place of the old bitrate slider, "Adjust automatically" and "Lock this
 * step". Dimmed steps are better than the person's cap or more than the link carries. A tap on a
 * step saves it as the lock for this network; it is used from the next start, so the panel offers
 * the same Reconnect button the old slider did. What each row means is decided in StreamLadder.
 */
final class StreamPanelQuality {
    private static final float DIMMED_ALPHA = 0.38f;

    private StreamPanelQuality() {}

    static void build(StreamPanel panel, StreamStyle st, StreamHost host, StreamPanel.Actions actions,
                      LinearLayout column) {
        android.content.Context c = host.activity();
        Network network = StreamChoice.network(c);
        int downlink = StreamChoice.downlinkKbps(c);
        Step cap = StreamProfile.cap(c);
        Step running = StreamQuality.runningStep();
        Step sent = StreamQuality.sentStep();
        Step locked = StreamChoice.locked(c, network);
        boolean pending = StreamQualityText.isPending(StreamProfile.startStep(c), running);

        column.addView(header(st, actions, pending), topMargin(st, 1f));
        TextView sub = st.text(StreamQualityText.networkName(network, Hotspot.onPcHotspot(host.activity())) + " · " + StreamQualityText.downlinkText(downlink),
                1.1f, st.muted, KynthosUi.Weight.REGULAR);
        column.addView(sub, topMargin(st, 0.4f));

        if (actions.canFixStream()) {
            TextView fixBtn = st.text("Fix my stream", 1.25f, st.shine, KynthosUi.Weight.SEMIBOLD);
            fixBtn.setGravity(Gravity.CENTER);
            fixBtn.setPadding(st.cq(1.2f), st.cq(0.7f), st.cq(1.2f), st.cq(0.7f));
            st.button(fixBtn, st.round(st.accentDim, StreamStyle.withAlpha(st.accent, 110), 1.1f), 1.1f, actions::fixStream);
            fixBtn.setContentDescription("fix-stream");
            column.addView(fixBtn, topMargin(st, 0.5f));
        }

        LinearLayout ladder = new LinearLayout(c);
        ladder.setOrientation(LinearLayout.VERTICAL);
        List<StreamLadder.Row> rows = StreamLadder.rows(StreamProfile.ladder(c), cap, running, downlink,
                sent == null ? 0 : sent.kbps);
        for (StreamLadder.Row r : rows) {
            ladder.addView(stepRow(st, c, network, cap, r, panel::render), topMargin(st, 0.35f));
        }
        column.addView(ladder, topMargin(st, 0.5f));

        column.addView(autoRow(panel, st, c), topMargin(st, 0.6f));
        column.addView(lockRow(panel, st, c, network, locked, running, cap), topMargin(st, 0.35f));
    }

    private static LinearLayout.LayoutParams topMargin(StreamStyle st, float cq) {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(cq);
        return p;
    }

    private static View header(StreamStyle st, StreamPanel.Actions actions, boolean pending) {
        LinearLayout head = new LinearLayout(st.a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String eyebrow = pending ? "QUALITY STEPS · RECONNECT TO APPLY" : "QUALITY STEPS · USED FROM THE NEXT START";
        TextView e = st.text(eyebrow, 1.05f, st.muted, KynthosUi.Weight.MONO);
        e.setLetterSpacing(0.1f);
        head.addView(e, new LinearLayout.LayoutParams(0, -2, 1f));
        if (pending) {
            TextView re = st.text("Reconnect", 1.15f, st.shine, KynthosUi.Weight.SEMIBOLD);
            re.setGravity(Gravity.CENTER);
            re.setPadding(st.cq(1.1f), st.cq(0.45f), st.cq(1.1f), st.cq(0.45f));
            st.button(re, st.round(st.accentDim, StreamStyle.withAlpha(st.accent, 90), 3f), 3f, () -> {
                actions.close();
                actions.reconnect();
            });
            re.setContentDescription("reconnect");
            head.addView(re, StreamStyle.wrap());
        }
        return head;
    }

    /**
     * One step: a dot (lit for the step in use), its label and bitrate. Dimmed rows are not buttons.
     * {@code onChange} runs after a tap saved the lock (the phone redraws the panel; the TV also notes a pick).
     */
    static View stepRow(StreamStyle st, android.content.Context c, Network network,
                        Step cap, StreamLadder.Row r, Runnable onChange) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(st.cq(1f), st.cq(0.8f), st.cq(1f), st.cq(0.8f));
        row.addView(dot(st, c, r), new LinearLayout.LayoutParams(st.cq(1f), st.cq(1f)));
        TextView label = st.text(r.step.label(), 1.3f, r.isNow ? st.shine : st.text, KynthosUi.Weight.REGULAR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMarginStart(st.cq(1f));
        row.addView(label, lp);
        row.addView(st.text(r.right(), 1.15f, r.isNow ? st.shine : st.muted, KynthosUi.Weight.MONO), StreamStyle.wrap());
        GradientDrawable bg = st.round(r.isNow ? st.accentDim : st.surface2, r.isNow ? StreamStyle.withAlpha(st.accent, 110) : st.border, 1.1f);
        row.setContentDescription("step-" + r.step.serialize());
        if (!r.enabled) {
            row.setBackground(bg);
            row.setAlpha(DIMMED_ALPHA);
            return row;
        }
        st.button(row, bg, 1.1f, () -> {
            if (StreamLadder.isBackToChoice(r.step, cap)) {
                StreamChoice.returnToChoice(c, network);
            } else {
                StreamChoice.setLocked(c, network, StreamLadder.lockFor(r.step, cap));
            }
            onChange.run();
        });
        return row;
    }

    /** Filled for the step in use, a ring for the person's cap, a faint dot for the rest. */
    static View dot(StreamStyle st, android.content.Context c, StreamLadder.Row r) {
        View d = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        if (r.isNow) {
            g.setColor(st.accent);
        } else if (r.isCap) {
            g.setColor(android.graphics.Color.TRANSPARENT);
            g.setStroke(Math.max(1, st.cq(0.15f)), st.shine);
        } else {
            g.setColor(st.border);
        }
        d.setBackground(g);
        return d;
    }

    private static View autoRow(StreamPanel panel, StreamStyle st, android.content.Context c) {
        boolean auto = StreamQuality.isAuto(c);
        View row = switchRow(st, c, "Adjust automatically", auto);
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> {
            StreamQuality.setAuto(c, !auto);
            panel.render();
        });
        row.setContentDescription("auto");
        return row;
    }

    /** "Lock this step": keeps the step in use for every start on this network; a tap releases it. */
    private static View lockRow(StreamPanel panel, StreamStyle st, android.content.Context c, Network network,
                                Step locked, Step running, Step cap) {
        boolean canToggle = StreamLadder.canToggleLock(locked, running, cap);
        View row = switchRow(st, c, "Lock this step", locked != null);
        row.setContentDescription("lock");
        if (!canToggle) {
            // Running at the cap itself: there is nothing leaner to keep, so the row only reports.
            row.setBackground(st.round(st.surface2, st.border, 1.1f));
            row.setAlpha(DIMMED_ALPHA);
            return row;
        }
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> {
            StreamChoice.setLocked(c, network, StreamLadder.toggleLock(locked, running, cap));
            panel.render();
        });
        return row;
    }

    private static LinearLayout switchRow(StreamStyle st, android.content.Context c, String label, boolean on) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(st.cq(1f), st.cq(0.7f), st.cq(1f), st.cq(0.7f));
        row.addView(st.text(label, 1.3f, st.text, KynthosUi.Weight.REGULAR), new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(st.toggle(on)); // keeps the size the switch sets for itself
        return row;
    }
}
