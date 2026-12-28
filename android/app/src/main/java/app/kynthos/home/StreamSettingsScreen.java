package app.kynthos.home;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;

import java.util.Locale;

/**
 * Round 89 option C: the Stream settings screen inside the phone's stream panel (More, then Stream settings). The
 * stream keeps running. Quality, Remember per network, Remember per game and Battery saver are saved at once through
 * the same choice store the Stream quality settings page uses ({@link StreamChoice}), so the next start follows
 * them. A changed quality is only used from the next start: the note offers Reconnect now or Later. "All settings"
 * ends the stream, so it asks first.
 */
final class StreamSettingsScreen {
    private final StreamPanel panel;
    private final StreamStyle st;
    private final StreamHost host;
    private final StreamPanel.Actions actions;
    /** Later was pressed for the current choice; picking another quality brings the note back. */
    private boolean later;

    StreamSettingsScreen(StreamPanel panel, StreamStyle st, StreamHost host, StreamPanel.Actions actions) {
        this.panel = panel;
        this.st = st;
        this.host = host;
        this.actions = actions;
    }

    private Context ctx() {
        return host.activity();
    }

    void build(LinearLayout column) {
        panel.buildSubHeader("Stream settings", "‹ More");
        Preset chosen = chosen();
        column.addView(st.text("Quality", 1.25f, st.text, KynthosUi.Weight.SEMIBOLD), StreamStyle.wrap());
        column.addView(qualityControl(chosen), top(0.5f));
        TextView values = st.text(StreamSettingsLogic.valuesLine(chosen, StreamResolver.startStepFor(ctx(), chosen)),
                1.1f, st.muted, KynthosUi.Weight.REGULAR);
        values.setContentDescription("values-line");
        column.addView(values, top(0.5f));

        column.addView(switchRow("Remember per network", "home, away and mobile keep their own",
                StreamChoice.rememberPerNetwork(ctx()), "row-NETWORK", on -> {
                    StreamChoice.setRememberPerNetwork(ctx(), on);
                    panel.render();
                }), top(0.9f));
        column.addView(switchRow("Remember per game", "this game keeps its own quality",
                StreamChoice.rememberPerGame(ctx()), "row-GAME", on -> {
                    StreamChoice.setRememberPerGame(ctx(), on);
                    panel.render();
                }), top(0.45f));
        column.addView(switchRow("Battery saver", StreamSettingsLogic.batteryLine(StreamChoice.batterySaverThreshold(ctx())),
                StreamChoice.batterySaverEnabled(ctx()), "row-BATTERY", on -> {
                    StreamChoice.setBatterySaverEnabled(ctx(), on);
                    panel.render();
                }), top(0.45f));
        column.addView(linkRow("Connection details", null, "row-DETAILS", () -> panel.go(StreamPanel.Screen.DETAILS)), top(0.45f));
        if (StreamSettingsLogic.pendingShown(actions.startedPreset(), chosen, later)) {
            column.addView(pendingBox(chosen), top(0.9f));
        }
        column.addView(linkRow("All settings", "leaves the stream", "row-ALL", this::askLeave), top(0.45f));
    }

    // ------------------------------------------------------------------ quality

    /** What the next start will use: the same answer the stream's own start works out (per game, per network, global). */
    private Preset chosen() {
        return StreamResolver.resolve(ctx(), host.gameKey()).preset;
    }

