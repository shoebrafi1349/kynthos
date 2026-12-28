package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ControllersActivityTest {
    @Test
    public void padsAreListedAndTheTvRemoteIsNot() {
        assertTrue(ControllersActivity.isPadClass(0x0508)); // gamepad
        assertTrue(ControllersActivity.isPadClass(0x0504)); // joystick
        assertFalse(ControllersActivity.isPadClass(0x050C)); // remote control
        assertFalse(ControllersActivity.isPadClass(0x0540)); // keyboard
        assertFalse(ControllersActivity.isPadClass(0x0580)); // mouse
    }
}
