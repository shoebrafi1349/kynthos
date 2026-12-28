package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamFpsTest {
    @Test
    public void isOfferedOnlyOnAPhoneAtHomeWithA120HzMode() {
        assertTrue(StreamFps.isOffered(false, true, 120f));
        assertTrue(StreamFps.isOffered(false, true, 119.88f));
        assertFalse(StreamFps.isOffered(true, true, 120f));
        assertFalse(StreamFps.isOffered(false, false, 120f));
        assertFalse(StreamFps.isOffered(false, true, 90f));
        assertFalse(StreamFps.isOffered(false, true, 0f));
    }

    @Test
    public void isActiveNeedsBothTheOfferAndTheChoice() {
        assertTrue(StreamFps.isActive(true, StreamFps.HIGH_FPS));
        assertFalse(StreamFps.isActive(true, 0));
        assertFalse(StreamFps.isActive(false, StreamFps.HIGH_FPS));
    }

    @Test
    public void scaleKbpsIsOneAndAHalfTimesOnTheHalfMegabitStep() {
        assertEquals(22_500, StreamFps.scaleKbps(StreamPlan.ladder(false).get(0).kbps));
        assertEquals(7_500, StreamFps.scaleKbps(5_000));
        assertEquals(10_500, StreamFps.scaleKbps(7_000));
    }

    @Test
    public void everyPlanStepScalesToAWholeHalfMegabitAndKeepsItsOrder() {
        // The 120 fps stream sends the plan's step (cap: the phone's best rung) one and a half times over;
        // a leaner learned step must stay leaner after scaling, and nothing exceeds the scaled cap.
        int scaledCap = StreamFps.scaleKbps(StreamPlan.ladder(false).get(0).kbps);
        int previous = Integer.MAX_VALUE;
        for (StreamPlan.Step s : StreamPlan.ladder(false)) {
            int scaled = StreamFps.scaleKbps(s.kbps);
            assertEquals(0, scaled % StreamQuality.ROUND_KBPS);
            assertTrue(scaled <= scaledCap);
            assertTrue(scaled <= previous);
            previous = scaled;
        }
    }
}
