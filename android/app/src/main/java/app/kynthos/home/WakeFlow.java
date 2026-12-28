package app.kynthos.home;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Waking the PC when a game is played (round-14 screens 4a to 4c): a pill at the
 * bottom of the home screen with three calm steps, the wake packets going out
 * while the PC API is polled, and a failure pill with Try again and PC help.
 * The step logic is {@link Preflight}; this class is the view and the thread.
 * Back cancels at any step ({@link #onBack()}).
 */
final class WakeFlow {
    private static final long RESEND_WAKE_MS = 8_000;
    private static final long NOTICE_MS = 3_500;
    private static final long LAUNCH_DELAY_MS = 600;

    private final Activity a;
    private final TvUi ui;
    private final FrameLayout host;
    private final KynthosConfig config;
    private final Runnable onReady;
    private final Runnable onHelp;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Preflight run;
    private volatile int generation;
    private boolean showing;

    WakeFlow(Activity a, TvUi ui, FrameLayout host, KynthosConfig config, Runnable onReady, Runnable onHelp) {
        this.a = a;
        this.ui = ui;
        this.host = host;
        this.config = config;
        this.onReady = onReady;
        this.onHelp = onHelp;
    }

    /** True while a pill is on screen (waiting or failed): Back belongs to it. */
    boolean isActive() {
        return showing;
    }

    /** Back: stops the wait at any step, or closes the failure pill. Returns true when it did something. */
    boolean onBack() {
        if (!showing) return false;
        if (run != null) run.cancel();
        generation++;
        hide();
        return true;
    }

    /** Begins waking and polling. A run already going is replaced. */
    void start() {
        final int mine = ++generation;
        final Preflight pre = new Preflight(System.currentTimeMillis());
        run = pre;
        render(pre);
        new Thread(() -> loop(pre, mine), "kynthos-wake").start();
    }

    private void loop(Preflight pre, int mine) {
        KynthosApi quick = KynthosApi.quick(config);
        boolean canWake = KynthosWake.canWake(a);
        long lastWake = 0;
        while (generation == mine && pre.isWaiting()) {
            long now = System.currentTimeMillis();
            if (canWake && now - lastWake >= RESEND_WAKE_MS) {
                lastWake = now;
                new Thread(() -> {
                    KynthosWake.send(a);
                }, "kynthos-wake-send").start();
            }
            boolean api = false;
            boolean hostUp = false;
            try {
                KynthosApi.Status st = quick.status();
                api = true;
                hostUp = st.apollo_reachable;
            } catch (Exception ignored) {
                // Not awake yet: the next poll asks again.
            }
            if (generation != mine) return;
            Preflight.Phase phase = pre.onPoll(System.currentTimeMillis(), api, hostUp);
            main.post(() -> {
                if (generation == mine) render(pre);
            });
            if (phase == Preflight.Phase.CONNECTING) {
                main.postDelayed(() -> {
                    if (generation != mine) return;
                    onReady.run();
                    main.postDelayed(() -> { if (generation == mine) hide(); }, NOTICE_MS);
                }, LAUNCH_DELAY_MS);
                return;
            }
            if (pre.isFinished()) return;
            try {
                Thread.sleep(pre.nextDelayMs());
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    // ---- Views ----

    private void render(Preflight pre) {
        if (pre.phase() == Preflight.Phase.CANCELLED) {
            hide();
            return;
        }
        host.removeAllViews();
        host.setVisibility(View.VISIBLE);
        showing = true;
        if (pre.phase() == Preflight.Phase.FAILED) {
            host.addView(failurePill(), pillParams());
        } else {
            host.addView(stepsPill(pre.step()), pillParams());
        }
    }

    private void hide() {
        showing = false;
        host.removeAllViews();
        host.setVisibility(View.GONE);
    }

    private FrameLayout.LayoutParams pillParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = ui.cq(6f);
        return lp;
    }

    private LinearLayout pillBox(boolean bad) {
        LinearLayout p = new LinearLayout(a);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setPadding(ui.cq(2.6f), ui.cq(1.3f), ui.cq(2.6f), ui.cq(1.3f));
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(5f));
        d.setColor((TvUi.SHEET & 0x00FFFFFF) | (224 << 24));
        d.setStroke(Math.max(1, ui.cq(0.15f)), bad ? ((TvUi.DANGER & 0x00FFFFFF) | (140 << 24)) : Color.argb(36, 255, 255, 255));
        p.setBackground(d);
        return p;
    }

    private View spinner() {
        ProgressBar s = new ProgressBar(a);
        s.setIndeterminate(true);
        s.getIndeterminateDrawable().setTint(TvUi.ACCENT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.cq(2.2f), ui.cq(2.2f));
        lp.setMarginEnd(ui.cq(1.6f));
        s.setLayoutParams(lp);
        return s;
    }

    private View stepsPill(int step) {
        LinearLayout p = pillBox(false);
        p.addView(spinner());
        for (int i = 0; i < Preflight.STEPS.length; i++) {
            boolean done = i < step;
            boolean now = i == step;
            String mark = done ? "✓" : String.valueOf(i + 1);
            TextView dot = ui.text(mark, 1.1f, done ? TvUi.DARK_TEXT : now ? TvUi.PAIR.onAccent : TvUi.TEXT, KynthosUi.Weight.BOLD, 1);
            dot.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(done ? TvUi.OK : now ? TvUi.ACCENT : Color.argb(38, 255, 255, 255));
            dot.setBackground(bg);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(ui.cq(1.9f), ui.cq(1.9f));
            if (i > 0) dp.setMarginStart(ui.cq(1.6f));
            p.addView(dot, dp);
            TextView label = ui.text(Preflight.STEPS[i], 1.7f, done || now ? TvUi.TEXT : TvUi.MUTED,
                    now ? KynthosUi.Weight.SEMIBOLD : KynthosUi.Weight.REGULAR, 1);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginStart(ui.cq(0.6f));
            p.addView(label, lp);
        }
        return p;
    }

    private View failurePill() {
        LinearLayout p = pillBox(true);
        TextView bang = ui.text("!", 2f, TvUi.DANGER, KynthosUi.Weight.BOLD, 1);
        p.addView(bang);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMarginStart(ui.cq(1.2f));
        p.addView(ui.text("Your PC didn't wake up", 2f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1), tp);
        TextView again = ui.button("Try again");
        again.setOnClickListener(v -> start());
        TextView help = ui.button("PC help");
        help.setOnClickListener(v -> {
            hide();
            onHelp.run();
        });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.setMarginStart(ui.cq(1.8f));
        p.addView(again, bp);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.setMarginStart(ui.cq(1f));
        p.addView(help, hp);
        again.post(again::requestFocus);
        return p;
    }

    /**
     * A short plain message in a pill over whatever is on screen (for example
     * "PC is going to sleep"). Goes away by itself.
     */
    static void notice(Activity a, TvUi ui, String message) {
        View content = a.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) {
            KynthosTasks.toast(a, message);
            return;
        }
        LinearLayout p = new LinearLayout(a);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setPadding(ui.cq(2.6f), ui.cq(1.3f), ui.cq(2.6f), ui.cq(1.3f));
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(ui.cq(5f));
        d.setColor((TvUi.SHEET & 0x00FFFFFF) | (224 << 24));
        d.setStroke(Math.max(1, ui.cq(0.15f)), Color.argb(36, 255, 255, 255));
        p.setBackground(d);
        p.addView(ui.text(message, 2f, TvUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = ui.cq(6f);
        FrameLayout root = (FrameLayout) content;
        root.addView(p, lp);
        new Handler(Looper.getMainLooper()).postDelayed(() -> root.removeView(p), NOTICE_MS);
    }
}
