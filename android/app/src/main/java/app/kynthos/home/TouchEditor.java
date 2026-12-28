package app.kynthos.home;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.kynthos.stream.LimeLog;

import java.util.ArrayList;
import java.util.List;

/**
 * Arranges one layer of touch controls over the dimmed stream (round 131, P89 and P104): the gamepad or the keys,
 * never both at once. Drag to move, a size bar, Remove, Reset and Done; "+ Add" opens the missing gamepad buttons or
 * the list of keys. The other layer is drawn faintly when it is switched on, so the two can be kept apart.
 */
final class TouchEditor implements TouchEditCanvas.Listener {
    interface Result {
        void finished(TouchLayout layout);
    }

    private static final int MIN_PERCENT = 50;
    private static final int MAX_PERCENT = 170;

    private final Context context;
    private final StreamStyle st;
    private final String gameName;
    private final Result result;
    private final TouchLayout.Orientation orientation;
    private final TouchElement.Layer active;
    private final boolean keys;
    private final FrameLayout root;
    private final TouchEditCanvas canvas;
    private final FrameLayout bars;

    private TouchLayout draft;
    private String selectedId;
    private boolean trayOpen;
    private boolean closed;

    TouchEditor(Context context, StreamStyle st, String gameName, TouchLayout layout, TouchLayout.Orientation orientation,
                TouchElement.Layer layer, Result result) {
        this.context = context;
        this.st = st;
        this.gameName = gameName;
        this.draft = layout;
        this.orientation = orientation;
        this.active = layer;
        this.keys = layer == TouchElement.Layer.KEYS;
        this.result = result;
        LimeLog.info("Touch layout editor opened for " + layer);

        root = new FrameLayout(context);
        root.setBackgroundColor(Color.argb(89, 0, 0, 0));
        root.setClickable(true);
        canvas = new TouchEditCanvas(context, st, new TouchPaint(st), this);
        root.addView(canvas, new FrameLayout.LayoutParams(-1, -1));
        bars = new FrameLayout(context);
        root.addView(bars, new FrameLayout.LayoutParams(-1, -1));
        refresh();
    }

    View view() {
        return root;
    }

    private int dp(float v) {
        return KynthosUi.dp(context, v);
    }

    /** The active layer, and the other one when it shows during play. */
    private List<TouchElement> shown() {
        List<TouchElement> out = new ArrayList<>();
        for (TouchElement e : draft.elements(orientation)) {
            if (e.layer == active || draft.settings.isOn(e.layer)) out.add(e);
        }
        return out;
    }

    private List<TouchElement> own() {
        return draft.elements(orientation, active);
    }

    private void keep(List<TouchElement> list) {
        draft = draft.withLayer(orientation, active, list);
    }

    private TouchElement selected() {
        return TouchEditing.find(own(), selectedId);
    }

    // ------------------------------------------------------------------ bars

