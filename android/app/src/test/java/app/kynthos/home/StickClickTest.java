package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StickClickTest {
    private static final float SLOP = 40f;

    private static StickClick afterQuickTap() {
        StickClick c = new StickClick();
        assertFalse(c.onDown(1000, 100, 100, SLOP));
        c.onUp(1080);
        return c;
    }

    @Test
    public void secondQuickTapNearTheFirstIsADoubleTap() {
        StickClick c = afterQuickTap();
        assertTrue(c.onDown(1250, 110, 95, SLOP));
    }

    @Test
    public void aSingleTapIsNotADoubleTap() {
        StickClick c = new StickClick();
        assertFalse(c.onDown(1000, 100, 100, SLOP));
    }

    @Test
    public void aSecondTapThatComesTooLateIsAFirstTapAgain() {
        StickClick c = afterQuickTap();
        assertFalse(c.onDown(1080 + StickClick.DOUBLE_TAP_MS + 1, 100, 100, SLOP));
    }

    @Test
    public void aSecondTapFarAwayIsNotADoubleTap() {
        StickClick c = afterQuickTap();
        assertFalse(c.onDown(1200, 100 + SLOP + 5, 100, SLOP));
    }

    @Test
    public void aLongPushIsNotAFirstTap() {
        StickClick c = new StickClick();
        c.onDown(1000, 100, 100, SLOP);
        c.onUp(1000 + StickClick.TAP_MAX_MS + 1);
        assertFalse(c.onDown(1400, 100, 100, SLOP));
    }

    @Test
    public void aTapThatSlidIsNotAFirstTap() {
        StickClick c = new StickClick();
        c.onDown(1000, 100, 100, SLOP);
        c.onMove(100 + SLOP + 10, 100, SLOP);
        c.onUp(1100);
        assertFalse(c.onDown(1200, 100, 100, SLOP));
    }

    @Test
    public void aDoubleTapIsUsedUpSoAThirdTapStartsOver() {
        StickClick c = afterQuickTap();
        assertTrue(c.onDown(1250, 100, 100, SLOP));
        c.onUp(1330);
        assertFalse(c.onDown(1450, 100, 100, SLOP));
    }

    @Test
    public void resetForgetsAHalfMadeDoubleTap() {
        StickClick c = afterQuickTap();
        c.reset();
        assertFalse(c.onDown(1200, 100, 100, SLOP));
    }
}
