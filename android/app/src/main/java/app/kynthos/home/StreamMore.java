package app.kynthos.home;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * The More screen (round-9-stream-tools.html, frame 3b): today's Advanced menu and Send special
 * keys merged onto one screen. Switches and values first, the controller's own options, then every
 * special key as a one-tap chip, including the person's imported shortcuts.
 */
final class StreamMore {
    private final StreamHost host;
    private final StreamStyle st;
    private final StreamPanel.Actions actions;
    private final StreamPanel panel;

    StreamMore(StreamHost host, StreamStyle st, StreamPanel.Actions actions, StreamPanel panel) {
        this.host = host;
        this.st = st;
        this.actions = actions;
        this.panel = panel;
    }

    void build(LinearLayout column, List<StreamHost.Option> deviceOptions) {
        panel.buildSubHeader("More");
        if (!st.tv) {
            // Round 80: the tools the five-icon dock leaves out (PC keyboard, clipboard, server commands, ...).
            LinearLayout.LayoutParams gp = StreamStyle.match();
            gp.topMargin = st.cq(0.8f);
            column.addView(panel.toolsGrid(), gp);
        }
        PanelItems.Capabilities caps = new PanelItems.Capabilities(host.canRotate(), host.hasTouchscreen(),
                host.canChangeMouseMode(), host.canToggleTouchGamepad(), StreamFps.isOffered(host.activity()));
        for (PanelItems.MoreRow r : PanelItems.moreRows(caps)) {
            addRow(column, r);
            if (r == PanelItems.MoreRow.HOLD_SELECT && StreamPrefs.holdSelect(host.activity())) {
                column.addView(valueRow("Hold time", seconds(StreamPrefs.holdMs(host.activity())), "hold-ms", this::cycleHold), rowParams());
            }
        }
        if (!st.tv) column.addView(streamSettingsRow(), rowParams());
        if (deviceOptions != null && !deviceOptions.isEmpty()) {
            column.addView(eyebrow("Controller options"), eyebrowParams());
            for (int i = 0; i < deviceOptions.size(); i++) {
                StreamHost.Option o = deviceOptions.get(i);
                column.addView(valueRow(o.label, "›", "device-" + i, () -> {
                    actions.close();
                    o.run.run();
                }), rowParams());
            }
        }
        buildKeys(column);
    }

    private void addRow(LinearLayout column, PanelItems.MoreRow r) {
        View row;
        switch (r) {
            case MOUSE_MODE:
                String badge = MouseModeLogic.badge(host.mouseMode());
                row = valueRow(r.label, host.mouseModeName() + " (" + badge + ") ›", "row-" + r.name(), () -> {
                    actions.close();
                    host.selectMouseMode();
                });
                break;
            case TOUCH_SENSITIVITY:
                row = switchRow(r, host.touchSensitivityOn(), on -> {
                    host.toggleTouchSensitivity();
                    panel.render();
                });
                break;
            case TOUCH_GAMEPAD:
                row = gameSwitchRow(r, TouchElement.Layer.GAMEPAD);
                break;
            case ON_SCREEN_KEYS:
                row = gameSwitchRow(r, TouchElement.Layer.KEYS);
                break;
            case GAMEPAD_SETTINGS:
                row = valueRow(r.label, "›", "row-" + r.name(), () -> panel.go(StreamPanel.Screen.PAD_SETTINGS));
                break;
            case KEYS_SETTINGS:
                row = valueRow(r.label, "›", "row-" + r.name(), () -> panel.go(StreamPanel.Screen.KEYS_SETTINGS));
                break;
            case FLOATING_BUTTON:
                row = valueRow(r.label, "Toggle ›", "row-" + r.name(), () -> {
                    actions.close();
                    host.toggleFloatingButton();
                });
                break;
            case TEXT_OVERLAY:
                row = switchRow(r, host.textOverlayOn(), on -> {
                    host.toggleTextOverlay();
                    panel.render();
                });
                break;
            case PILL_DETAIL:
                row = switchRow(r, actions.pillExpanded(), on -> {
                    actions.setPillExpanded(on);
                    panel.render();
                });
                break;
            case FRAME_RATE:
                addFrameRate(column);
                return;
            case AUTO_QUALITY:
                row = switchRow(r, StreamQuality.isAuto(host.activity()), on -> {
                    StreamQuality.setAuto(host.activity(), on);
                    panel.render();
                });
                break;
            default:
                row = switchRow(r, StreamPrefs.holdSelect(host.activity()), on -> {
                    StreamPrefs.setHoldSelect(host.activity(), on);
                    panel.render();
                });
                break;
        }
        column.addView(row, rowParams());
    }

    /** The home frame rate: the usual rate or 120 fps, with a hint that the PC must offer 120 Hz. */
    private void addFrameRate(LinearLayout column) {
        boolean high = StreamFps.saved(host.activity()) == StreamFps.HIGH_FPS;
        column.addView(valueRow(PanelItems.MoreRow.FRAME_RATE.label, high ? "120 fps ›" : "Usual ›",
                "row-FRAME_RATE", () -> {
                    StreamFps.save(host.activity(), high ? 0 : StreamFps.HIGH_FPS);
                    panel.render();
                }), rowParams());
        TextView hint = st.text("120 fps needs the PC to offer a 120 Hz mode (its virtual display). "
                + "Applies from the next stream.", 1f, st.muted, KynthosUi.Weight.REGULAR);
        hint.setPadding(st.cq(1f), st.cq(0.3f), st.cq(1f), 0);
        column.addView(hint, StreamStyle.match());
    }

