package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ComfortTest {
    @Test
    public void shiftStaysWithinTwoToFourPixelsAndStartsAtRest() {
        assertArrayEquals(new int[]{0, 0}, KynthosComfort.shiftFor(0));
        for (int i = 1; i < KynthosComfort.shiftSteps(); i++) {
            int[] s = KynthosComfort.shiftFor(i);
            for (int v : s) {
                assertTrue("step " + i, Math.abs(v) >= 2 && Math.abs(v) <= 4);
            }
        }
    }

    @Test
    public void shiftCycleWrapsAndDoesNotDrift() {
        assertArrayEquals(KynthosComfort.shiftFor(0), KynthosComfort.shiftFor(KynthosComfort.shiftSteps()));
        assertArrayEquals(KynthosComfort.shiftFor(3), KynthosComfort.shiftFor(3 + 5 * KynthosComfort.shiftSteps()));
        int sx = 0, sy = 0;
        for (int i = 0; i < KynthosComfort.shiftSteps(); i++) {
            sx += KynthosComfort.shiftFor(i)[0];
            sy += KynthosComfort.shiftFor(i)[1];
        }
        assertTrue(Math.abs(sx) <= 4 && Math.abs(sy) <= 4);
    }

    @Test
    public void shiftStepFollowsTheThreeMinuteClock() {
        assertEquals(0, KynthosComfort.shiftStepAt(0));
        assertEquals(0, KynthosComfort.shiftStepAt(179_999));
        assertEquals(1, KynthosComfort.shiftStepAt(180_000));
        assertEquals(0, KynthosComfort.shiftStepAt(-5));
    }

    @Test
    public void dimsAfterFortyFiveSecondsWithoutAKey() {
        assertFalse(KynthosComfort.shouldDim(true, 1_000, 45_999));
        assertTrue(KynthosComfort.shouldDim(true, 1_000, 46_000));
        assertEquals(0.4f, KynthosComfort.stillAlpha(true, 0, 60_000), 0.0001f);
        assertEquals(1f, KynthosComfort.stillAlpha(true, 59_000, 60_000), 0.0001f);
    }

    @Test
    public void neverDimsWhenProtectionIsOff() {
        assertFalse(KynthosComfort.shouldDim(false, 0, 10_000_000));
        assertEquals(1f, KynthosComfort.stillAlpha(false, 0, 10_000_000), 0.0001f);
    }

    @Test
    public void dimCheckWaitsForTheRestOfTheIdleTimeButNeverSpins() {
        assertEquals(35_000, KynthosComfort.dimCheckDelay(0, 10_000));
        assertEquals(250, KynthosComfort.dimCheckDelay(0, 90_000));
    }

    @Test
    public void reduceMotionFollowsTheChoiceOrAnAnimationScaleOfZero() {
        assertFalse(KynthosComfort.reduceMotion(false, 1f));
        assertTrue(KynthosComfort.reduceMotion(true, 1f));
        assertTrue(KynthosComfort.reduceMotion(false, 0f));
        assertFalse(KynthosComfort.reduceMotion(false, 0.5f));
    }

    @Test
    public void safeMarginsPushInOnlyWhatIsTooClose() {
        // 1920 x 1080: 4 percent is 77 x 43, 5 percent is 96 x 54.
        int[] inside = KynthosComfort.edgeGaps(true, 1920, 1080, false, new int[]{77, 60, 100, 60});
        assertArrayEquals(new int[]{77, 60, 100, 60}, inside);
        int[] text = KynthosComfort.edgeGaps(true, 1920, 1080, true, new int[]{77, 34, 77, 19});
        assertArrayEquals(new int[]{96, 54, 96, 54}, text);
    }

    @Test
    public void safeMarginsOffChangeNothing() {
        int[] gaps = {10, 20, 30, 40};
        assertArrayEquals(gaps, KynthosComfort.edgeGaps(false, 1920, 1080, true, gaps));
    }

    @Test
    public void focusTicksOnlyFollowAKeyPress() {
        assertFalse(ComfortController.followsPress(0, 5_000));       // no key yet: the home redrew itself
        assertTrue(ComfortController.followsPress(5_000, 5_100));    // the arrow just pressed moved the focus
        assertTrue(ComfortController.followsPress(5_000, 5_600));
        assertFalse(ComfortController.followsPress(5_000, 9_000));   // a song change seconds later stays quiet
        assertFalse(ComfortController.followsPress(5_000, 4_000));
    }
}
