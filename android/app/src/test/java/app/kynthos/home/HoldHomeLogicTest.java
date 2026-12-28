package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The hold-Home ring's timing: no ring for a tap, a fill to the threshold, then the switch. */
public class HoldHomeLogicTest {
    @Test
    public void aTapShowsNothing() {
        assertFalse(HoldHomeLogic.shouldShow(0));
        assertFalse(HoldHomeLogic.shouldShow(HoldHomeLogic.SHOW_DELAY_MS - 1));
        assertEquals(0f, HoldHomeLogic.progress(HoldHomeLogic.SHOW_DELAY_MS - 1), 0f);
    }

    @Test
    public void theRingShowsFromTheDelayUntilTheThreshold() {
        assertTrue(HoldHomeLogic.shouldShow(HoldHomeLogic.SHOW_DELAY_MS));
        assertTrue(HoldHomeLogic.shouldShow(HoldHomeLogic.LONG_PRESS_MS - 1));
        assertFalse(HoldHomeLogic.shouldShow(HoldHomeLogic.LONG_PRESS_MS));
    }

    @Test
    public void progressFillsLinearlyFromZeroToOne() {
        long mid = (HoldHomeLogic.SHOW_DELAY_MS + HoldHomeLogic.LONG_PRESS_MS) / 2;
        assertEquals(0f, HoldHomeLogic.progress(HoldHomeLogic.SHOW_DELAY_MS), 0f);
        assertEquals(0.5f, HoldHomeLogic.progress(mid), 0.01f);
        assertEquals(1f, HoldHomeLogic.progress(HoldHomeLogic.LONG_PRESS_MS), 0f);
        assertEquals(1f, HoldHomeLogic.progress(5_000), 0f);
        assertEquals(0f, HoldHomeLogic.progress(-10), 0f);
    }

    @Test
    public void theSwitchFiresAtTheLongPressThreshold() {
        assertFalse(HoldHomeLogic.reachedThreshold(HoldHomeLogic.LONG_PRESS_MS - 1));
        assertTrue(HoldHomeLogic.reachedThreshold(HoldHomeLogic.LONG_PRESS_MS));
        assertEquals(500, HoldHomeLogic.LONG_PRESS_MS);
    }

    @Test
    public void ticksWaitForTheDelayThenStepAndLandOnTheThreshold() {
        assertEquals(HoldHomeLogic.SHOW_DELAY_MS, HoldHomeLogic.nextTickDelay(0));
        assertEquals(50, HoldHomeLogic.nextTickDelay(HoldHomeLogic.SHOW_DELAY_MS - 50));
        assertEquals(HoldHomeLogic.TICK_MS, HoldHomeLogic.nextTickDelay(200));
        assertEquals(10, HoldHomeLogic.nextTickDelay(HoldHomeLogic.LONG_PRESS_MS - 10));
        assertEquals(1, HoldHomeLogic.nextTickDelay(HoldHomeLogic.LONG_PRESS_MS + 20));
    }
}
