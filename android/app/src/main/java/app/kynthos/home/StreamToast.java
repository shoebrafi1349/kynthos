package app.kynthos.home;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A glass pill at the top centre of the stream (round-9-stream-tools.html, frames 5 and 6) for the
 * first-stream hint and the Auto quality notice. One at a time; it fades itself away.
 */
final class StreamToast {
    private static final long SHOW_MS = 7000;

    private final StreamStyle st;
    private final FrameLayout layers;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private View current;

    StreamToast(StreamStyle st, FrameLayout layers) {
        this.st = st;
        this.layers = layers;
    }

    /** {@code actionLabel} may be null; the action is then not offered (a TV has no pointer). */
    void show(String message, String actionLabel, Runnable action, boolean warn) {
        show(message, actionLabel, action, null, null, warn);
    }

    /** As above with a second action after the first (the step-down notice: Restart now, then Undo). */
    void show(String message, String actionLabel, Runnable action, String secondLabel, Runnable secondAction, boolean warn) {
        dismiss();
        LinearLayout pill = new LinearLayout(st.a);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(st.cq(1.5f), st.cq(0.9f), st.cq(1.1f), st.cq(0.9f));
        int line = warn ? StreamStyle.withAlpha(st.warn, 90) : st.glassLine;
        pill.setBackground(st.round(st.glass, line, 3f));
        if (warn) {
            TextView ic = st.text("⚠", 1.3f, st.warn, KynthosUi.Weight.MONO);
            LinearLayout.LayoutParams ip = StreamStyle.wrap();
            ip.setMarginEnd(st.cq(1.2f));
            pill.addView(ic, ip);
        }
        pill.addView(st.text(message, 1.4f, st.text, KynthosUi.Weight.REGULAR), StreamStyle.wrap());
        addAction(pill, actionLabel, action);
        addAction(pill, secondLabel, secondAction);
        pill.setOnClickListener(v -> dismiss());
        layers.addView(pill, placement());
        current = pill;
        handler.postDelayed(this::dismiss, SHOW_MS);
    }

    /**
     * Where a plain toast goes. A phone: top centre. A TV: bottom centre, the place of every TV toast,
     * because the stats badge sits top right and a wide message at the top would run into it.
     */
    private FrameLayout.LayoutParams placement() {
        if (st.tv) return bottomPlacement();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = st.cq(3f);
        lp.setMargins(st.cq(3f), lp.topMargin, st.cq(3f), 0);
        return lp;
    }

    private FrameLayout.LayoutParams bottomPlacement() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = st.cq(5f);
        return lp;
    }

    /** A tappable label after the message; skipped when the label or the action is missing. */
    private void addAction(LinearLayout pill, String label, Runnable action) {
        if (label == null || action == null) return;
        TextView b = st.text(label, 1.4f, st.shine, KynthosUi.Weight.BOLD);
        b.setPadding(st.cq(1f), st.cq(0.3f), st.cq(1f), st.cq(0.3f));
        b.setBackground(st.round(st.accentDim, 0, 3f));
        b.setOnClickListener(v -> {
            dismiss();
            action.run();
        });
        LinearLayout.LayoutParams p = StreamStyle.wrap();
        p.setMarginStart(st.cq(1.2f));
        pill.addView(b, p);
    }

    private boolean actionOffered;
    private Runnable offeredAction;

    /** True while a TV toast shows an action that the OK key can trigger. */
    boolean isActionOffered() {
        return actionOffered;
    }

    /** Runs the offered action (the OK key on a TV), if any. */
    boolean runOffered() {
        Runnable r = offeredAction;
        if (r == null) return false;
        dismiss();
        r.run();
        return true;
    }

    /**
     * The TV toast of round-13: a lead line, an optional key chip (BACK), a muted rest, and an
     * optional action drawn as already focused (OK triggers it; see runOffered).
     */
    void showTv(String lead, String keyChip, String rest, String actionLabel, Runnable action, boolean warn, long ms) {
        dismiss();
        LinearLayout pill = new LinearLayout(st.a);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(st.cq(1.8f), st.cq(1.0f), st.cq(1.6f), st.cq(1.0f));
        int line = warn ? StreamStyle.withAlpha(st.warn, 90) : st.glassLine;
        pill.setBackground(st.round(st.glass, line, 3f));
        pill.addView(st.text(lead, 1.5f, warn ? st.warn : st.text, KynthosUi.Weight.BOLD), StreamStyle.wrap());
        if (actionLabel != null && action != null) {
            TextView act = st.text(actionLabel, 1.4f, st.shine, KynthosUi.Weight.BOLD);
            act.setPadding(st.cq(1.1f), st.cq(0.4f), st.cq(1.1f), st.cq(0.4f));
            act.setBackground(st.ring(3f));
            LinearLayout.LayoutParams ap = StreamStyle.wrap();
            ap.setMarginStart(st.cq(1.2f));
            pill.addView(act, ap);
            actionOffered = true;
            offeredAction = action;
        }
        if (keyChip != null) {
            TextView key = st.text(keyChip, 1.2f, st.text, KynthosUi.Weight.MONO);
            key.setPadding(st.cq(0.9f), st.cq(0.3f), st.cq(0.9f), st.cq(0.3f));
            key.setBackground(st.round(st.surface2, st.border, 0.6f));
            LinearLayout.LayoutParams kp = StreamStyle.wrap();
            kp.setMarginStart(st.cq(1.2f));
            pill.addView(key, kp);
        }
        if (rest != null) {
            LinearLayout.LayoutParams rp = StreamStyle.wrap();
            rp.setMarginStart(st.cq(1.2f));
            pill.addView(st.text(rest, 1.4f, st.muted, KynthosUi.Weight.REGULAR), rp);
        }
        layers.addView(pill, bottomPlacement());
        current = pill;
        handler.postDelayed(this::dismiss, ms);
    }

    void dismiss() {
        actionOffered = false;
        offeredAction = null;
        handler.removeCallbacksAndMessages(null);
        if (current != null) {
            layers.removeView(current);
            current = null;
        }
    }
}
