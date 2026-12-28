package app.kynthos.home;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/**
 * Touch handling of the TV remote (round 62): press depth, hold, repeat, swipe steps and the OK
 * thumbstick. Sends keys through {@link Host}; the feel goes through {@link RemoteFeel}.
 */
final class RemoteTouch {
    /** What the remote screen does with a key. */
    interface Host {
        void send(TvRemote.Key key);

        /** The user held OK or Home until it counted: key down (a long press on the TV). */
        void holdDown(TvRemote.Key key);

        /** The finger lifted after a hold: key up. */
        void holdUp(TvRemote.Key key);

        /** The TV's volume as {level, max}, or null when it has not said (for the double tick at 0 and at the top). */
        default int[] volume() {
            return null;
        }
    }

    private static final float PRESSED_SCALE = 0.93f;
    private static final long SPRING_MS = 180;

    private final RemoteFeel feel;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());

    RemoteTouch(RemoteFeel feel, Host host) {
        this.feel = feel;
        this.host = host;
    }

    private static RemoteFeel.Kind kindOf(TvRemote.Key key) {
        switch (key) {
            case OK: return RemoteFeel.Kind.CLICK;
            case UP: case DOWN: case LEFT: case RIGHT: return RemoteFeel.Kind.TICK;
            case POWER: return RemoteFeel.Kind.THUD;
            default: return RemoteFeel.Kind.SOFT;
        }
    }

    private static boolean repeats(TvRemote.Key key) {
        switch (key) {
            case UP: case DOWN: case LEFT: case RIGHT: case VOLUME_UP: case VOLUME_DOWN: return true;
            default: return false;
        }
    }

    private void sink(View v, boolean down) {
        v.animate().scaleX(down ? PRESSED_SCALE : 1f).scaleY(down ? PRESSED_SCALE : 1f)
                .setDuration(down ? 60 : 110).start();
    }

    /** A key that sends on press, repeats while held (arrows, volume) and sinks under the finger. */
    @SuppressLint("ClickableViewAccessibility")
    void bindKey(View v, TvRemote.Key key) {
        final boolean canHold = key == TvRemote.Key.HOME;
        final boolean[] held = {false};
        final Runnable[] rep = new Runnable[1];
        final Runnable holdTask = () -> {
            held[0] = true;
            feel.play(v, RemoteFeel.Kind.THUD);
            host.holdDown(key);
        };
        rep[0] = () -> {
            send(v, key);
            handler.postDelayed(rep[0], RemoteFeelLogic.REPEAT_MS);
        };
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true); // a scrolling tab
                    held[0] = false;
                    sink(v, true);
                    if (canHold) {
                        feel.play(v, RemoteFeel.Kind.LOWTICK);
                        KynthosHoldRing.start(v, RemoteFeelLogic.HOLD_MS);
                        handler.postDelayed(holdTask, RemoteFeelLogic.HOLD_MS);
                    } else {
                        send(v, key);
                        if (repeats(key)) handler.postDelayed(rep[0], RemoteFeelLogic.REPEAT_FIRST_MS);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (canHold) KynthosHoldRing.stop(v);
                    if (canHold && held[0]) host.holdUp(key);
                    if (canHold && !held[0]) {
                        handler.removeCallbacks(holdTask);
                        send(v, key);
                    }
                    handler.removeCallbacks(rep[0]);
                    sink(v, false);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (canHold) KynthosHoldRing.stop(v);
                    if (canHold && held[0]) host.holdUp(key);
                    handler.removeCallbacks(holdTask);
                    handler.removeCallbacks(rep[0]);
                    sink(v, false);
                    return true;
                default:
                    return true;
            }
        });
        v.setOnClickListener(c -> { /* accessibility click: send once */
            if (!c.isPressed()) send(c, key);
        });
    }

    private void send(View v, TvRemote.Key key) {
        boolean volume = key == TvRemote.Key.VOLUME_UP || key == TvRemote.Key.VOLUME_DOWN;
        boolean atLimit = volume && RemoteFeelLogic.volumeAtLimit(key == TvRemote.Key.VOLUME_UP, host.volume());
        feel.play(v, atLimit ? RemoteFeel.Kind.DOUBLE : kindOf(key));
        host.send(key);
    }

    /**
     * OK as a thumbstick: a tap is OK, holding still is options, pressing and dragging steers the TV's focus.
     * It sends nothing on release after a drag, and springs back to the middle.
     */
    @SuppressLint("ClickableViewAccessibility")
    void bindOkStick(View ok) {
        final float density = ok.getResources().getDisplayMetrics().density;
        final float dead = RemoteFeelLogic.STICK_DEAD_DP * density;
        final float max = RemoteFeelLogic.STICK_MAX_DP * density;
        final float[] start = new float[2];
        final int[] mode = {0}; // 0 idle, 1 press, 2 held, 3 stick
        final TvRemote.Key[] dir = {null};
        final float[] pull = {0f};
        final Runnable[] step = new Runnable[1];
        final Runnable holdTask = () -> {
            if (mode[0] != 1) return;
            mode[0] = 2;
            feel.play(ok, RemoteFeel.Kind.THUD);
            host.holdDown(TvRemote.Key.OK);
        };
        step[0] = () -> {
            if (dir[0] == null) return;
            stepKey(ok, dir[0]);
            handler.postDelayed(step[0], RemoteFeelLogic.stickRepeatMs(pull[0]));
        };
        ok.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true); // a scrolling tab
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    mode[0] = 1;
                    dir[0] = null;
                    sink(ok, true);
                    feel.play(ok, RemoteFeel.Kind.LOWTICK);
                    KynthosHoldRing.start(ok, RemoteFeelLogic.HOLD_MS);
                    handler.postDelayed(holdTask, RemoteFeelLogic.HOLD_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    onStickMove(ok, e, start, mode, dir, pull, dead, max, step, holdTask);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(holdTask);
                    handler.removeCallbacks(step[0]);
                    KynthosHoldRing.stop(ok);
                    if (mode[0] == 2) host.holdUp(TvRemote.Key.OK);
                    if (mode[0] == 1 && e.getActionMasked() == MotionEvent.ACTION_UP) send(ok, TvRemote.Key.OK);
                    if (mode[0] == 3) feel.play(ok, RemoteFeel.Kind.SOFT); // let go: nothing is sent
                    mode[0] = 0;
                    dir[0] = null;
                    ok.animate().translationX(0).translationY(0).scaleX(1f).scaleY(1f)
                            .setDuration(SPRING_MS).setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
                    return true;
                default:
                    return true;
            }
        });
    }

    private void onStickMove(View ok, MotionEvent e, float[] start, int[] mode, TvRemote.Key[] dir, float[] pull,
                             float dead, float max, Runnable[] step, Runnable holdTask) {
        if (mode[0] == 0 || mode[0] == 2) return;
        float dx = e.getRawX() - start[0];
        float dy = e.getRawY() - start[1];
        if (mode[0] == 1) {
            if (!RemoteFeelLogic.outsideDeadZone(dx, dy, dead)) return;
            mode[0] = 3;
            handler.removeCallbacks(holdTask);
            KynthosHoldRing.stop(ok);
            feel.play(ok, RemoteFeel.Kind.CLICK); // it grabs
        }
        float dist = (float) Math.hypot(dx, dy);
        float k = dist == 0 ? 0 : Math.min(dist, max) / dist;
        ok.setTranslationX(dx * k);
        ok.setTranslationY(dy * k);
        pull[0] = RemoteFeelLogic.pull(dx, dy, max);
        TvRemote.Key nd = RemoteFeelLogic.direction(dx, dy);
        if (nd != dir[0]) {
            dir[0] = nd;
            handler.removeCallbacks(step[0]);
            stepKey(ok, nd);
            handler.postDelayed(step[0], 380);
        }
    }

    private void stepKey(View v, TvRemote.Key key) {
        if (feel.swipeTicks()) feel.play(v, RemoteFeel.Kind.TICK);
        host.send(key);
    }

    /** Swiping on the pad body: one D-pad press per step of finger travel, a tick for each. A tap is OK. */
    @SuppressLint("ClickableViewAccessibility")
    void bindSwipe(View pad) {
        final float step = RemoteFeelLogic.SWIPE_STEP_DP * pad.getResources().getDisplayMetrics().density;
        final float slop = 12 * pad.getResources().getDisplayMetrics().density;
        final float[] o = new float[4]; // start x, start y, accumulated x, accumulated y
        final boolean[] moved = {false};
        pad.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true); // a scrolling tab
                    o[0] = e.getX();
                    o[1] = e.getY();
                    o[2] = 0;
                    o[3] = 0;
                    moved[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    swipeMove(v, e, o, moved, step, slop);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0]) send(v, TvRemote.Key.OK);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void swipeMove(View v, MotionEvent e, float[] o, boolean[] moved, float step, float slop) {
        float dx = e.getX() - o[0];
        float dy = e.getY() - o[1];
        if (!moved[0] && Math.hypot(dx, dy) < slop) return;
        moved[0] = true;
        boolean horizontal = Math.abs(dx) > Math.abs(dy);
        int axis = horizontal ? 2 : 3;
        float travel = horizontal ? dx : dy;
        while (Math.abs(travel - o[axis]) >= step) {
            boolean forward = travel > o[axis];
            o[axis] += forward ? step : -step;
            TvRemote.Key k = horizontal ? (forward ? TvRemote.Key.RIGHT : TvRemote.Key.LEFT)
                    : (forward ? TvRemote.Key.DOWN : TvRemote.Key.UP);
            stepKey(v, k);
        }
    }
}
