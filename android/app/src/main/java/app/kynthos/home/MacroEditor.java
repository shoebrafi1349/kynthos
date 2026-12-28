package app.kynthos.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The macro editor (round-9-stream-tools.html, frame 8: "＋ Macro"): an ordered list of key
 * presses, each with how long the key is held and how long to wait before the next, built with
 * the key chips and the Ctrl, Shift and Alt toggles. One tap on the macro's button plays it all.
 */
final class MacroEditor {
    interface Result {
        void finished(List<KynthosMacro.Step> steps);
    }

    private enum Group { NONE, LETTERS, DIGITS, FUNCTION }

    private static final short[] MODIFIER_KEYS = {162, 160, 164};
    private static final String[] MODIFIER_NAMES = {"Ctrl", "Shift", "Alt"};

    private final Context context;
    private final StreamStyle st;
    private final TouchUi ui;
    private final Result result;
    private final FrameLayout root;
    private final LinearLayout column;

    private List<KynthosMacro.Step> steps;
    private Group group = Group.NONE;
    private final boolean[] modifiers = new boolean[MODIFIER_KEYS.length];
    private boolean closed;

    MacroEditor(Context context, StreamStyle st, List<KynthosMacro.Step> initial, boolean portrait, Result result) {
        this.context = context;
        this.st = st;
        this.ui = new TouchUi(context, st);
        this.steps = new ArrayList<>(initial);
        this.result = result;

        root = new FrameLayout(context);
        root.setBackgroundColor(StreamStyle.withAlpha(st.surface, 170));
        root.setClickable(true);
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackground(st.round(StreamStyle.withAlpha(st.surface, 245), st.glassLine, 1.6f));
        column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(st.cq(1.8f), st.cq(1.6f), st.cq(1.8f), st.cq(1.6f));
        scroll.addView(column, new ScrollView.LayoutParams(-1, -2));
        int width = portrait ? Math.round(st.screenWidth() * 0.94f) : st.cq(54f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, -2, Gravity.CENTER);
        lp.topMargin = st.cq(2f);
        lp.bottomMargin = st.cq(2f);
        root.addView(scroll, lp);
        render();
    }

    View view() {
        return root;
    }

    /** Closes the editor and hands back the steps (Back does the same). */
    void finish() {
        done();
    }

    private void done() {
        if (closed) return;
        closed = true;
        result.finished(steps);
    }

    // ------------------------------------------------------------------ build

