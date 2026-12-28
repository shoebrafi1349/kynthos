package app.kynthos.home;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

/**
 * Holding the remote's Input button switches the TV to HDMI 1 (back to Kynthos while it is on HDMI); a short press stays the TV's own input list.
 * The down is never consumed, so a quick press is fully stock. A timer decides the hold (this remote's device does
 * not send key repeats to the accessibility filter). When it fires, the switch runs and the release is consumed so
 * the TV does not also open its list on release. One instance per place that sees keys; the shared claim makes the
 * Home key service and the launcher screen switch only once between them.
 */
final class InputHold {
    private static final String TAG = "InputKey";
    private static final RemoteButtons.Claim CLAIM = new RemoteButtons.Claim();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final String who;
    private final Runnable onHold;
    private boolean pending;
    private boolean fired;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!pending) return;
            pending = false;
            fired = true;
            Log.i(TAG, who + ": held " + RemoteButtons.INPUT_HOLD_MS + " ms, switching input");
            try {
                onHold.run();
            } catch (RuntimeException ex) {
                Log.w(TAG, "switch failed: " + ex.getClass().getSimpleName());
            }
        }
    };

    InputHold(String who, Runnable onHold) {
        this.who = who;
        this.onHold = onHold;
    }

    /** True when the event was the Input button and is consumed (the release of a hold, and repeats after it). */
    boolean onKey(KeyEvent e) {
        if (!RemoteButtons.isInputButton(e.getKeyCode(), e.getScanCode())) return false;
        int action = e.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() > 0) return fired;
            if (!CLAIM.claim(e.getDownTime(), who)) {
                Log.i(TAG, who + ": down left to the other handler key=" + e.getKeyCode() + " scan=" + e.getScanCode());
                return false;
            }
            cancel();
            pending = true;
            handler.postDelayed(tick, RemoteButtons.INPUT_HOLD_MS);
            Log.i(TAG, who + ": down key=" + e.getKeyCode() + " scan=" + e.getScanCode() + " device="
                    + (e.getDevice() == null ? "?" : e.getDevice().getName()) + " (passed on, timer started)");
            return false;
        }
        if (action == KeyEvent.ACTION_UP) {
            boolean consume = fired;
            Log.i(TAG, who + ": up key=" + e.getKeyCode() + " scan=" + e.getScanCode()
                    + (consume ? " (end of a hold, consumed)" : pending ? " (short press, let through)" : ""));
            cancel();
            return consume;
        }
        return false;
    }

    void cancel() {
        handler.removeCallbacks(tick);
        pending = false;
        fired = false;
    }
}
