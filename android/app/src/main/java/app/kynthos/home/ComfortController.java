package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Applies the Look "Comfort" switches to the TV home screen, live: protect the
 * screen (a small move every 3 minutes, a dim after 45 quiet seconds), reduce
 * motion, safe margins and navigation sounds. The rules and numbers are in
 * KynthosComfort; this class only touches the views.
 */
final class ComfortController {
    private final Activity activity;
    private final KynthosLook look;
    private final TvUi ui;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AudioManager audio;

    /** The still parts of the home screen: the status line, clock and icons, and the button hints. */
    private View statusBar;
    private View hintsBox;
    private int[] statusBase;
    private int[] hintsBase;
    private int statusBaseWidth;

    private long lastKeyAt;
    /** When a remote key last went down (0 = never); only key presses, unlike {@link #lastKeyAt}. */
    private long lastPressAt;
    /** How long after a key press a focus change still counts as that press moving the focus. */
    static final long PRESS_WINDOW_MS = 600;
    private boolean running;
    private int shiftStep;

    private final Runnable shiftTick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            shiftStep++;
            applyShift();
            handler.postDelayed(this, KynthosComfort.SHIFT_EVERY_MS);
        }
    };

    private final Runnable dimTick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            applyDim();
            handler.postDelayed(this, KynthosComfort.dimCheckDelay(lastKeyAt, SystemClock.elapsedRealtime()));
        }
    };

    ComfortController(Activity activity, KynthosLook look, TvUi ui) {
        this.activity = activity;
        this.look = look;
        this.ui = ui;
        this.audio = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
    }

    /** Remembers where the still parts sit now, so the margins and the shift are measured from there. */
    void attach(View statusBar, View hintsBox) {
        this.statusBar = statusBar;
        this.hintsBox = hintsBox;
        FrameLayout.LayoutParams sp = (FrameLayout.LayoutParams) statusBar.getLayoutParams();
        statusBase = new int[]{sp.leftMargin, sp.topMargin, ui.screenW - sp.leftMargin - sp.width, 0};
        statusBaseWidth = sp.width;
        FrameLayout.LayoutParams hp = (FrameLayout.LayoutParams) hintsBox.getLayoutParams();
        hintsBase = new int[]{0, 0, hp.rightMargin, hp.bottomMargin};
        refresh();
    }

    void start() {
        running = true;
        lastKeyAt = SystemClock.elapsedRealtime();
        shiftStep = 0;
        handler.removeCallbacks(shiftTick);
        handler.removeCallbacks(dimTick);
        handler.postDelayed(shiftTick, KynthosComfort.SHIFT_EVERY_MS);
        handler.postDelayed(dimTick, KynthosComfort.IDLE_DIM_AFTER_MS);
        refresh();
    }

    void stop() {
        running = false;
        handler.removeCallbacks(shiftTick);
        handler.removeCallbacks(dimTick);
    }

    /** Any key press: the still parts come back to full brightness and the quiet timer starts again. */
    void onKey(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        lastKeyAt = SystemClock.elapsedRealtime();
        lastPressAt = lastKeyAt;
        if (look.protectScreen && statusBar != null && statusBar.getAlpha() != 1f) applyDim();
        if (running) {
            handler.removeCallbacks(dimTick);
            handler.postDelayed(dimTick, KynthosComfort.IDLE_DIM_AFTER_MS);
        }
    }

    /** The Look changed: apply every Comfort switch to what is on screen. */
    void refresh() {
        TvMotion.reduced = KynthosComfort.reduceMotion(look.reduceMotion, animatorScale());
        applyMargins();
        applyShift();
        applyDim();
    }

    private float animatorScale() {
        return Settings.Global.getFloat(activity.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
    }

    private void applyShift() {
        if (statusBar == null) return;
        int[] s = look.protectScreen ? KynthosComfort.shiftFor(shiftStep) : new int[]{0, 0};
        statusBar.setTranslationX(s[0]);
        statusBar.setTranslationY(s[1]);
        hintsBox.setTranslationX(s[0]);
        hintsBox.setTranslationY(s[1]);
    }

    private void applyDim() {
        if (statusBar == null) return;
        float a = KynthosComfort.stillAlpha(look.protectScreen, lastKeyAt, SystemClock.elapsedRealtime());
        statusBar.animate().cancel();
        statusBar.animate().alpha(a).setDuration(a < 1f ? 1500 : 150).start();
    }

    /**
     * Safe margins. The games block and the rows already start 4 percent in
     * from the left and right, which is inside the interactive margin, so they
     * are never moved. The status line (it holds text) and the button hints
     * are brought in to 5 percent from each edge when the switch is on; with
     * it off they go back to the places the layout gave them.
     */
    private void applyMargins() {
        if (statusBar == null) return;
        int[] sg = KynthosComfort.edgeGaps(look.safeMargins, ui.screenW, ui.screenH, true, statusBase);
        FrameLayout.LayoutParams sp = (FrameLayout.LayoutParams) statusBar.getLayoutParams();
        sp.leftMargin = sg[0];
        sp.topMargin = sg[1];
        sp.width = ui.screenW - sg[0] - sg[2];
        statusBar.setLayoutParams(sp);
        int[] hg = KynthosComfort.edgeGaps(look.safeMargins, ui.screenW, ui.screenH, true, hintsBase);
        FrameLayout.LayoutParams hp = (FrameLayout.LayoutParams) hintsBox.getLayoutParams();
        hp.rightMargin = hg[2];
        hp.bottomMargin = hg[3];
        hintsBox.setLayoutParams(hp);
    }

    // ---------------------------------------------------------------- Navigation sounds

    /** A soft tick when the focus moves to another card or button. */
    void onFocusMoved(View was, View now) {
        if (was == null || now == null || was == now) return;
        // The home rebuilds itself (a new song, a wall push, a row refresh) and the focus moves with no key pressed:
        // that ticked on its own every few seconds (2026-11-15). Only a move that follows a press makes a sound.
        if (!followsPress(lastPressAt, SystemClock.elapsedRealtime())) return;
        play(AudioManager.FX_FOCUS_NAVIGATION_DOWN);
    }

    /** True when a focus move at {@code nowMs} comes from the key pressed at {@code pressAtMs}. Pure. */
    static boolean followsPress(long pressAtMs, long nowMs) {
        return pressAtMs > 0 && nowMs >= pressAtMs && nowMs - pressAtMs <= PRESS_WINDOW_MS;
    }

    /** A bump when an arrow has nowhere further to go (the end of a row). True when that was the case. */
    boolean onEdge(KeyEvent e, View before, View after) {
        if (e.getAction() != KeyEvent.ACTION_DOWN || before == null || before != after) return false;
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
                || k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
            play(AudioManager.FX_KEYPRESS_INVALID);
            return true;
        }
        return false;
    }

    /** A confirm sound when a game or app starts. */
    void onConfirm() {
        play(AudioManager.FX_KEYPRESS_RETURN);
    }

    /** AudioManager only plays these when the TV's own "sound effects" setting is on, so the system's choice wins. */
    private void play(int effect) {
        if (!look.navSounds || audio == null) return;
        audio.playSoundEffect(effect);
    }
}
