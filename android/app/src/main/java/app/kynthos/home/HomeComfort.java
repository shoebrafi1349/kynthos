package app.kynthos.home;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Round 55: the Look's Comfort switches on the two homes. Safe margins pull everything on a home in from the edges
 * (the background stays full screen); Protect the screen dims the Family home's clock and key hints to half after
 * two quiet minutes and moves them a few pixels every few minutes. Any key brings them back.
 */
final class HomeComfort {
    /** Extra inset on every side when Safe margins is on, in cq (the page's 2.8). */
    static final float SAFE_INSET_CQ = FamilyLayout.SAFE_INSET_CQ;
    static final long IDLE_MS = 120_000L;
    static final float DIMMED_ALPHA = 0.5f;

    private final Activity activity;
    private final HomeHost host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private View[] still = new View[0];
    private long lastKeyAt;
    private int shiftStep;
    private boolean running;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            long now = SystemClock.elapsedRealtime();
            shiftStep = KynthosComfort.shiftStepAt(now - startedAt);
            apply();
            handler.postDelayed(this, quietCheckDelay(now));
        }
    };
    private long startedAt;

    HomeComfort(HomeHost host) {
        this.host = host;
        this.activity = host.activity();
    }

    /** The parts that burn in: the clock and the key hints. */
    void setStill(View... views) {
        still = views;
    }

    /** Pad the stage by the safe inset (or not); {@code bleed} views stay full screen by growing back out. */
    void applySafe(ViewGroup stage, View... bleed) {
        int inset = host.ui().cq(FamilyLayout.safeInsetCq(host.look().safeMargins));
        stage.setPadding(inset, inset, inset, inset);
        // The bleed views reach back into the padding; without this the stage clips them and the background
        // shows a black frame instead of filling the screen (seen on the TV 2026-11-13).
        stage.setClipToPadding(false);
        stage.setClipChildren(false);
        for (View v : bleed) {
            if (v == null || !(v.getLayoutParams() instanceof FrameLayout.LayoutParams)) continue;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
            lp.setMargins(-inset, -inset, -inset, -inset);
            v.setLayoutParams(lp);
        }
    }

    void start() {
        running = true;
        startedAt = SystemClock.elapsedRealtime();
        lastKeyAt = startedAt;
        shiftStep = 0;
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, quietCheckDelay(startedAt));
        apply();
    }

    void stop() {
        running = false;
        handler.removeCallbacks(tick);
    }

    void onKey(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        lastKeyAt = SystemClock.elapsedRealtime();
        apply();
        if (running) {
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, quietCheckDelay(lastKeyAt));
        }
    }

    /** The switches changed: draw the home the way they say. */
    void refresh() {
        apply();
    }

    private long quietCheckDelay(long now) {
        return Math.max(1_000L, Math.min(IDLE_MS - (now - lastKeyAt), KynthosComfort.SHIFT_EVERY_MS));
    }

    private void apply() {
        boolean protect = host.look().protectScreen;
        boolean dim = protect && SystemClock.elapsedRealtime() - lastKeyAt >= IDLE_MS;
        int[] s = protect ? KynthosComfort.shiftFor(shiftStep) : new int[]{0, 0};
        for (View v : still) {
            if (v == null) continue;
            v.setTranslationX(s[0]);
            v.setTranslationY(s[1]);
            v.animate().cancel();
            v.animate().alpha(dim ? DIMMED_ALPHA : 1f).setDuration(dim ? 1500 : 150).start();
        }
    }
}
