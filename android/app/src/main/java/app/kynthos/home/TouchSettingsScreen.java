package app.kynthos.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The look and behaviour of one touch layer, inside the stream's panel (round 131, P89 and P104). */
final class TouchSettingsScreen {
    private interface Change {
        TouchSettings to(TouchSettings now);
    }

    private final StreamPanel panel;
    private final StreamStyle st;
    private final StreamPanel.Actions actions;
    private final TouchTools touch;
    private final TouchElement.Layer layer;

    TouchSettingsScreen(StreamPanel panel, StreamStyle st, StreamPanel.Actions actions, TouchTools touch, TouchElement.Layer layer) {
        this.panel = panel;
        this.st = st;
        this.actions = actions;
        this.touch = touch;
        this.layer = layer;
    }

    void build(Context c, LinearLayout column) {
        boolean keys = layer == TouchElement.Layer.KEYS;
        TouchSettings s = touch.settings();
        TouchSettings.Style style = s.style(layer);
        panel.buildSubHeader(keys ? "My keys" : "Touch gamepad", "‹ More");
        column.addView(toggle(c, keys ? "Show my keys" : "Show the gamepad", null, s.isOn(layer), on -> touch.setOn(layer, on)), top(0));

        column.addView(words(c, "Look"), top(12));
        StreamFlow skins = new StreamFlow(c, KynthosUi.dp(c, 6));
        for (TouchSkin skin : TouchSkin.values()) {
            skins.addView(TouchKeyPicker.button(c, st, skin.label, skin == style.skin, () -> change(v -> v.withStyle(layer, v.style(layer).withSkin(skin)))));
        }
        column.addView(skins, top(6));
        slider(c, column, "Opacity", TouchSettings.MIN_OPACITY, TouchSettings.MAX_OPACITY, style.opacity,
                v -> touch.change(touch.settings().withStyle(layer, touch.settings().style(layer).withOpacity(v))));
        slider(c, column, "Size", TouchSettings.MIN_SCALE, TouchSettings.MAX_SCALE, style.scale,
                v -> touch.change(touch.settings().withStyle(layer, touch.settings().style(layer).withScale(v))));

        column.addView(toggle(c, "Hide with controller", keys ? "Off, so a key is there while you play with a controller"
                : "Only the gamepad. Your keys stay on the screen", s.hidesWithController(layer),
                on -> change(v -> v.withHideWithController(layer, on))), top(10));
        column.addView(toggle(c, "Hide with keyboard and mouse", null, s.hidesWithKeyboardMouse(layer),
                on -> change(v -> v.withHideWithKeyboardMouse(layer, on))), top(6));
        column.addView(toggle(c, "Vibrate", null, s.vibrates(layer), on -> change(v -> v.withVibrate(layer, on))), top(6));
        if (!keys) {
            column.addView(toggle(c, "Stick click", "Tap a stick twice and hold for L3 or R3", s.stickClick,
                    on -> change(v -> v.withStickClick(on))), top(6));
        } else {
            boolean every = TouchStore.keysEverywhere(c);
            column.addView(words(c, "Keep my keys for"), top(12));
            LinearLayout pick = new LinearLayout(c);
            pick.addView(TouchKeyPicker.button(c, st, "This game", !every, () -> everywhere(false)), StreamStyle.wrap());
            LinearLayout.LayoutParams p = StreamStyle.wrap();
            p.setMarginStart(KynthosUi.dp(c, 8));
            pick.addView(TouchKeyPicker.button(c, st, "Every game", every, () -> everywhere(true)), p);
            column.addView(pick, top(6));
        }
        TextView edit = TouchKeyPicker.button(c, st, keys ? "Edit my keys" : "Edit the layout", true, () -> {
            touch.setOn(layer, true);
            actions.close();
            actions.editTouchLayout(layer);
        });
        column.addView(edit, top(14));
    }

    private void change(Change c) {
        touch.change(c.to(touch.settings()));
        panel.render();
    }

    private void everywhere(boolean on) {
        touch.keepKeysEverywhere(on);
        panel.render();
    }

    private interface OnSwitch {
        void changed(boolean on);
    }

    private View toggle(Context c, String label, String note, boolean on, OnSwitch change) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(KynthosUi.dp(c, 48));
        row.setPadding(KynthosUi.dp(c, 12), KynthosUi.dp(c, 6), KynthosUi.dp(c, 12), KynthosUi.dp(c, 6));
        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(KynthosUi.text(c, label, 14, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 2));
        if (note != null) text.addView(KynthosUi.text(c, note, 11, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 2));
        row.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(st.toggle(on));
        st.button(row, st.round(st.surface2, st.border, 1.1f), 1.1f, () -> {
            change.changed(!on);
            panel.render();
        });
        row.setContentDescription(label);
        return row;
    }

    private void slider(Context c, LinearLayout column, String label, int min, int max, int value, TouchSlider.Listener change) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(words(c, label), new LinearLayout.LayoutParams(KynthosUi.dp(c, 64), -2));
        TextView number = KynthosUi.text(c, value + "%", 12, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        number.setGravity(Gravity.END);
        TouchSlider s = new TouchSlider(c, st, min, max, value, v -> {
            number.setText(v + "%");
            change.onChange(v);
        });
        s.setContentDescription(label);
        row.addView(s, new LinearLayout.LayoutParams(0, KynthosUi.dp(c, 44), 1f));
        row.addView(number, new LinearLayout.LayoutParams(KynthosUi.dp(c, 44), -2));
        column.addView(row, top(6));
    }

    private static TextView words(Context c, String s) {
        return KynthosUi.text(c, s, 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1);
    }

    private LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = KynthosUi.dp(st.a, dp);
        return p;
    }
}
