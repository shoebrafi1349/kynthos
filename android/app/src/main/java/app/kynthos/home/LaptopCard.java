package app.kynthos.home;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The Laptop rows of the PC tab (round 57 .row with a .state chip and a switch): "Laptop screen" and "Built-in
 * keyboard", flat on hairlines. The safety rules are in {@link LaptopRules}; the PC checks them again. The rows draw
 * themselves from what the PC says and draw again after every change, so a switch always shows the real state.
 */
final class LaptopCard {
    private final Activity a;
    private final KynthosApi api;
    private final LinearLayout body;

    private LaptopCard(Activity a, KynthosApi api) {
        this.a = a;
        this.api = api;
        this.body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
    }

    static View build(Activity a, KynthosApi api) {
        LaptopCard c = new LaptopCard(a, api);
        c.say("Asking the PC…", false);
        c.refresh();
        return c.body;
    }

    private void refresh() {
        KynthosTasks.runQuiet(a, () -> {
            try {
                return api.laptop();
            } catch (Exception e) {
                return null;
            }
        }, st -> {
            if (st == null) say("needs the PC. These switches work when the PC answers.", false);
            else render(st, null);
        }, () -> say("needs the PC. These switches work when the PC answers.", false));
    }

    private void say(String text, boolean warn) {
        body.removeAllViews();
        TextView t = SubPage.para(a, text);
        if (warn) t.setTextColor(KynthosUi.WARN);
        body.addView(t);
    }

    private void render(KynthosApi.Laptop pc, String note) {
        LaptopRules.State s = new LaptopRules.State(pc.screen_on, pc.keyboard_on, pc.bluetooth_keyboard);
        body.removeAllViews();
        LinearLayout rows = KynthosBlocks.rows(a);
        boolean screenLocked = LaptopRules.screenLocked(s);
        boolean keyboardLocked = LaptopRules.keyboardLocked(s);
        row(rows, "Laptop screen", s.screenOn, screenLocked, screenLocked ? "the keyboard must stay on first" : null,
                now -> onScreen(s, now));
        row(rows, "Built-in keyboard", s.keyboardOn, keyboardLocked,
                keyboardLocked ? "the screen must stay on first" : s.bluetoothKeyboard && s.keyboardOn ? "Bluetooth keyboard found" : null,
                now -> onKeyboard(s, now));
        body.addView(rows, KynthosUi.matchWidth());
        if (pc.setup_needed) {
            body.addView(warn("The keyboard switch needs a one-time setup on the PC: run tools\\laptop-setup.ps1 there."), PcBlocks.top(a, 2));
        }
        if (pc.restart_needed) {
            body.addView(warn("The keyboard change takes effect after the PC restarts."), PcBlocks.top(a, 2));
        }
        if (note != null) body.addView(warn(note), PcBlocks.top(a, 2));
    }

    private TextView warn(String text) {
        TextView t = SubPage.para(a, text);
        t.setTextColor(KynthosUi.WARN);
        return t;
    }

    /** One row: the label, the state chip (on or off, "on, locked" while the other switch must stay on) and the switch. */
    private void row(LinearLayout rows, String label, boolean on, boolean locked, String small, KynthosUi.OnToggle onToggle) {
        LinearLayout right = new LinearLayout(a);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.addView(PcBlocks.state(a, on ? PcBlocks.State.ON : PcBlocks.State.OFF, on ? "on" : "off"), KynthosUi.wrap());
        View toggle = KynthosBlocks.toggle(a, on, onToggle);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(KynthosBlocks.cqw(a, 10), KynthosBlocks.cqw(a, 6));
        tp.setMarginStart(KynthosBlocks.cqw(a, 2));
        right.addView(toggle, tp);
        if (locked) toggle.setAlpha(0.35f);
        KynthosBlocks.row(a, rows, label, small, right);
    }

    private void onScreen(LaptopRules.State s, boolean now) {
        if (!now) {
            String block = LaptopRules.screenOffBlock(s);
            if (block != null) {
                reject(s, block);
                return;
            }
        }
        send(now, null);
    }

    private void onKeyboard(LaptopRules.State s, boolean now) {
        if (now) {
            send(null, true);
            return;
        }
        String block = LaptopRules.keyboardOffBlock(s);
        if (block != null) {
            reject(s, block);
            return;
        }
        com.google.android.material.bottomsheet.BottomSheetDialog d = KynthosBlocks.confirm(a, "Turn the built-in keyboard off?",
                "The laptop keyboard stops working until you turn it back on here. A Bluetooth keyboard is connected, so you can "
                        + "still type. " + LaptopRules.MSG_KEYBOARD_RESTART,
                "Cancel", "Turn off", () -> send(null, false));
        d.setOnDismissListener(x -> refresh());
        d.show();
    }

    /** The switch flipped by itself when tapped; draw it back and say why not. */
    private void reject(LaptopRules.State s, String why) {
        render(new KynthosApi.Laptop() {{
            screen_on = s.screenOn;
            keyboard_on = s.keyboardOn;
            bluetooth_keyboard = s.bluetoothKeyboard;
        }}, why);
    }

    private void send(Boolean screen, Boolean keyboard) {
        KynthosTasks.run(a, () -> {
            try {
                return api.setLaptop(screen, keyboard);
            } catch (Exception e) {
                return null;
            }
        }, st -> {
            if (st == null) {
                refresh();
                KynthosTasks.toast(a, "The PC did not answer. Nothing was changed.");
            } else {
                render(st, st.refused);
            }
        });
    }
}
