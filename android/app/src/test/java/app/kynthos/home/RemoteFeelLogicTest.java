package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Round 62: the thumbstick and strength numbers. */
public class RemoteFeelLogicTest {
    @Test
    public void volumeHitsItsLimitsOnlyWhenTheKeyWouldChangeNothing() {
        assertTrue(RemoteFeelLogic.volumeAtLimit(true, new int[]{100, 100}));
        assertTrue(RemoteFeelLogic.volumeAtLimit(false, new int[]{0, 100}));
        assertFalse(RemoteFeelLogic.volumeAtLimit(true, new int[]{0, 100}));
        assertFalse(RemoteFeelLogic.volumeAtLimit(false, new int[]{100, 100}));
        assertFalse(RemoteFeelLogic.volumeAtLimit(true, null));
        assertFalse(RemoteFeelLogic.volumeAtLimit(true, new int[]{5, 0}));
    }

    @Test
    public void thumbstickRepeatsFasterTheFurtherItIsPulled() {
        assertEquals(320, RemoteFeelLogic.stickRepeatMs(0.3f));
        assertEquals(200, RemoteFeelLogic.stickRepeatMs(0.6f));
        assertEquals(110, RemoteFeelLogic.stickRepeatMs(0.9f));
    }

    @Test
    public void nothingMovesInsideTheDeadZone() {
        assertFalse(RemoteFeelLogic.outsideDeadZone(5, 5, 14));
        assertTrue(RemoteFeelLogic.outsideDeadZone(14, 0, 14));
    }

    @Test
    public void dragDirectionFollowsTheLongerAxis() {
        assertEquals(TvRemote.Key.RIGHT, RemoteFeelLogic.direction(30, 10));
        assertEquals(TvRemote.Key.UP, RemoteFeelLogic.direction(5, -20));
        assertNull(RemoteFeelLogic.direction(0, 0));
    }

    @Test
    public void pullIsCappedAtOne() {
        assertEquals(1f, RemoteFeelLogic.pull(200, 0, 46), 0.001f);
        assertEquals(0.5f, RemoteFeelLogic.pull(23, 0, 46), 0.001f);
    }

    @Test
    public void strongIsAboutOnePointSixTimesLightAndOffIsSilent() {
        assertEquals(0f, RemoteFeelLogic.gain("off"), 0f);
        assertEquals(1.6f, RemoteFeelLogic.gain("strong"), 0f);
        assertEquals(1f, RemoteFeelLogic.gain("light"), 0f);
        assertEquals(1f, RemoteFeelLogic.scale(0.9f, 1.6f), 0f);
    }
}
