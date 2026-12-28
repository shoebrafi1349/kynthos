package app.kynthos.home;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The box with every PC key in tabs (round 131, screen P104). It does three jobs: press a key once, add a key to the
 * screen, or pick the keys of a combo. The game stays visible above it.
 */
final class TouchKeyPicker {
    enum Mode { PRESS_ONCE, ADD, COMBO }

    interface Listener {
        /** A key was tapped (PRESS_ONCE and ADD). */
        void onKey(TouchKeys.Choice key);

        /** The combo is complete. */
        void onCombo(List<TouchKeys.Choice> keys);

        void onClose();
    }

    private static final float MAX_HEIGHT = 0.6f;

    private final Context context;
    private final StreamStyle st;
    private final Listener listener;
    /** Extra buttons for the first tab, such as the W A S D stick. */
    private final List<View> extras;
    private final LinearLayout box;
    private final FrameLayout holder;
    private Mode mode;
    private TouchKeys.Group group = TouchKeys.Group.LETTERS;
    private List<TouchKeys.Choice> picked = new ArrayList<>();

    TouchKeyPicker(Context context, StreamStyle st, Mode mode, List<View> extras, Listener listener) {
        this.context = context;
        this.st = st;
        this.mode = mode;
        this.extras = extras;
        this.listener = listener;
        box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(12));
        box.setBackground(KynthosUi.rounded(Color.argb(238, 12, 13, 20), Color.argb(40, 255, 255, 255), 18, context));
        box.setClickable(true);
        holder = new FrameLayout(context);
        int screen = context.getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.min(screen - dp(20), dp(560)), -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(12);
        holder.addView(box, lp);
        render();
    }

    /** A see-through full-size layer: touches beside the box go on to what is under it. */
    View view() {
        return holder;
    }

    private int dp(float v) {
        return KynthosUi.dp(context, v);
    }

    private void render() {
        box.removeAllViews();
        LinearLayout head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String title = mode == Mode.PRESS_ONCE ? "Press a key once" : mode == Mode.ADD ? "Add a key" : "Make a key combo";
        head.addView(KynthosUi.text(context, title, 15, KynthosUi.TEXT, KynthosUi.Weight.BOLD, 1), new LinearLayout.LayoutParams(0, -2, 1f));
        if (mode == Mode.ADD) head.addView(button("Key combo", false, () -> go(Mode.COMBO)), gap());
        if (mode == Mode.COMBO) head.addView(button("‹ One key", false, () -> go(Mode.ADD)), gap());
        head.addView(button(mode == Mode.PRESS_ONCE ? "Close" : "Hide list", false, listener::onClose), gap());
        box.addView(head, StreamStyle.match());

        if (mode == Mode.COMBO) {
            LinearLayout line = new LinearLayout(context);
            line.setGravity(Gravity.CENTER_VERTICAL);
            String name = TouchKeys.comboName(picked, " + ");
            line.addView(KynthosUi.text(context, name.isEmpty() ? "Tap the keys that go down together." : name, 14,
                    name.isEmpty() ? KynthosUi.MUTED : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 2), new LinearLayout.LayoutParams(0, -2, 1f));
            TextView add = button("Add to the screen", true, () -> {
                if (picked.isEmpty()) return;
                listener.onCombo(picked);
            });
            add.setAlpha(picked.isEmpty() ? 0.4f : 1f);
            line.addView(add, gap());
            box.addView(line, top(8));
        }

        StreamFlow tabs = new StreamFlow(context, dp(6));
        for (TouchKeys.Group g : TouchKeys.Group.values()) {
            if (mode == Mode.COMBO && g == TouchKeys.Group.MOUSE) continue; // a combo is keys only
            tabs.addView(button(g.label, g == group, () -> {
                group = g;
                render();
            }));
        }
        box.addView(tabs, top(10));

        StreamFlow keys = new StreamFlow(context, dp(6));
        if (mode == Mode.ADD && group == TouchKeys.Group.LETTERS) {
            for (View v : extras) {
                if (v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
                keys.addView(v);
            }
        }
        for (TouchKeys.Choice c : group.choices()) keys.addView(keyButton(c));
        ScrollView scroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int w, int h) {
                int max = Math.round(context.getResources().getDisplayMetrics().heightPixels * MAX_HEIGHT) - dp(110);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(Math.max(dp(60), max), MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(keys);
        box.addView(scroll, top(10));
    }

    private void go(Mode next) {
        mode = next;
        picked = new ArrayList<>();
        render();
    }

    private View keyButton(TouchKeys.Choice c) {
        boolean on = false;
        for (TouchKeys.Choice p : picked) on |= p.code == c.code && p.kind == c.kind;
        TextView t = button(c.label, on, () -> {
            if (mode == Mode.COMBO) {
                picked = TouchKeys.toggle(picked, c);
                render();
            } else {
                listener.onKey(c);
            }
        });
        t.setMinWidth(dp(44));
        t.setContentDescription("Key " + c.label);
        return t;
    }

    private TextView button(String label, boolean on, Runnable click) {
        return button(context, st, label, on, click);
    }

    /** The picker's and the editor's button: 40dp high, so a thumb hits it. */
    static TextView button(Context c, StreamStyle st, String label, boolean on, Runnable click) {
        TextView t = KynthosUi.text(c, label, 13, on ? KynthosUi.ON_ACCENT : KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(KynthosUi.dp(c, 40));
        t.setPadding(KynthosUi.dp(c, 12), 0, KynthosUi.dp(c, 12), 0);
        st.button(t, KynthosUi.rounded(on ? st.accent : Color.argb(30, 255, 255, 255), on ? 0 : Color.argb(46, 255, 255, 255), 12, c), 1f, click);
        t.setContentDescription(label);
        return t;
    }

    private LinearLayout.LayoutParams gap() {
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.setMarginStart(dp(8));
        return p;
    }

    private LinearLayout.LayoutParams top(int dp) {
        LinearLayout.LayoutParams p = StreamStyle.match();
        p.topMargin = dp(dp);
        return p;
    }

    static boolean upright(Context c) {
        return c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }
}