    private LinearLayout bar() {
        LinearLayout b = new LinearLayout(context);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(14), dp(6), dp(8), dp(6));
        b.setBackground(KynthosUi.rounded(Color.argb(238, 12, 13, 20), Color.argb(40, 255, 255, 255), 16, context));
        b.setClickable(true);
        return b;
    }

    private View topBar() {
        LinearLayout b = bar();
        b.addView(KynthosUi.text(context, keys ? "Editing keys" : "Editing gamepad", 14, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1), StreamStyle.wrap());
        b.addView(button("Reset", false, this::reset), gap());
        b.addView(button(trayOpen ? "Hide list" : "+ Add", false, () -> {
            trayOpen = !trayOpen;
            refreshBars();
        }), gap());
        b.addView(button("Done", true, this::done), gap());
        return b;
    }

    /** The picked control: its name, its size, how a key behaves, and Remove. */
    private View selectedBar(TouchElement sel) {
        LinearLayout b = new LinearLayout(context);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(14), dp(6), dp(8), dp(6));
        b.setBackground(KynthosUi.rounded(Color.argb(238, 12, 13, 20), Color.argb(40, 255, 255, 255), 16, context));
        b.setClickable(true);

        LinearLayout first = new LinearLayout(context);
        first.setGravity(Gravity.CENTER_VERTICAL);
        String name = TouchEditing.describe(sel);
        first.addView(KynthosUi.text(context, keys && sel.kind == TouchElement.Kind.KEY ? "Key " + name : name, 14, KynthosUi.TEXT,
                KynthosUi.Weight.BOLD, 1), StreamStyle.wrap());
        int percent = Math.round(sel.w / TouchEditing.baseWidth(sel, orientation) * 100f);
        TouchSlider size = new TouchSlider(context, st, MIN_PERCENT, MAX_PERCENT, percent, this::resize);
        size.setContentDescription("Size");
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(120), dp(40));
        sp.setMarginStart(dp(10));
        first.addView(KynthosUi.text(context, "Size", 12, KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1), gap());
        first.addView(size, sp);
        first.addView(button("Remove", false, this::remove), gap());

        LinearLayout second = null;
        if (sel.kind == TouchElement.Kind.KEY || keys && sel.kind == TouchElement.Kind.MOUSE) {
            second = new LinearLayout(context);
            second.setGravity(Gravity.CENTER_VERTICAL);
            second.addView(button("Tap", !sel.stay, () -> stay(false)), StreamStyle.wrap());
            second.addView(button("Stay down", sel.stay, () -> stay(true)), gap());
            second.addView(KynthosUi.text(context, sel.stay ? "Tap again to let go" : "Down while you touch it", 12,
                    KynthosUi.MUTED, KynthosUi.Weight.REGULAR, 1), gap());
        }
        b.addView(first, StreamStyle.wrap());
        if (second != null) {
            LinearLayout.LayoutParams p = StreamStyle.wrap();
            p.topMargin = dp(6);
            b.addView(second, p);
        }
        return b;
    }

    private View padTray() {
        LinearLayout tray = new LinearLayout(context);
        tray.setOrientation(LinearLayout.VERTICAL);
        tray.setPadding(dp(14), dp(10), dp(14), dp(12));
        tray.setBackground(KynthosUi.rounded(Color.argb(238, 12, 13, 20), Color.argb(40, 255, 255, 255), 16, context));
        tray.setClickable(true);
        List<TouchElement> missing = TouchEditing.missing(own(), active, orientation);
        tray.addView(KynthosUi.text(context, missing.isEmpty() ? "Everything is already on the screen" : "Add a button", 14, KynthosUi.TEXT,
                KynthosUi.Weight.BOLD, 1));
        if (!missing.isEmpty()) {
            StreamFlow flow = new StreamFlow(context, dp(6));
            for (TouchElement m : missing) flow.addView(button(TouchEditing.describe(m), false, () -> add(m.moved(0.5f, 0.35f))));
            LinearLayout.LayoutParams p = StreamStyle.match();
            p.topMargin = dp(8);
            tray.addView(flow, p);
        }
        return tray;
    }

    private View keyTray() {
        List<View> extras = new ArrayList<>();
        for (TouchElement m : TouchEditing.missing(own(), active, orientation)) {
            extras.add(button(TouchEditing.describe(m), false, () -> add(m)));
        }
        return new TouchKeyPicker(context, st, TouchKeyPicker.Mode.ADD, extras, new TouchKeyPicker.Listener() {
            @Override
            public void onKey(TouchKeys.Choice key) {
                add(TouchEditing.fromChoice(own(), active, key));
            }

            @Override
            public void onCombo(List<TouchKeys.Choice> picked) {
                add(TouchEditing.combo(own(), picked));
            }

            @Override
            public void onClose() {
                trayOpen = false;
                refreshBars();
            }
        }).view();
    }

    private void refresh() {
        canvas.setModel(shown(), draft.settings, active, selectedId);
        refreshBars();
    }

    private void refreshBars() {
        bars.removeAllViews();
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tp.topMargin = dp(10);
        boolean upright = orientation == TouchLayout.Orientation.PORT;
        if (upright) tp.topMargin = dp(40); // below the camera hole
        // Keys usually sit along the top edge; the bar would cover them, so for keys it hangs lower.
        if (keys && !upright) tp.topMargin = dp(90);
        bars.addView(topBar(), tp);
        if (trayOpen && keys) {
            bars.addView(keyTray(), new FrameLayout.LayoutParams(-1, -1));
            return;
        }
        TouchElement sel = selected();
        View second = trayOpen ? padTray() : sel != null ? selectedBar(sel) : null;
        if (second == null) return;
        int width = trayOpen ? Math.min(context.getResources().getDisplayMetrics().widthPixels - dp(20), dp(420)) : -2;
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        sp.topMargin = tp.topMargin + dp(60);
        bars.addView(second, sp);
    }

    private TextView button(String label, boolean on, Runnable click) {
        return TouchKeyPicker.button(context, st, label, on, click);
    }

    private LinearLayout.LayoutParams gap() {
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.setMarginStart(dp(8));
        return p;
    }

    // ------------------------------------------------------------------ what the buttons do

    private void reset() {
        selectedId = null;
        trayOpen = false;
        draft = draft.resetLayer(orientation, active);
        KynthosBlocks.toast(context, keys ? "Keys back to the start" : "Standard layout restored");
        refresh();
    }

    /** Done, or Back: keeps what was arranged. */
    void done() {
        if (closed) return;
        closed = true;
        String saved = keys ? "Keys saved" : "Gamepad layout saved";
        boolean every = keys && TouchStore.keysEverywhere(context);
        KynthosBlocks.toast(context, every ? saved + " for every game" : gameName == null || gameName.isEmpty() ? saved : saved + " for " + gameName);
        result.finished(draft);
    }

    private void resize(int percent) {
        if (selectedId == null) return;
        keep(TouchEditing.scaleToPercent(own(), selectedId, percent, orientation));
        canvas.setModel(shown(), draft.settings, active, selectedId);
    }

    private void stay(boolean on) {
        TouchElement sel = selected();
        if (sel == null) return;
        keep(TouchEditing.replace(own(), sel.staying(on)));
        refresh();
    }

    private void remove() {
        if (selectedId == null) return;
        String gone = selectedId;
        selectedId = null;
        keep(TouchEditing.remove(own(), gone));
        refresh();
    }

    private void add(TouchElement e) {
        keep(TouchEditing.append(own(), e));
        selectedId = e.id;
        trayOpen = false;
        refresh();
    }

    // ------------------------------------------------------------------ canvas listener

    @Override
    public void onSelect(String id) {
        selectedId = id;
        trayOpen = false;
        refresh();
    }

    @Override
    public void onChange(List<TouchElement> list, boolean done) {
        keep(list);
        if (done) refreshBars();
    }
}
