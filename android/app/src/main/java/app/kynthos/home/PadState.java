package app.kynthos.home;

import java.util.HashMap;
import java.util.Map;

/**
 * The state of the touch gamepad as the host wants it: which buttons are down, both sticks and
 * both triggers. Many controls feed one state, so a button held by two controls stays down until
 * both let go. Every change is reported through the {@link Sink}.
 */
final class PadState {
    interface Sink {
        void report(int buttons, short leftX, short leftY, short rightX, short rightY, byte leftTrigger, byte rightTrigger);
    }

    static final byte TRIGGER_FULL = (byte) 0xFF;

    private final Sink sink;
    private final Map<Integer, Integer> held = new HashMap<>();
    private int dpad;
    private short lx;
    private short ly;
    private short rx;
    private short ry;
    private byte lt;
    private byte rt;

    PadState(Sink sink) {
        this.sink = sink;
    }

    void press(int flag) {
        Integer n = held.get(flag);
        held.put(flag, n == null ? 1 : n + 1);
        send();
    }

    void release(int flag) {
        Integer n = held.get(flag);
        if (n == null) return;
        if (n <= 1) held.remove(flag);
        else held.put(flag, n - 1);
        send();
    }

    /** The d-pad's directions (TouchGeometry.dpad); they are separate from the buttons so a slide between directions cannot stick one. */
    void setDpad(int flags) {
        if (flags == dpad) return;
        dpad = flags;
        send();
    }

    void setStick(int side, float x, float y) {
        short sx = TouchGeometry.toAxis(x);
        short sy = TouchGeometry.toAxis(y);
        if (side == TouchElement.LEFT) {
            if (sx == lx && sy == ly) return;
            lx = sx;
            ly = sy;
        } else {
            if (sx == rx && sy == ry) return;
            rx = sx;
            ry = sy;
        }
        send();
    }

    void setTrigger(int side, boolean down) {
        byte v = down ? TRIGGER_FULL : 0;
        if (side == TouchElement.LEFT) {
            if (lt == v) return;
            lt = v;
        } else {
            if (rt == v) return;
            rt = v;
        }
        send();
    }

    /** Everything up and centred, reported once; used when the controls hide or the stream pauses. */
    void releaseAll() {
        boolean any = !held.isEmpty() || dpad != 0 || lx != 0 || ly != 0 || rx != 0 || ry != 0 || lt != 0 || rt != 0;
        held.clear();
        dpad = 0;
        lx = ly = rx = ry = 0;
        lt = rt = 0;
        if (any) send();
    }

    int buttons() {
        int map = dpad;
        for (int flag : held.keySet()) map |= flag;
        return map;
    }

    private void send() {
        sink.report(buttons(), lx, ly, rx, ry, lt, rt);
    }
}
