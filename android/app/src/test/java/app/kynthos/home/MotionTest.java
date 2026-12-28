package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MotionTest {
    @Test
    public void aPressShrinksToNinetySixPercentButNotWhenMotionIsReduced() {
        assertEquals(0.96f, KynthosMotion.pressScale(false), 0f);
        assertEquals(1f, KynthosMotion.pressScale(true), 0f);
        assertTrue(KynthosMotion.PRESS_SCALE >= 0.95f);
    }

    @Test
    public void onlyTheFirstSixRowsStaggerByFortyMilliseconds() {
        assertEquals(0, KynthosMotion.staggerDelay(0));
        assertEquals(40, KynthosMotion.staggerDelay(1));
        assertEquals(200, KynthosMotion.staggerDelay(5));
        assertEquals(0, KynthosMotion.staggerDelay(6));
        assertEquals(0, KynthosMotion.staggerDelay(-1));
    }

    @Test
    public void durationsStayInTheApprovedRanges() {
        assertTrue(KynthosMotion.PRESS_MS >= 100 && KynthosMotion.PRESS_MS <= 150);
        assertTrue(KynthosMotion.ENTER_MS >= 200 && KynthosMotion.ENTER_MS <= 300);
        assertTrue(KynthosMotion.KNOB_MS >= 150 && KynthosMotion.KNOB_MS <= 250);
    }

    @Test
    public void onlySurfacesWiderThan200dpLightUpInsteadOfShrinking() {
        org.junit.Assert.assertFalse(KynthosMotion.isWide(400, 2f));
        org.junit.Assert.assertTrue(KynthosMotion.isWide(401, 2f));
        org.junit.Assert.assertFalse(KynthosMotion.isWide(0, 3f));
    }
}
