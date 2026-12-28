package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.InputDevice;
import android.view.KeyEvent;

import org.junit.Test;

public class PadKeysTest {
    @Test
    public void aPadSourceIsRecognisedAndARemoteIsNot() {
        assertTrue(PadKeys.isPadSource(InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_KEYBOARD));
        assertTrue(PadKeys.isPadSource(InputDevice.SOURCE_JOYSTICK));
        assertFalse(PadKeys.isPadSource(InputDevice.SOURCE_KEYBOARD));
        assertFalse(PadKeys.isPadSource(InputDevice.SOURCE_DPAD));
    }

    @Test
    public void aIsOkAndBIsBackAndOthersStay() {
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, PadKeys.asRemoteKey(KeyEvent.KEYCODE_BUTTON_A));
        assertEquals(KeyEvent.KEYCODE_BACK, PadKeys.asRemoteKey(KeyEvent.KEYCODE_BUTTON_B));
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, PadKeys.asRemoteKey(KeyEvent.KEYCODE_BUTTON_Y));
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, PadKeys.asRemoteKey(KeyEvent.KEYCODE_DPAD_UP));
    }

    @Test
    public void guideIsHomeAndStartIsTheQuickMenu() {
        assertEquals(PadKeys.Action.HOME, PadKeys.onPress(KeyEvent.KEYCODE_BUTTON_MODE));
        assertEquals(PadKeys.Action.QUICK_MENU, PadKeys.onPress(KeyEvent.KEYCODE_BUTTON_START));
        assertEquals(PadKeys.Action.NONE, PadKeys.onPress(KeyEvent.KEYCODE_BUTTON_A));
        assertTrue(PadKeys.isGuide(KeyEvent.KEYCODE_BUTTON_MODE));
    }

    @Test
    public void aKeyIsHeldAfterHalfASecond() {
        assertFalse(PadKeys.isHold(1000, 1400));
        assertTrue(PadKeys.isHold(1000, 1500));
    }
}
