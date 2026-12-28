package app.kynthos.home;

/**
 * Hold OK without a Menu button: decides, from the key's down and up times, whether one press
 * was a short press or a hold, and makes sure a hold opens exactly once. Pure, so it is unit
 * tested; HoldOk feeds it the real key events.
 */
final class LongPress {
    /** How long OK is held before the options open. */
    static final long HOLD_MS = 500;

    enum End { NONE, SHORT, HELD }

    private long downAt = -1;
    private boolean fired;

    /** The key went down. Auto-repeats of the same press are ignored. Returns true for the first. */
    boolean down(long now) {
        if (downAt >= 0) return false;
        downAt = now;
        fired = false;
        return true;
    }

    /** True once per press, the first time the hold time has passed. */
    boolean due(long now) {
        if (downAt < 0 || fired || now - downAt < HOLD_MS) return false;
        fired = true;
        return true;
    }

    /** The key went up: how the press ended. NONE when no press was seen (focus moved in mid-press). */
    End up() {
        if (downAt < 0) return End.NONE;
        End end = fired ? End.HELD : End.SHORT;
        downAt = -1;
        fired = false;
        return end;
    }

    /** Forgets the press (focus left the tile). */
    void cancel() {
        downAt = -1;
        fired = false;
    }

    static boolean isSelectKey(int keyCode) {
        return keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == android.view.KeyEvent.KEYCODE_ENTER
                || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER;
    }
}
