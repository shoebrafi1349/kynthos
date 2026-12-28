package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure logic unit tests for Kynthos mouse mode cycle state machine and mapping.
 */
public class MouseModeLogicTest {

    @Test
    public void standardCycleTransitionsFollowApprovedOrder() {
        // Mode 2 (Trackpad) -> 3 (Trackpad gaming), badge "2"
        int nextFrom2 = MouseModeLogic.nextMode(2, false);
        assertEquals(3, nextFrom2);
        assertEquals("2", MouseModeLogic.badge(nextFrom2));

        // Mode 3 (Gaming) -> 1 (Touch), badge "3"
        int nextFrom3 = MouseModeLogic.nextMode(3, false);
        assertEquals(1, nextFrom3);
        assertEquals("3", MouseModeLogic.badge(nextFrom3));

        // Mode 1 (Touch) -> 0 (Multi-touch), badge "4"
        int nextFrom1 = MouseModeLogic.nextMode(1, false);
        assertEquals(0, nextFrom1);
        assertEquals("4", MouseModeLogic.badge(nextFrom1));

        // Mode 0 (Multi-touch) -> 4 (Off), badge "5"
        int nextFrom0 = MouseModeLogic.nextMode(0, false);
        assertEquals(4, nextFrom0);
        assertEquals("5", MouseModeLogic.badge(nextFrom0));

        // Mode 4 (Off) -> 2 (Trackpad), badge "1"
        int nextFrom4 = MouseModeLogic.nextMode(4, false);
        assertEquals(2, nextFrom4);
        assertEquals("1", MouseModeLogic.badge(nextFrom4));
    }

    @Test
    public void externalDisplayConstraintTransitionsSkipTouchModes() {
        // Mode 2 -> 3
        assertEquals(3, MouseModeLogic.nextMode(2, true));

        // Mode 3 -> 4 (skips 1 and 0)
        assertEquals(4, MouseModeLogic.nextMode(3, true));

        // Mode 4 -> 2
        assertEquals(2, MouseModeLogic.nextMode(4, true));

        // Invalid active modes on external display (1, 0, 5) safely reset to 2
        assertEquals(2, MouseModeLogic.nextMode(1, true));
        assertEquals(2, MouseModeLogic.nextMode(0, true));
        assertEquals(2, MouseModeLogic.nextMode(5, true));
    }

    @Test
    public void badgeNumberMappingMatchesMockup() {
        assertEquals("1", MouseModeLogic.badge(2));
        assertEquals("2", MouseModeLogic.badge(3));
        assertEquals("3", MouseModeLogic.badge(1));
        assertEquals("4", MouseModeLogic.badge(0));
        assertEquals("5", MouseModeLogic.badge(4));
        assertEquals("3", MouseModeLogic.badge(5));
    }

    @Test
    public void visualOffStateFlagAndAlpha() {
        assertTrue(MouseModeLogic.isOff(4));
        assertEquals(0.5f, MouseModeLogic.alpha(4), 0.001f);

        assertFalse(MouseModeLogic.isOff(0));
        assertEquals(1.0f, MouseModeLogic.alpha(0), 0.001f);

        assertFalse(MouseModeLogic.isOff(1));
        assertEquals(1.0f, MouseModeLogic.alpha(1), 0.001f);

        assertFalse(MouseModeLogic.isOff(2));
        assertEquals(1.0f, MouseModeLogic.alpha(2), 0.001f);

        assertFalse(MouseModeLogic.isOff(3));
        assertEquals(1.0f, MouseModeLogic.alpha(3), 0.001f);

        assertFalse(MouseModeLogic.isOff(5));
        assertEquals(1.0f, MouseModeLogic.alpha(5), 0.001f);
    }

    @Test
    public void fallbackOnCorruptInputWithoutExceptions() {
        // Sanitize check
        int cleanFromNeg = MouseModeLogic.sanitizeMode(-1);
        assertTrue(cleanFromNeg == 0 || cleanFromNeg == 2);

        int cleanFrom99 = MouseModeLogic.sanitizeMode(99);
        assertTrue(cleanFrom99 == 0 || cleanFrom99 == 2);

        // nextMode check
        int nextFromNeg = MouseModeLogic.nextMode(-1, false);
        assertTrue(nextFromNeg >= 0 && nextFromNeg <= 4);

        int nextFrom99 = MouseModeLogic.nextMode(99, false);
        assertTrue(nextFrom99 >= 0 && nextFrom99 <= 4);

        int nextFromNegExt = MouseModeLogic.nextMode(-1, true);
        assertEquals(2, nextFromNegExt);

        // badge, name, description checks
        assertNotNull(MouseModeLogic.badge(-1));
        assertNotNull(MouseModeLogic.badge(99));
        assertNotNull(MouseModeLogic.name(-1));
        assertNotNull(MouseModeLogic.description(-1));
        assertNotNull(MouseModeLogic.toastText(-1));
    }

    @Test
    public void legacyMode5AdvancesToMode0() {
        assertEquals(0, MouseModeLogic.nextMode(5, false));
        assertEquals("3", MouseModeLogic.badge(5));
    }

    @Test
    public void namesAndToastTextMatchMockup() {
        assertEquals("Trackpad", MouseModeLogic.name(2));
        assertEquals("Trackpad (gaming)", MouseModeLogic.name(3));
        assertEquals("Touch", MouseModeLogic.name(1));
        assertEquals("Multi-touch", MouseModeLogic.name(0));
        assertEquals("Off", MouseModeLogic.name(4));

        assertEquals("Mouse: Off, touch does nothing, a pen still works",
                MouseModeLogic.toastText(4));
        assertEquals("Mouse: Trackpad, drag to move the pointer, tap to click, double tap and drag to hold",
                MouseModeLogic.toastText(2));
        assertEquals("Mouse: Trackpad (gaming), long press to drag",
                MouseModeLogic.toastText(3));
        assertEquals("Mouse: Touch, the pointer jumps to your finger",
                MouseModeLogic.toastText(1));
        assertEquals("Mouse: Multi-touch, apps receive real touches",
                MouseModeLogic.toastText(0));
    }

    @Test
    public void externalDisplayAllowedChecks() {
        assertTrue(MouseModeLogic.isExternalAllowed(2));
        assertTrue(MouseModeLogic.isExternalAllowed(3));
        assertTrue(MouseModeLogic.isExternalAllowed(4));
        assertFalse(MouseModeLogic.isExternalAllowed(0));
        assertFalse(MouseModeLogic.isExternalAllowed(1));
        assertFalse(MouseModeLogic.isExternalAllowed(5));
    }
}
