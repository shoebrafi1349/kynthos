package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LongPressTest {
    @Test
    public void shortPressIsNotAHold() {
        LongPress g = new LongPress();
        assertTrue(g.down(1000));
        assertFalse(g.due(1200));
        assertEquals(LongPress.End.SHORT, g.up());
    }

    @Test
    public void holdOpensExactlyOncePerPress() {
        LongPress g = new LongPress();
        g.down(1000);
        assertFalse(g.due(1499));
        assertTrue(g.due(1500));
        assertFalse(g.due(1600));
        assertFalse(g.due(2500));
        assertEquals(LongPress.End.HELD, g.up());
    }

    @Test
    public void autoRepeatDownsDoNotRestartThePress() {
        LongPress g = new LongPress();
        assertTrue(g.down(1000));
        assertFalse(g.down(1100));
        assertFalse(g.down(1450));
        assertTrue(g.due(1500));
    }

    @Test
    public void aSecondPressCanOpenAgain() {
        LongPress g = new LongPress();
        g.down(0);
        assertTrue(g.due(600));
        g.up();
        assertTrue(g.down(5000));
        assertFalse(g.due(5100));
        assertTrue(g.due(5500));
    }

    @Test
    public void upWithoutADownDoesNothing() {
        LongPress g = new LongPress();
        assertEquals(LongPress.End.NONE, g.up());
        assertFalse(g.due(10_000));
    }

    @Test
    public void cancelForgetsThePress() {
        LongPress g = new LongPress();
        g.down(0);
        g.cancel();
        assertFalse(g.due(900));
        assertEquals(LongPress.End.NONE, g.up());
    }

    /** The options took the focus while OK was held, so its release went to them (HoldOk forgets the press then). */
    @Test
    public void aHoldWhoseReleaseWentElsewhereDoesNotBlockTheNextOne() {
        LongPress g = new LongPress();
        g.down(1000);
        assertTrue(g.due(1500));
        g.cancel();
        assertTrue(g.down(9000));
        assertTrue(g.due(9500));
    }
}
