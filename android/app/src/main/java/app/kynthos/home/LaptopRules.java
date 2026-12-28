package app.kynthos.home;

/**
 * The safety rules of the laptop screen and built-in keyboard switches (round 49, Settings > Laptop).
 * The rule: the laptop is never left with no screen and no keyboard. The PC checks the same rules
 * again before it acts. Pure logic, so it is unit tested on the laptop.
 */
final class LaptopRules {
    static final String MSG_BOTH_OFF = "The laptop would have no screen and no keyboard. Turn one back on first. "
            + "If you are ever stuck: Ctrl+Alt+Shift+L on a Bluetooth keyboard brings the screen back.";
    static final String MSG_NO_BLUETOOTH = "No Bluetooth keyboard is connected, so the built-in one has to stay on.";
    static final String MSG_KEYBOARD_RESTART = "Needs the PC to restart once. You can undo it from this phone.";

    private LaptopRules() {}

    /** What the PC says about the laptop. */
    static final class State {
        final boolean screenOn;
        final boolean keyboardOn;
        final boolean bluetoothKeyboard;

        State(boolean screenOn, boolean keyboardOn, boolean bluetoothKeyboard) {
            this.screenOn = screenOn;
            this.keyboardOn = keyboardOn;
            this.bluetoothKeyboard = bluetoothKeyboard;
        }
    }

    /** The screen may go off only while the built-in keyboard is on. */
    static boolean canTurnScreenOff(State s) {
        return s.keyboardOn;
    }

    /** The keyboard may go off only while the screen is on and a Bluetooth keyboard is connected. */
    static boolean canTurnKeyboardOff(State s) {
        return s.screenOn && s.bluetoothKeyboard;
    }

    /** The switch that is the last one on is locked, so both can never be off. */
    static boolean screenLocked(State s) {
        return s.screenOn && !s.keyboardOn;
    }

    static boolean keyboardLocked(State s) {
        return s.keyboardOn && !s.screenOn;
    }

    /** Why a switch cannot be turned off, or null when it can. */
    static String screenOffBlock(State s) {
        return canTurnScreenOff(s) ? null : MSG_BOTH_OFF;
    }

    static String keyboardOffBlock(State s) {
        if (!s.screenOn) return MSG_BOTH_OFF;
        return s.bluetoothKeyboard ? null : MSG_NO_BLUETOOTH;
    }

    /** The small status chip under a switch. */
    static String chip(boolean on, boolean locked, boolean bluetoothKeyboard, boolean isKeyboard) {
        if (locked) return on ? "ON · LOCKED WHILE THE OTHER IS OFF" : "OFF · THE OTHER MUST STAY ON";
        String base = on ? "ON NOW" : "OFF NOW";
        return isKeyboard && bluetoothKeyboard ? base + " · BLUETOOTH KEYBOARD FOUND" : base;
    }
}
