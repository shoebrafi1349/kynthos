package app.kynthos.home;

import android.os.Handler;
import android.os.Looper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Where the touch controls' input goes: the gamepad state to the host's controller, keys and
 * mouse buttons to the PC, and macros played as timed key presses. It remembers what is held, so
 * {@link #releaseAll} can let go of everything when the controls hide or the stream pauses.
 */
final class TouchOutput implements TouchControl.Output {
    /** The host can drop a gamepad packet sent very soon after another, so the state is sent again shortly. */
    private static final long[] RETRANSMIT_MS = {25, 50, 75};

    private final StreamHost host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Handler macroHandler = new Handler(Looper.getMainLooper());
    private final PadState pad;
    private final Map<Short, Integer> keysDown = new HashMap<>();
    private final Map<Integer, Integer> mouseDown = new HashMap<>();
    private final Runnable resend = this::sendLast;

    private int lastButtons;
    private short lastLx, lastLy, lastRx, lastRy;
    private byte lastLt, lastRt;
    private boolean macroRunning;

    TouchOutput(StreamHost host) {
        this.host = host;
        this.pad = new PadState(this::report);
    }

    @Override
    public PadState pad() {
        return pad;
    }

    private void report(int buttons, short lx, short ly, short rx, short ry, byte lt, byte rt) {
        lastButtons = buttons;
        lastLx = lx;
        lastLy = ly;
        lastRx = rx;
        lastRy = ry;
        lastLt = lt;
        lastRt = rt;
        handler.removeCallbacks(resend);
        sendLast();
        for (long ms : RETRANSMIT_MS) handler.postDelayed(resend, ms);
    }

    private void sendLast() {
        host.reportPad(lastButtons, lastLx, lastLy, lastRx, lastRy, lastLt, lastRt);
    }

    @Override
    public void keyDown(short vk) {
        Integer n = keysDown.get(vk);
        keysDown.put(vk, n == null ? 1 : n + 1);
        if (n == null) host.sendKeyDown(vk);
    }

    @Override
    public void keyUp(short vk) {
        Integer n = keysDown.get(vk);
        if (n == null) return;
        if (n > 1) {
            keysDown.put(vk, n - 1);
            return;
        }
        keysDown.remove(vk);
        host.sendKeyUp(vk);
    }

    @Override
    public void mouse(int button, boolean down) {
        Integer n = mouseDown.get(button);
        if (down) {
            mouseDown.put(button, n == null ? 1 : n + 1);
            if (n == null) host.sendMouseButton(button, true);
        } else if (n != null) {
            if (n > 1) {
                mouseDown.put(button, n - 1);
            } else {
                mouseDown.remove(button);
                host.sendMouseButton(button, false);
            }
        }
    }

    @Override
    public void wheel(int clicks) {
        host.sendMouseScroll(clicks);
    }

    @Override
    public void macro(List<KynthosMacro.Step> steps) {
        if (macroRunning || steps.isEmpty()) return;
        macroRunning = true;
        List<KynthosMacro.Event> events = KynthosMacro.timeline(steps);
        for (KynthosMacro.Event e : events) {
            macroHandler.postDelayed(() -> {
                if (e.down) keyDown(e.key);
                else keyUp(e.key);
            }, e.atMs);
        }
        macroHandler.postDelayed(() -> macroRunning = false, KynthosMacro.totalMs(steps));
    }

    /** Lets go of every key, button, stick and trigger, and stops a macro half way. */
    void releaseAll() {
        macroHandler.removeCallbacksAndMessages(null);
        macroRunning = false;
        pad.releaseAll();
        for (Short vk : keysDown.keySet().toArray(new Short[0])) host.sendKeyUp(vk);
        keysDown.clear();
        for (Integer b : mouseDown.keySet().toArray(new Integer[0])) host.sendMouseButton(b, false);
        mouseDown.clear();
    }

    /** The stream is over: let go, and stop the retransmissions. */
    void end() {
        releaseAll();
        handler.removeCallbacksAndMessages(null);
    }
}