    private void buildKeys(LinearLayout column) {
        column.addView(eyebrow("Send keys, tap to send once"), eyebrowParams());
        StreamFlow flow = new StreamFlow(host.activity(), st.cq(0.55f));
        if (host.defaultKeysEnabled()) {
            for (StreamKeys.Combo c : StreamKeys.defaultCombos()) flow.addView(keyChip(c, false));
        }
        for (StreamKeys.Combo c : host.importedCombos()) flow.addView(keyChip(c, true));
        LinearLayout.LayoutParams fp = StreamStyle.match();
        fp.topMargin = st.cq(0.6f);
        column.addView(flow, fp);
    }

    private View keyChip(StreamKeys.Combo combo, boolean mine) {
        TextView t = st.text(combo.label, 1.1f, mine ? st.shine : st.text, KynthosUi.Weight.MONO);
        t.setPadding(st.cq(0.8f), st.cq(0.45f), st.cq(0.8f), st.cq(0.45f));
        GradientDrawable bg = st.round(st.surface2, mine ? StreamStyle.withAlpha(st.accent, 100) : st.border, 0.7f);
        st.button(t, bg, 0.7f, () -> {
            actions.close();
            host.sendKeys(combo.keys);
        });
        t.setContentDescription("key-" + combo.label);
        return t;
    }

    // ------------------------------------------------------------------ rows

    private interface OnSwitch {
        void changed(boolean on);
    }

    private View switchRow(PanelItems.MoreRow r, boolean on, OnSwitch onChange) {
        LinearLayout row = baseRow(r.label, st.toggle(on));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> onChange.changed(!on));
        row.setContentDescription("row-" + r.name());
        return row;
    }

    /** A per-game switch for a touch layer, tagged "this game" as in the mock-up. */
    private View gameSwitchRow(PanelItems.MoreRow r, TouchElement.Layer layer) {
        boolean on = actions.touchLayerOn(layer);
        TextView chip = st.text("this game", 0.95f, st.shine, KynthosUi.Weight.REGULAR);
        chip.setPadding(st.cq(0.7f), st.cq(0.15f), st.cq(0.7f), st.cq(0.15f));
        chip.setBackground(st.round(st.accentDim, StreamStyle.withAlpha(st.accent, 90), 3f));
        LinearLayout label = new LinearLayout(host.activity());
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.addView(st.text(r.label, 1.3f, st.text, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        LinearLayout.LayoutParams cp = StreamStyle.wrap();
        cp.leftMargin = st.cq(0.6f);
        label.addView(chip, cp);
        LinearLayout row = baseRow(label, st.toggle(on));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> {
            actions.setTouchLayerOn(layer, !on);
            panel.render();
        });
        row.setContentDescription("row-" + r.name());
        return row;
    }

    private View valueRow(String label, String value, String key, Runnable click) {
        LinearLayout row = baseRow(label, st.text(value, 1.3f, st.muted, KynthosUi.Weight.REGULAR));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, click);
        row.setContentDescription(key);
        return row;
    }

    /** Round 89: "Stream settings, quality, network, battery" opens the Stream settings screen inside the panel. */
    private View streamSettingsRow() {
        LinearLayout left = new LinearLayout(host.activity());
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(st.text("Stream settings", 1.3f, st.text, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        left.addView(st.text("quality, network, battery", 1f, st.muted, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        LinearLayout row = baseRow(left, st.text("›", 1.3f, st.muted, KynthosUi.Weight.REGULAR));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> panel.go(StreamPanel.Screen.STREAM_SETTINGS));
        row.setContentDescription("row-STREAM_SETTINGS");
        return row;
    }

    private LinearLayout baseRow(String label, View right) {
        return baseRow(st.text(label, 1.3f, st.text, KynthosUi.Weight.REGULAR), right);
    }

    private LinearLayout baseRow(View left, View right) {
        LinearLayout row = new LinearLayout(host.activity());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(st.cq(1f), st.cq(0.7f), st.cq(1f), st.cq(0.7f));
        row.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        // A switch brings its own size; wrapped, it shrinks to its knob and on and off look the same.
        row.addView(right, right.getLayoutParams() != null ? right.getLayoutParams() : StreamStyle.wrap());
        return row;
    }

    private TextView eyebrow(String s) {
        TextView t = st.text(s, 1.05f, st.muted, KynthosUi.Weight.MEDIUM);
        return t;
    }

    private LinearLayout.LayoutParams eyebrowParams() {
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.topMargin = st.cq(1.3f);
        return p;
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(0.45f);
        return p;
    }

    private static String seconds(int ms) {
        return (ms / 1000f) + " s ›";
    }

    private void cycleHold() {
        int[] choices = StreamPrefs.HOLD_CHOICES_MS;
        int cur = StreamPrefs.holdMs(host.activity());
        int next = choices[0];
        for (int i = 0; i < choices.length; i++) {
            if (choices[i] == cur) next = choices[(i + 1) % choices.length];
        }
        StreamPrefs.setHoldMs(host.activity(), next);
        panel.render();
    }
}
