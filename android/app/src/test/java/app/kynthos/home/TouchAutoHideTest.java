package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TouchAutoHideTest {
    private static final TouchAutoHide.Device PAD = new TouchAutoHide.Device(false, true, false, false);
    private static final TouchAutoHide.Device VIRTUAL_PAD = new TouchAutoHide.Device(true, true, false, false);
    private static final TouchAutoHide.Device KEYBOARD = new TouchAutoHide.Device(false, false, true, false);
    private static final TouchAutoHide.Device MOUSE = new TouchAutoHide.Device(false, false, false, true);
    private static final TouchAutoHide.Device TOUCHSCREEN = new TouchAutoHide.Device(false, false, false, false);
    private static final TouchAutoHide.Device SOFT_KEYBOARD = new TouchAutoHide.Device(true, false, true, false);

    private static List<TouchAutoHide.Device> of(TouchAutoHide.Device... d) {
        return new ArrayList<>(Arrays.asList(d));
    }

    @Test
    public void controlsShowWhenNothingButTheScreenIsAttached() {
        assertFalse(TouchAutoHide.shouldHide(of(TOUCHSCREEN), true, true));
        assertFalse(TouchAutoHide.shouldHide(of(), true, true));
    }

    @Test
    public void aRealControllerHidesThemAndLeavingBringsThemBack() {
        List<TouchAutoHide.Device> devices = of(TOUCHSCREEN, PAD);
        assertTrue(TouchAutoHide.shouldHide(devices, true, false));
        devices.remove(PAD);
        assertFalse(TouchAutoHide.shouldHide(devices, true, false));
    }

    @Test
    public void theSwitchOffKeepsThemShownWithAController() {
        assertFalse(TouchAutoHide.shouldHide(of(PAD), false, false));
    }

    @Test
    public void aSoftwareDeviceNeverCountsAsAControllerOrKeyboard() {
        assertFalse(TouchAutoHide.shouldHide(of(VIRTUAL_PAD, SOFT_KEYBOARD), true, true));
    }

    @Test
    public void aKeyboardOrMouseHidesThemOnlyWhenAsked() {
        assertFalse(TouchAutoHide.shouldHide(of(KEYBOARD), true, false));
        assertTrue(TouchAutoHide.shouldHide(of(KEYBOARD), true, true));
        assertTrue(TouchAutoHide.shouldHide(of(MOUSE), false, true));
        assertFalse(TouchAutoHide.shouldHide(of(MOUSE), false, false));
    }

    @Test
    public void aGamepadThatAlsoReportsAsAKeyboardIsJustAController() {
        TouchAutoHide.Device combo = new TouchAutoHide.Device(false, true, true, true);
        assertTrue(TouchAutoHide.hasController(of(combo)));
        assertFalse(TouchAutoHide.hasKeyboardOrMouse(of(combo)));
        assertFalse(TouchAutoHide.shouldHide(of(combo), false, true));
    }
}
