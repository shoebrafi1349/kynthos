package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TrackpadLogicTest {

    @Test
    public void scrollStripIsLocatedAtRightEdge() {
        float padWidth = 1000f;
        float stripWidth = 80f;
        assertTrue(TrackpadLogic.isScrollStrip(950f, padWidth, stripWidth));
        assertTrue(TrackpadLogic.isScrollStrip(920f, padWidth, stripWidth));
        assertFalse(TrackpadLogic.isScrollStrip(919f, padWidth, stripWidth));
        assertFalse(TrackpadLogic.isScrollStrip(500f, padWidth, stripWidth));
        assertFalse(TrackpadLogic.isScrollStrip(0f, padWidth, stripWidth));
    }

    @Test
    public void swipeDirectionResolvesPrimaryAxis() {
        assertEquals(TrackpadLogic.Direction.RIGHT, TrackpadLogic.swipeDirection(100f, 10f));
        assertEquals(TrackpadLogic.Direction.LEFT, TrackpadLogic.swipeDirection(-100f, 10f));
        assertEquals(TrackpadLogic.Direction.DOWN, TrackpadLogic.swipeDirection(10f, 100f));
        assertEquals(TrackpadLogic.Direction.UP, TrackpadLogic.swipeDirection(10f, -100f));
    }

    @Test
    public void swipeStepsScaleWithDistanceAndSpeed() {
        float padWidth = 1000f;
        assertEquals(1, TrackpadLogic.swipeSteps(150f, 500f, padWidth));
        assertEquals(2, TrackpadLogic.swipeSteps(350f, 800f, padWidth));
        assertEquals(2, TrackpadLogic.swipeSteps(200f, 1300f, padWidth));
        assertEquals(3, TrackpadLogic.swipeSteps(600f, 800f, padWidth));
        assertEquals(3, TrackpadLogic.swipeSteps(300f, 2500f, padWidth));
    }

    @Test
    public void tapDetectionRequiresSmallDistanceAndShortDuration() {
        assertTrue(TrackpadLogic.isTap(5f, 150, 20f, 300));
        assertFalse(TrackpadLogic.isTap(25f, 150, 20f, 300));
        assertFalse(TrackpadLogic.isTap(5f, 400, 20f, 300));
    }

    @Test
    public void twoFingerTapDetectionRequiresTwoPointersAndShortDuration() {
        assertTrue(TrackpadLogic.isTwoFingerTap(2, 200, 350));
        assertFalse(TrackpadLogic.isTwoFingerTap(1, 200, 350));
        assertFalse(TrackpadLogic.isTwoFingerTap(3, 200, 350));
        assertFalse(TrackpadLogic.isTwoFingerTap(2, 500, 350));
    }

    @Test
    public void scrollStepsAccumulateAcrossThreshold() {
        float threshold = 40f;
        assertEquals(1, TrackpadLogic.scrollSteps(45f, threshold));
        assertEquals(2, TrackpadLogic.scrollSteps(85f, threshold));
        assertEquals(-1, TrackpadLogic.scrollSteps(-45f, threshold));
        assertEquals(-2, TrackpadLogic.scrollSteps(-85f, threshold));
        assertEquals(0, TrackpadLogic.scrollSteps(20f, threshold));
    }

    @Test
    public void textMinimumAt1080pIsAtLeast24Pixels() {
        float minSp = TrackpadLogic.minimumTextSp(1080f, 1.0f);
        assertTrue(minSp >= 13.5f);
        float px = 1080f * (TrackpadLogic.MIN_TEXT_PERCENT / 100f);
        assertEquals(13.5f, px, 0.1f);
    }
}
