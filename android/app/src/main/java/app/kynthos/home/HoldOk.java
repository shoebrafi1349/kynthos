package app.kynthos.home;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

/**
 * Hold OK on a home tile opens its options. Call {@link #handle} first thing in a tile's key
 * listener: it takes the OK key (a short press still clicks the tile, on key up, as before; a
 * hold of about half a second runs {@code onHold} once) and leaves every other key alone.
 */
final class HoldOk {
    private final LongPress gate = new LongPress();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pending;

    boolean handle(View v, int code, KeyEvent e, Runnable onHold) {
        if (!LongPress.isSelectKey(code)) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            // The options took the focus while OK was still held, so its release never came here: start over.
            if (e.getRepeatCount() == 0) {
                clearTimer();
                gate.cancel();
            }
            if (gate.down(SystemClock.uptimeMillis())) {
                pending = () -> fire(onHold);
                handler.postDelayed(pending, LongPress.HOLD_MS);
            } else {
                fire(onHold); // an auto-repeat that arrives late still counts, once
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            clearTimer();
            if (gate.up() == LongPress.End.SHORT) v.performClick();
            return true;
        }
        return false;
    }

    private void fire(Runnable onHold) {
        if (!gate.due(SystemClock.uptimeMillis())) return;
        clearTimer();
        onHold.run();
    }

    private void clearTimer() {
        if (pending != null) handler.removeCallbacks(pending);
        pending = null;
    }
}
