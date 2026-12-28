package app.kynthos.home;

/**
 * Pure logic state machine and mapping helper for Kynthos mouse mode cycling,
 * badges, names, descriptions, and display constraints.
 */
public final class MouseModeLogic {

    // Kynthos mouse mode indices
    public static final int MODE_MULTI_TOUCH = 0;
    public static final int MODE_ABSOLUTE_TOUCH = 1;
    public static final int MODE_TRACKPAD_NATURAL = 2;
    public static final int MODE_TRACKPAD_GAMING = 3;
    public static final int MODE_DISABLED = 4;
    public static final int MODE_ABSOLUTE_TOUCH_SWAPPED = 5;

    public static final int DEFAULT_MODE_NORMAL = MODE_MULTI_TOUCH;
    public static final int DEFAULT_MODE_EXTERNAL = MODE_TRACKPAD_NATURAL;

    // Glyphs and styling
    public static final String GLYPH = "🖱";
    public static final String ICON_NAME = "mouse";
    public static final int ACCENT_COLOR = 0xFF7DD3FC; // #7dd3fc

    private MouseModeLogic() {}

    /**
     * Advances to the next mouse mode in the cycle order.
     * Normal display order: 2 -> 3 -> 1 -> 0 -> 4 -> 2.
     * External display order: 2 -> 3 -> 4 -> 2 (Modes 1 and 0 are skipped).
     * Legacy Mode 5 advances to Mode 0.
     * Corrupt inputs fall back cleanly without throwing exceptions.
     */
    public static int nextMode(int currentMode, boolean isExternal) {
        if (isExternal) {
            switch (currentMode) {
                case MODE_TRACKPAD_NATURAL:
                    return MODE_TRACKPAD_GAMING;
                case MODE_TRACKPAD_GAMING:
                    return MODE_DISABLED;
                case MODE_DISABLED:
                    return MODE_TRACKPAD_NATURAL;
                default:
                    // Any unallowed mode (1, 0, 5) or corrupt input falls back to 2
                    return MODE_TRACKPAD_NATURAL;
            }
        } else {
            switch (currentMode) {
                case MODE_TRACKPAD_NATURAL:
                    return MODE_TRACKPAD_GAMING;
                case MODE_TRACKPAD_GAMING:
                    return MODE_ABSOLUTE_TOUCH;
                case MODE_ABSOLUTE_TOUCH:
                    return MODE_MULTI_TOUCH;
                case MODE_MULTI_TOUCH:
                    return MODE_DISABLED;
                case MODE_DISABLED:
                    return MODE_TRACKPAD_NATURAL;
                case MODE_ABSOLUTE_TOUCH_SWAPPED:
                    return MODE_MULTI_TOUCH;
                default:
                    // Corrupt input falls back cleanly to natural trackpad
                    return MODE_TRACKPAD_NATURAL;
            }
        }
    }

    public static int nextMode(int currentMode) {
        return nextMode(currentMode, false);
    }

    /**
     * Maps a mouse mode to its 0-based cycle index.
     * 2 -> 0, 3 -> 1, 1 -> 2, 0 -> 3, 4 -> 4.
     * Mode 5 maps to 2.
     */
    public static int cycleIndex(int mode) {
        switch (mode) {
            case MODE_TRACKPAD_NATURAL:
                return 0;
            case MODE_TRACKPAD_GAMING:
                return 1;
            case MODE_ABSOLUTE_TOUCH:
            case MODE_ABSOLUTE_TOUCH_SWAPPED:
                return 2;
            case MODE_MULTI_TOUCH:
                return 3;
            case MODE_DISABLED:
                return 4;
            default:
                return 0;
        }
    }

    /**
     * Maps a mouse mode to its display badge number ("1" to "5").
     */
    public static String badge(int mode) {
        return String.valueOf(cycleIndex(mode) + 1);
    }

    /**
     * Internal human-readable name of the mode for captions and toasts.
     */
    public static String name(int mode) {
        switch (mode) {
            case MODE_TRACKPAD_NATURAL:
                return "Trackpad";
            case MODE_TRACKPAD_GAMING:
                return "Trackpad (gaming)";
            case MODE_ABSOLUTE_TOUCH:
            case MODE_ABSOLUTE_TOUCH_SWAPPED:
                return "Touch";
            case MODE_MULTI_TOUCH:
                return "Multi-touch";
            case MODE_DISABLED:
                return "Off";
            default:
                return "Trackpad";
        }
    }

    /**
     * Descriptive blurb explaining touch behavior for the mode.
     */
    public static String description(int mode) {
        switch (mode) {
            case MODE_TRACKPAD_NATURAL:
                return "drag to move the pointer, tap to click, double tap and drag to hold";
            case MODE_TRACKPAD_GAMING:
                return "long press to drag";
            case MODE_ABSOLUTE_TOUCH:
            case MODE_ABSOLUTE_TOUCH_SWAPPED:
                return "the pointer jumps to your finger";
            case MODE_MULTI_TOUCH:
                return "apps receive real touches";
            case MODE_DISABLED:
                return "touch does nothing, a pen still works";
            default:
                return "drag to move the pointer, tap to click, double tap and drag to hold";
        }
    }

    /**
     * Formats toast message text matching the approved mock-up.
     */
    public static String toastText(int mode) {
        return "Mouse: " + name(mode) + ", " + description(mode);
    }

    /**
     * Returns true if the mode is Off (Mode 4 / Disabled).
     */
    public static boolean isOff(int mode) {
        return mode == MODE_DISABLED;
    }

    /**
     * Returns visual opacity alpha: 0.5f for Off mode, 1.0f otherwise.
     */
    public static float alpha(int mode) {
        return isOff(mode) ? 0.5f : 1.0f;
    }

    /**
     * Returns true if the mode is allowed on an external secondary display (Samsung DeX / HDMI).
     */
    public static boolean isExternalAllowed(int mode) {
        return mode == MODE_TRACKPAD_NATURAL || mode == MODE_TRACKPAD_GAMING || mode == MODE_DISABLED;
    }

    /**
     * Sanitizes corrupt input to a valid mode without throwing exceptions.
     */
    public static int sanitizeMode(int mode, boolean isExternal) {
        if (isExternal) {
            if (isExternalAllowed(mode)) {
                return mode;
            }
            return DEFAULT_MODE_EXTERNAL;
        } else {
            if (mode >= 0 && mode <= 5) {
                return mode;
            }
            return DEFAULT_MODE_NORMAL;
        }
    }

    public static int sanitizeMode(int mode) {
        return sanitizeMode(mode, false);
    }
}
