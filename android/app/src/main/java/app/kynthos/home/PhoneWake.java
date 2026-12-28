package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Waking the PC from the phone (round 16, 2b and 2c). The same steps as the TV ({@link Preflight}
 * with {@link KynthosWake} sending the packets while the PC API is polled), shown as a small pill over the
 * screen: Waking your PC, Starting the host, Your PC is ready, or "Could not wake it..." with Try again.
 * Back cancels ({@link #onBack()}). The TV's {@link WakeFlow} is untouched; only the view is the phone's.
 */
final class PhoneWake {
    private static final long RESEND_WAKE_MS = 8_000;
    private static final long READY_SHOWN_MS = 900;
    private static final long CLOSE_AFTER_MS = 2_500;
    /** A PC that slept can take a while to answer: give it a full minute before saying it failed. */
    static final long TIMEOUT_MS = 60_000;
    private static final String TAG = "PhoneWake";

    private final Activity a;
    private final KynthosConfig config;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile int generation;
    private Preflight run;
    private FrameLayout pillHost;
    private boolean showing;

    PhoneWake(Activity a, KynthosConfig config) {
        this.a = a;
        this.config = config;
    }

    /** True while the pill shows (waiting or failed): Back belongs to it. */
    boolean isActive() {
        return showing;
    }

    /** True while the laptop is being woken and has not answered yet (not once the wait failed). */
    boolean isWaiting() {
        return showing && run != null && run.isWaiting();
    }

    /** Back stops the wait at any step, or closes the failure pill. Returns true when it did something. */
    boolean onBack() {
        if (!showing) return false;
        if (run != null) run.cancel();
        generation++;
        hide();
        return true;
    }

    /** Stops any run and hides the pill (the screen is being left). Safe to call when nothing runs. */
    void cancel() {
        generation++;
        if (run != null) run.cancel();
        hide();
    }

    /** Begins waking and polling. A run already going is replaced. {@code onReady} runs once the PC and host answer. */
    void start(Runnable onReady) {
        final int mine = ++generation;
        final Preflight pre = new Preflight(System.currentTimeMillis(), TIMEOUT_MS);
        run = pre;
        Log.i(TAG, "start wake for " + pcLabel() + ", canWake=" + KynthosWake.canWake(a));
        render(pre, onReady);
        new Thread(() -> loop(pre, mine, onReady), "kynthos-phone-wake").start();
    }

    private void loop(Preflight pre, int mine, Runnable onReady) {
        KynthosApi quick = KynthosApi.quick(config);
        boolean canWake = KynthosWake.canWake(a);
        long lastWake = 0;
        while (generation == mine && pre.isWaiting()) {
            long now = System.currentTimeMillis();
            if (canWake && now - lastWake >= RESEND_WAKE_MS) {
                lastWake = now;
                new Thread(() -> {
                    int sent = KynthosWake.send(a);
                    Log.i(TAG, "wake sent, packets or relay calls=" + sent);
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
            Log.i(TAG, "poll api=" + api + " host=" + hostUp + " phase=" + phase);
            main.post(() -> {
                if (generation == mine) render(pre, onReady);
            });
            if (phase == Preflight.Phase.CONNECTING) {
                main.postDelayed(() -> {
                    if (generation != mine) return;
                    hide();
                    onReady.run();
                }, READY_SHOWN_MS);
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

    private void render(Preflight pre, Runnable onReady) {
        if (pre.phase() == Preflight.Phase.CANCELLED) {
            hide();
            return;
        }
        View content = a.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) return;
        hide();
        pillHost = (FrameLayout) content;
        showing = true;
        View pill;
        if (pre.phase() == Preflight.Phase.FAILED) pill = failurePill(onReady);
        else pill = stepPill(pre);
        pill.setTag(PILL_TAG);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = KynthosUi.dp(a, 96);
        lp.setMargins(KynthosUi.dp(a, 16), 0, KynthosUi.dp(a, 16), lp.bottomMargin);
        pillHost.addView(pill, lp);
    }

    private static final String PILL_TAG = "kynthos-phone-wake-pill";

    private void hide() {
        showing = false;
        if (pillHost == null) return;
        View old = pillHost.findViewWithTag(PILL_TAG);
        if (old != null) pillHost.removeView(old);
        pillHost = null;
    }

    /** The PC's name for the words on the pill. */
    private String pcLabel() {
        String n = config == null ? null : config.name;
        return n == null || n.trim().isEmpty() ? "your PC" : n.trim();
    }

    /** "Waking MY-PC..." and its siblings (plain words, no dashes). */
    static String wakingText(String name) { return "Waking " + name + "..."; }

    static String awakeText(String name) { return name + " is awake"; }

    static String failedText(String name) {
        return name + " did not wake up. Check that it has power and Wake on LAN is on, then try again.";
    }

    private LinearLayout pillBox(boolean bad) {
        LinearLayout p = new LinearLayout(a);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setOrientation(LinearLayout.HORIZONTAL);
        p.setPadding(KynthosUi.dp(a, 16), KynthosUi.dp(a, 12), KynthosUi.dp(a, 16), KynthosUi.dp(a, 12));
        p.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, bad ? KynthosUi.ACCENT_DEEP : KynthosUi.BORDER, 18, a));
        p.setElevation(KynthosUi.dp(a, 8));
        return p;
    }

    /** Waking your PC, Starting the host, or Your PC is ready: a spinner and the step in words. */
    private View stepPill(Preflight pre) {
        LinearLayout p = pillBox(false);
        boolean ready = pre.phase() == Preflight.Phase.CONNECTING;
        if (!ready) {
            ProgressBar s = new ProgressBar(a);
            s.setIndeterminate(true);
            s.getIndeterminateDrawable().setTint(KynthosUi.ACCENT);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(KynthosUi.dp(a, 18), KynthosUi.dp(a, 18));
            sp.setMarginEnd(KynthosUi.dp(a, 12));
            p.addView(s, sp);
        } else {
            p.addView(KynthosUi.text(a, "✓", 15, KynthosUi.OK, KynthosUi.Weight.BOLD, 1), spaced(12));
        }
        p.addView(KynthosUi.text(a, stepText(pre, pcLabel()), 14, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 1));
        return p;
    }

    /** The words for the current step. */
    static String stepText(Preflight pre, String name) {
        switch (pre.phase()) {
            case STARTING_HOST: return KynthosPcState.WAKE_STARTING_HOST;
            case CONNECTING: return awakeText(name);
            default: return wakingText(name);
        }
    }

    private View failurePill(Runnable onReady) {
        LinearLayout p = pillBox(true);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.START);
        p.addView(KynthosUi.text(a, failedText(pcLabel()), 13, KynthosUi.TEXT, KynthosUi.Weight.REGULAR, 4));
        LinearLayout buttons = KynthosUi.row(a);
        TextView again = KynthosUi.button(a, "Try again", KynthosUi.Kind.PRIMARY);
        again.setOnClickListener(v -> start(onReady));
        TextView close = KynthosUi.button(a, "Close", KynthosUi.Kind.NORMAL);
        close.setOnClickListener(v -> {
            generation++;
            hide();
        });
        LinearLayout.LayoutParams ap = KynthosUi.grow();
        buttons.addView(again, ap);
        LinearLayout.LayoutParams cp = KynthosUi.grow();
        cp.setMarginStart(KynthosUi.dp(a, 8));
        buttons.addView(close, cp);
        LinearLayout.LayoutParams bp = KynthosUi.matchWidth();
        bp.topMargin = KynthosUi.dp(a, 12);
        p.addView(buttons, bp);
        return p;
    }

    private LinearLayout.LayoutParams spaced(int endDp) {
        LinearLayout.LayoutParams lp = KynthosUi.wrap();
        lp.setMarginEnd(KynthosUi.dp(a, endDp));
        return lp;
    }

    /** A short plain line in a pill (for example "Wake works on your home Wi-Fi."); goes away by itself. */
    static void notice(Activity a, String message) {
        View content = a.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) {
            KynthosTasks.toast(a, message);
            return;
        }
        LinearLayout p = new LinearLayout(a);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setPadding(KynthosUi.dp(a, 16), KynthosUi.dp(a, 12), KynthosUi.dp(a, 16), KynthosUi.dp(a, 12));
        p.setBackground(KynthosUi.rounded(KynthosUi.SURFACE, KynthosUi.BORDER, 18, a));
        p.setElevation(KynthosUi.dp(a, 8));
        p.addView(KynthosUi.text(a, message, 13, KynthosUi.TEXT, KynthosUi.Weight.SEMIBOLD, 3));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.setMargins(KynthosUi.dp(a, 16), 0, KynthosUi.dp(a, 16), KynthosUi.dp(a, 96));
        FrameLayout root = (FrameLayout) content;
        root.addView(p, lp);
        new Handler(Looper.getMainLooper()).postDelayed(() -> root.removeView(p), CLOSE_AFTER_MS + 1_000);
    }
}