    private void render() {
        column.removeAllViews();
        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(st.text("Macro", 1.5f, st.text, KynthosUi.Weight.BOLD), StreamStyle.wrap());
        TextView total = st.text(steps.size() + " steps · " + KynthosMacro.totalMs(steps) + " ms", 1.1f, st.muted, KynthosUi.Weight.MONO);
        LinearLayout.LayoutParams tp = StreamStyle.wrap();
        tp.leftMargin = st.cq(1f);
        head.addView(total, tp);
        head.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));
        head.addView(ui.button("Done", st.accentDeep, st.accent, this::done), StreamStyle.wrap());
        column.addView(head, StreamStyle.match());

        if (steps.isEmpty()) {
            TextView empty = st.text("No steps yet. Pick a key below to add the first one.", 1.15f, st.muted, KynthosUi.Weight.REGULAR);
            LinearLayout.LayoutParams ep = StreamStyle.wrap();
            ep.topMargin = st.cq(1f);
            column.addView(empty, ep);
        }
        for (int i = 0; i < steps.size(); i++) column.addView(stepRow(i), rowParams());

        column.addView(ui.eyebrow("Add a step"), sectionParams());
        column.addView(modifierRow(), rowParams());
        column.addView(keyFlow(), rowParams());
    }

    private View stepRow(int index) {
        KynthosMacro.Step step = steps.get(index);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(st.cq(1f), st.cq(0.7f), st.cq(1f), st.cq(0.7f));
        box.setBackground(st.round(st.surface2, st.border, 1.1f));

        LinearLayout top = new LinearLayout(context);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(st.text((index + 1) + "  " + keyNames(step), 1.3f, st.text, KynthosUi.Weight.MONO), new LinearLayout.LayoutParams(0, -2, 1f));
        if (index > 0) top.addView(ui.chip("▲", () -> change(KynthosMacro.moveUp(steps, index))), StreamStyle.wrap());
        LinearLayout.LayoutParams xp = StreamStyle.wrap();
        xp.leftMargin = st.cq(0.5f);
        top.addView(ui.chip("✕", () -> change(KynthosMacro.removeAt(steps, index))), xp);
        box.addView(top, StreamStyle.match());

        LinearLayout times = new LinearLayout(context);
        times.setGravity(Gravity.CENTER_VERTICAL);
        times.addView(stepper("hold", step.holdMs, KynthosMacro.HOLD_CHOICES_MS,
                ms -> change(KynthosMacro.replaceAt(steps, index, step.withHold(ms)))), new LinearLayout.LayoutParams(0, -2, 1f));
        times.addView(stepper("then wait", step.delayMs, KynthosMacro.DELAY_CHOICES_MS,
                ms -> change(KynthosMacro.replaceAt(steps, index, step.withDelay(ms)))), new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams tp = StreamStyle.match();
        tp.topMargin = st.cq(0.5f);
        box.addView(times, tp);
        return box;
    }

    private interface OnMs {
        void set(int ms);
    }

    private View stepper(String label, int ms, int[] choices, OnMs onChange) {
        LinearLayout l = new LinearLayout(context);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.addView(st.text(label, 1.05f, st.muted, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.leftMargin = st.cq(0.6f);
        l.addView(ui.chip("−", () -> onChange.set(KynthosMacro.nudge(choices, ms, false))), p);
        TextView value = st.text(ms + " ms", 1.15f, st.text, KynthosUi.Weight.MONO);
        LinearLayout.LayoutParams vp = StreamStyle.wrap();
        vp.leftMargin = st.cq(0.6f);
        vp.rightMargin = st.cq(0.6f);
        l.addView(value, vp);
        l.addView(ui.chip("+", () -> onChange.set(KynthosMacro.nudge(choices, ms, true))), StreamStyle.wrap());
        return l;
    }

    private View modifierRow() {
        StreamFlow flow = new StreamFlow(context, st.cq(0.45f));
        flow.addView(st.text("with", 1.1f, st.muted, KynthosUi.Weight.REGULAR));
        for (int i = 0; i < MODIFIER_KEYS.length; i++) {
            int k = i;
            flow.addView(ui.chip(MODIFIER_NAMES[i], modifiers[i], () -> {
                modifiers[k] = !modifiers[k];
                render();
            }));
        }
        return flow;
    }

    private View keyFlow() {
        StreamFlow flow = new StreamFlow(context, st.cq(0.45f));
        if (group != Group.NONE) {
            flow.addView(ui.chip("‹ Back", () -> open(Group.NONE)));
            List<TouchKeys.Choice> keys = group == Group.LETTERS ? TouchKeys.letters()
                    : group == Group.DIGITS ? TouchKeys.digits() : TouchKeys.functionKeys();
            for (TouchKeys.Choice c : keys) flow.addView(ui.chip(c.label, () -> addKey(c)));
            return flow;
        }
        flow.addView(ui.chip("A-Z", () -> open(Group.LETTERS)));
        flow.addView(ui.chip("0-9", () -> open(Group.DIGITS)));
        flow.addView(ui.chip("F1-F12", () -> open(Group.FUNCTION)));
        for (TouchKeys.Choice c : TouchKeys.singles()) {
            if (c.kind == TouchElement.Kind.KEY) flow.addView(ui.chip(c.label, () -> addKey(c)));
        }
        return flow;
    }

    // ------------------------------------------------------------------ edits

    private void open(Group g) {
        group = g;
        render();
    }

    private void change(List<KynthosMacro.Step> next) {
        steps = next;
        render();
    }

    private void addKey(TouchKeys.Choice c) {
        short[] keys = stepKeys(modifiers, c.code);
        for (int i = 0; i < modifiers.length; i++) modifiers[i] = false;
        change(KynthosMacro.append(steps, new KynthosMacro.Step(keys, KynthosMacro.DEFAULT_HOLD_MS, KynthosMacro.DEFAULT_DELAY_MS)));
    }

    /** The keys of a new step: the lit modifiers in Ctrl, Shift, Alt order, then the key itself (unless it is one of them). */
    static short[] stepKeys(boolean[] lit, int vk) {
        List<Short> out = new ArrayList<>();
        for (int i = 0; i < MODIFIER_KEYS.length; i++) {
            if (lit[i] && MODIFIER_KEYS[i] != vk) out.add(MODIFIER_KEYS[i]);
        }
        out.add((short) vk);
        short[] keys = new short[out.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = out.get(i);
        return keys;
    }

    static String keyNames(KynthosMacro.Step step) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < step.keys.length; i++) {
            if (i > 0) b.append('+');
            b.append(TouchKeys.nameOf(step.keys[i]));
        }
        return b.toString();
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = st.cq(0.7f);
        return p;
    }

    private LinearLayout.LayoutParams sectionParams() {
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.topMargin = st.cq(1.5f);
        return p;
    }
}