    private View qualityControl(Preset chosen) {
        LinearLayout seg = new LinearLayout(ctx());
        seg.setBackground(st.round(st.surface2, st.border, 3f));
        int pad = st.cq(0.3f);
        seg.setPadding(pad, pad, pad, pad);
        int selected = StreamSettingsLogic.indexOf(chosen);
        for (int i = 0; i < StreamSettingsLogic.ORDER.length; i++) {
            Preset p = StreamSettingsLogic.ORDER[i];
            boolean on = i == selected;
            TextView t = st.chip(StreamSettingsLogic.LABELS[i], on);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, st.cq(1.05f));
            t.setSingleLine(true);
            t.setPadding(st.cq(0.2f), st.cq(0.55f), st.cq(0.2f), st.cq(0.55f));
            GradientDrawable bg = st.round(on ? st.accentDim : 0, on ? StreamStyle.withAlpha(st.accent, 90) : 0, 3f);
            st.button(t, bg, 3f, () -> pick(p));
            t.setContentDescription("quality-" + p.name());
            seg.addView(t, new LinearLayout.LayoutParams(0, -2, StreamSettingsLogic.weight(i)));
        }
        return seg;
    }

    /** Saves a choice at once where the stream's own start reads it; the running stream keeps its picture. */
    private void pick(Preset p) {
        Context c = ctx();
        String q = p.name().toLowerCase(Locale.US);
        if (StreamChoice.rememberPerNetwork(c)) StreamChoice.setQualityForNetwork(c, StreamChoice.qualityNetKey(c), q);
        else StreamChoice.setQualityGlobal(c, q);
        // A game with its own quality would win over this choice at the next start, so it follows the pick.
        String game = host.gameKey();
        if (StreamChoice.rememberPerGame(c) && !"net".equals(StreamChoice.qualityForGame(c, game))) {
            StreamChoice.setQualityForGame(c, game, q);
        }
        later = false;
        panel.render();
    }

    private View pendingBox(Preset chosen) {
        LinearLayout box = new LinearLayout(ctx());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(st.cq(1f), st.cq(0.9f), st.cq(1f), st.cq(0.9f));
        box.setBackground(st.round(st.accentDim, StreamStyle.withAlpha(st.accent, 90), 1.1f));
        TextView note = st.text(StreamSettingsLogic.pendingNote(chosen), 1.25f, st.text, KynthosUi.Weight.REGULAR);
        note.setContentDescription("pending-note");
        box.addView(note, StreamStyle.wrap());
        LinearLayout buttons = new LinearLayout(ctx());
        buttons.addView(button("Reconnect now", true, () -> {
            actions.close();
            actions.reconnect();
        }), st.weight(0));
        LinearLayout.LayoutParams lp = StreamStyle.wrap();
        lp.setMarginStart(st.cq(0.6f));
        buttons.addView(button("Later", false, () -> {
            later = true;
            panel.render();
        }), lp);
        box.addView(buttons, top(0.8f));
        return box;
    }

    // ------------------------------------------------------------------ leaving

    private void askLeave() {
        KynthosBlocks.confirm(host.activity(), StreamSettingsLogic.LEAVE_TITLE,
                StreamSettingsLogic.leaveMessage(host.gameName()),
                StreamSettingsLogic.KEEP, StreamSettingsLogic.OPEN_SETTINGS, this::leaveForSettings).show();
    }

    /** Opens the settings page, then ends the stream (never quits the game, which keeps running on the PC). */
    private void leaveForSettings() {
        StreamQualityActivity.open(host.activity());
        host.disconnect();
    }

    // ------------------------------------------------------------------ pieces

    private View switchRow(String label, String small, boolean on, String key, OnSwitch change) {
        LinearLayout left = new LinearLayout(ctx());
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(st.text(label, 1.3f, st.text, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        left.addView(st.text(small, 1f, st.muted, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        LinearLayout row = baseRow(left, st.toggle(on));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> change.changed(!on));
        row.setContentDescription(key);
        return row;
    }

    private View linkRow(String label, String small, String key, Runnable click) {
        LinearLayout left = new LinearLayout(ctx());
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(st.text(label, 1.3f, st.text, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        if (small != null) left.addView(st.text(small, 1f, st.muted, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        LinearLayout row = baseRow(left, st.text("›", 1.3f, st.muted, KynthosUi.Weight.REGULAR));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, click);
        row.setContentDescription(key);
        return row;
    }

    private LinearLayout baseRow(View left, View right) {
        LinearLayout row = new LinearLayout(ctx());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(st.cq(1f), st.cq(0.7f), st.cq(1f), st.cq(0.7f));
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(right, StreamStyle.wrap());
        return row;
    }

    private TextView button(String label, boolean primary, Runnable click) {
        TextView t = st.text(label, 1.25f, primary ? st.shine : st.text, KynthosUi.Weight.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(st.cq(1.2f), st.cq(0.7f), st.cq(1.2f), st.cq(0.7f));
        st.button(t, primary ? st.round(st.accentDim, StreamStyle.withAlpha(st.accent, 110), 1.1f)
                : st.round(st.surface2, st.border, 1.1f), 1.1f, click);
        t.setContentDescription(label);
        return t;
    }

    private LinearLayout.LayoutParams top(float cq) {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(cq);
        return p;
    }

    private interface OnSwitch {
        void changed(boolean on);
    }
}
