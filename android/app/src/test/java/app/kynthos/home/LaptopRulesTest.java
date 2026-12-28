package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LaptopRulesTest {
    private static LaptopRules.State s(boolean screen, boolean kb, boolean bt) {
        return new LaptopRules.State(screen, kb, bt);
    }

    @Test
    public void neverBothOff() {
        // screen on, keyboard off: the screen is the last one on, so it cannot go off
        assertFalse(LaptopRules.canTurnScreenOff(s(true, false, true)));
        assertTrue(LaptopRules.screenLocked(s(true, false, true)));
        // keyboard on, screen off: the keyboard cannot go off
        assertFalse(LaptopRules.canTurnKeyboardOff(s(false, true, true)));
        assertTrue(LaptopRules.keyboardLocked(s(false, true, true)));
        assertNotNull(LaptopRules.keyboardOffBlock(s(false, true, true)));
    }

    @Test
    public void screenMayGoOffWhileTheKeyboardIsOn() {
        assertTrue(LaptopRules.canTurnScreenOff(s(true, true, false)));
        assertNull(LaptopRules.screenOffBlock(s(true, true, false)));
        assertFalse(LaptopRules.screenLocked(s(true, true, false)));
    }

    @Test
    public void keyboardOffNeedsABluetoothKeyboardAndAScreen() {
        assertFalse(LaptopRules.canTurnKeyboardOff(s(true, true, false)));
        assertEquals(LaptopRules.MSG_NO_BLUETOOTH, LaptopRules.keyboardOffBlock(s(true, true, false)));
        assertTrue(LaptopRules.canTurnKeyboardOff(s(true, true, true)));
        assertNull(LaptopRules.keyboardOffBlock(s(true, true, true)));
    }

    @Test
    public void chipsSayWhatIsGoingOn() {
        assertEquals("ON NOW", LaptopRules.chip(true, false, false, false));
        assertEquals("OFF NOW", LaptopRules.chip(false, false, true, false));
        assertEquals("ON NOW · BLUETOOTH KEYBOARD FOUND", LaptopRules.chip(true, false, true, true));
        assertTrue(LaptopRules.chip(true, true, true, true).contains("LOCKED"));
        assertTrue(LaptopRules.chip(false, true, true, false).contains("MUST STAY ON"));
    }
}
