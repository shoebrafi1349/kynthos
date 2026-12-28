package app.kynthos.home;

/**
 * Game controller keys on the TV home (round 19 "controller passthrough"; design system section 8). Outside
 * a stream the launcher reads a pad like the remote: the D-pad and A move and select, B is Back, Guide (the
 * Xbox or PS button) is Home and holding it is switch home, Start opens the quick menu. During a stream the
 * launcher is not in front, so the stream engine sees every button; the Home-key helper also steps aside for any
 * key that comes from a pad. Pure, unit tested (key codes and sources are plain ints).
 */
final class PadKeys {
    // KeyEvent.KEYCODE_* and InputDevice.SOURCE_* values, written out so this class needs no Android classes.
    private static final int KEYCODE_BACK = 4;
    private static final int KEYCODE_BUTTON_A = 96;
    private static final int KEYCODE_BUTTON_B = 97;
    private static final int KEYCODE_BUTTON_START = 108;
    private static final int KEYCODE_BUTTON_MODE = 110;
    private static final int KEYCODE_DPAD_CENTER = 23;
    private static final int SOURCE_GAMEPAD = 0x00000401;
    private static final int SOURCE_JOYSTICK = 0x01000010;

    /** What a pad key does on the home. */
    enum Action { NONE, HOME, QUICK_MENU }

    private PadKeys() {}

    /** True when the key event came from a game controller (a pad or a joystick). */
    static boolean isPadSource(int source) {
        return (source & SOURCE_GAMEPAD) == SOURCE_GAMEPAD || (source & SOURCE_JOYSTICK) == SOURCE_JOYSTICK;
    }

    /** The remote key a pad key stands for on the home: A is OK, B is Back, anything else stays as it is. */
    static int asRemoteKey(int keyCode) {
        if (keyCode == KEYCODE_BUTTON_A) return KEYCODE_DPAD_CENTER;
        if (keyCode == KEYCODE_BUTTON_B) return KEYCODE_BACK;
        return keyCode;
    }

    /** What a short press of this key does outside a stream: Guide goes Home, Start opens the quick menu. */
    static Action onPress(int keyCode) {
        if (keyCode == KEYCODE_BUTTON_MODE) return Action.HOME;
        if (keyCode == KEYCODE_BUTTON_START) return Action.QUICK_MENU;
        return Action.NONE;
    }

    /** A key counts as held once it has been down this long (the same half second as hold OK and hold Back). */
    static final long HOLD_MS = 500;

    /** True when a key pressed at {@code downTime} is still down at {@code eventTime} after the hold time. */
    static boolean isHold(long downTime, long eventTime) {
        return eventTime - downTime >= HOLD_MS;
    }

    static boolean isGuide(int keyCode) {
        return keyCode == KEYCODE_BUTTON_MODE;
    }
}
