package app.kynthos.home;

import java.util.List;

/**
 * When the touch controls step aside (round-9-stream-tools.html, frame 7): while a physical
 * controller is connected, and, if the person asked, while a real keyboard or mouse is. Pure rules
 * over a snapshot of the attached input devices, so they are testable without a phone.
 */
final class TouchAutoHide {
    private TouchAutoHide() {}

    /** One attached input device, reduced to what the rule needs. */
    static final class Device {
        final boolean isVirtual;
        final boolean isGamepad;
        final boolean isKeyboard;
        final boolean isMouse;

        Device(boolean isVirtual, boolean isGamepad, boolean isKeyboard, boolean isMouse) {
            this.isVirtual = isVirtual;
            this.isGamepad = isGamepad;
            this.isKeyboard = isKeyboard;
            this.isMouse = isMouse;
        }
    }

    /** Whether any real (not on-screen or software) gamepad is attached. */
    static boolean hasController(List<Device> devices) {
        for (Device d : devices) {
            if (!d.isVirtual && d.isGamepad) return true;
        }
        return false;
    }

    /** Whether any real keyboard or mouse is attached. */
    static boolean hasKeyboardOrMouse(List<Device> devices) {
        for (Device d : devices) {
            if (!d.isVirtual && !d.isGamepad && (d.isKeyboard || d.isMouse)) return true;
        }
        return false;
    }

    /** True when the controls should be hidden right now. */
    static boolean shouldHide(List<Device> devices, boolean hideWithController, boolean hideWithKeyboardMouse) {
        if (hideWithController && hasController(devices)) return true;
        return hideWithKeyboardMouse && hasKeyboardOrMouse(devices);
    }
}
