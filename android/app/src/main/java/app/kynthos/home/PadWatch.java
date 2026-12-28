package app.kynthos.home;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Watches for a real game controller connecting or disconnecting (round 24). It uses the same test
 * the stream screen uses (TouchAutoHide.hasController over TouchDeviceWatch.snapshot), so a TV
 * remote or an on-screen pad never counts. A disconnect is reported only after
 * {@link PadMode#DISCONNECT_GRACE_MS}, so a pad that sleeps and wakes does not flip the screen.
 */
final class PadWatch implements InputManager.InputDeviceListener {
    interface Listener {
        /** The first controller connected (true) or the last one is really gone (false). Main thread. */
        void changed(boolean connected);
    }

    private final InputManager manager;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;
    private boolean connected;
    private long goneSince;
    private final Runnable settle = this::settle;

    PadWatch(Context c, Listener listener) {
        this.manager = (InputManager) c.getSystemService(Context.INPUT_SERVICE);
        this.listener = listener;
    }

    boolean isConnected() {
        return connected;
    }

    /** Starts listening and reports the state right now, without the grace (the screen was away). */
    void start() {
        if (started || manager == null) return;
        started = true;
        manager.registerInputDeviceListener(this, handler);
        boolean now = present();
        if (now != connected) {
            connected = now;
            listener.changed(now);
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        manager.unregisterInputDeviceListener(this);
        handler.removeCallbacks(settle);
    }

    private static boolean present() {
        return TouchAutoHide.hasController(TouchDeviceWatch.snapshot());
    }

    private void evaluate() {
        if (present()) {
            handler.removeCallbacks(settle);
            if (!connected) {
                connected = true;
                listener.changed(true);
            }
        } else if (connected) {
            goneSince = SystemClock.elapsedRealtime();
            handler.removeCallbacks(settle);
            handler.postDelayed(settle, PadMode.DISCONNECT_GRACE_MS);
        }
    }

    private void settle() {
        if (!connected || present()) return;
        if (!PadMode.disconnectSettled(SystemClock.elapsedRealtime(), goneSince)) {
            handler.postDelayed(settle, PadMode.DISCONNECT_GRACE_MS);
            return;
        }
        connected = false;
        listener.changed(false);
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        evaluate();
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        evaluate();
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {
        evaluate();
    }
}
