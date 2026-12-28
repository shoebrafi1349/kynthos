package app.kynthos.home;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * The pre-flight drawer on the Games home (round 26, D): when Play is pressed it shows the PC, the ping
 * and the quality step the stream will use, then lets the play go. It only reads: one GET /status timed
 * on the TV for the ping, and the TV's own plan (StreamProfile.startStep) for the step. It starts
 * nothing itself; {@code go} is the launcher's normal play, run once the answer is in (or after
 * {@link #WAIT_MS}). Back cancels until {@code go} has run. The wake and failure pills stay HomeWake's.
 */
final class PreflightDrawer {
    /** The play goes after the ask answers, or this long, whichever comes first. */
    static final long WAIT_MS = 1500L;
    /** The answer stays readable this long before the play starts. */
    private static final long READ_MS = 600L;
    /** After the play started, the drawer stays this long (the stream is connecting), then goes. */
    private static final long LINGER_MS = 2500L;
    private static final float WIDTH_CQ = 30f;

    /** What the one ask found. */
    private static final class Probe {
        final boolean hostUp;
        final long pingMs;

        Probe(boolean hostUp, long pingMs) {
            this.hostUp = hostUp;
            this.pingMs = pingMs;
        }
    }

    private final HomeHost host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout layer;
    private LinearLayout chips;
    private Runnable pendingGo;
    private boolean launched;
    private boolean showing;

    PreflightDrawer(HomeHost host) {
        this.host = host;
    }

    boolean isShowing() {
        return showing;
    }

    /** Shows the drawer for {@code game} and runs {@code go} when it is time. A second call while showing does nothing. */
    void show(KynthosApi.LibraryEntry game, Runnable go) {
        if (showing) return;
        showing = true;
        launched = false;
        TvUi ui = host.ui();
        layer = new FrameLayout(host.activity());
        layer.setFocusable(false);
        layer.setElevation(ui.cq(30));
        LinearLayout panel = host.kit().drawer(layer, HomeText.preflightKick(host.pcName()), WIDTH_CQ);
        String title = KynthosLaunch.cleanName(game);
        panel.addView(ui.text(title, TvTokens.ROW_LABEL_CQ, TvUi.TEXT, KynthosUi.Weight.MEDIUM, 2));
        chips = new LinearLayout(host.activity());
        chips.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = ui.cq(0.9f);
        panel.addView(chips, cp);
        TextView cancel = ui.info("Back to cancel", TvTokens.INFO_MIN_CQ, TvUi.MUTED, KynthosUi.Weight.REGULAR, 1);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        xp.topMargin = ui.cq(1.1f);
        panel.addView(cancel, xp);
        host.root().addView(layer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        KynthosLayers.of(host.root()).block(layer); // N5
        drawChips(true, HomeText.PING_PENDING);

        pendingGo = () -> start(go);
        handler.postDelayed(pendingGo, WAIT_MS);
        measure(go);
    }

    /** Back: cancels the play if it has not started. True when the press was used. */
    boolean cancel() {
        if (!showing || launched) return false;
        handler.removeCallbacksAndMessages(null);
        pendingGo = null;
        remove();
        return true;
    }

    /** Home stopped or a stream took over: the drawer goes, whatever it was doing. */
    void dismiss() {
        handler.removeCallbacksAndMessages(null);
        pendingGo = null;
        remove();
    }

    // ---------------------------------------------------------------- Reading

    private void measure(Runnable go) {
        KynthosConfig config = KynthosConfig.load(host.activity());
        if (config == null) return;
        KynthosApi quick = KynthosApi.quick(config);
        KynthosTasks.runQuiet(host.activity(), () -> {
            long t0 = SystemClock.elapsedRealtime();
            KynthosApi.Status s = quick.status();
            long ms = SystemClock.elapsedRealtime() - t0;
            return new Probe(s != null && s.apollo_reachable, ms);
        }, p -> {
            if (!showing || launched || pendingGo == null) return;
            drawChips(p.hostUp, p.pingMs);
            handler.removeCallbacks(pendingGo);
            pendingGo = () -> start(go);
            handler.postDelayed(pendingGo, READ_MS);
        }, () -> {
            if (!showing || launched) return;
            drawChips(false, HomeText.PING_FAILED);
        });
    }

    private void drawChips(boolean hostUp, long pingMs) {
        if (chips == null) return;
        chips.removeAllViews();
        List<String> texts = HomeText.preflightChips(hostUp, pingMs, plannedStep());
        for (int i = 0; i < texts.size(); i++) {
            TextView chip = i == 0 && hostUp ? host.kit().statPill(texts.get(i), TvUi.OK) : host.kit().pill(texts.get(i), TvUi.TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(host.ui().cq(0.7f));
            chips.addView(chip, lp);
        }
    }

    private StreamPlan.Step plannedStep() {
        try {
            return StreamProfile.startStep(host.activity());
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- Going

    private void start(Runnable go) {
        if (!showing || launched) return;
        launched = true;
        pendingGo = null;
        go.run();
        handler.postDelayed(this::remove, LINGER_MS);
    }

    private void remove() {
        showing = false;
        if (layer != null && layer.getParent() instanceof FrameLayout) KynthosLayers.of((FrameLayout) layer.getParent()).release(layer);
        if (layer != null && layer.getParent() instanceof ViewGroup) ((ViewGroup) layer.getParent()).removeView(layer);
        layer = null;
        chips = null;
    }
}
