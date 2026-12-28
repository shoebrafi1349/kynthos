package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Edge cases of the quick menu's volume tile that VolumeStepTest does not reach. */
public class VolumeStepEdgeTest {
    @Test
    public void rightAtFullVolumeStaysAtFullAndUnmutes() {
        VolumeStep s = VolumeStep.next(100, true, VolumeStep.Key.RIGHT);
        assertEquals(100, s.level);
        assertFalse(s.muted);
    }

    @Test
    public void leftAtZeroStaysAtZero() {
        assertEquals(0, VolumeStep.next(0, false, VolumeStep.Key.LEFT).level);
    }

    @Test
    public void okTwiceReturnsToTheStartingState() {
        VolumeStep once = VolumeStep.next(30, false, VolumeStep.Key.OK);
        VolumeStep twice = VolumeStep.next(once.level, once.muted, VolumeStep.Key.OK);
        assertEquals(30, twice.level);
        assertFalse(twice.muted);
    }

    @Test
    public void aStepIsFivePercent() {
        assertEquals(5, VolumeStep.STEP);
        assertEquals(55, VolumeStep.next(50, false, VolumeStep.Key.RIGHT).level);
        assertEquals(45, VolumeStep.next(50, false, VolumeStep.Key.LEFT).level);
    }

    @Test
    public void twentyRightPressesFromZeroReachFullVolumeExactly() {
        int level = 0;
        for (int i = 0; i < 20; i++) level = VolumeStep.next(level, false, VolumeStep.Key.RIGHT).level;
        assertEquals(100, level);
    }

    @Test
    public void anOffGridLevelStillClampsAtTheTop() {
        assertEquals(100, VolumeStep.next(99, false, VolumeStep.Key.RIGHT).level);
        assertEquals(0, VolumeStep.next(1, false, VolumeStep.Key.LEFT).level);
    }

    @Test
    public void okOnAMutedZeroLevelUnmutesWithoutRaisingIt() {
        VolumeStep s = VolumeStep.next(0, true, VolumeStep.Key.OK);
        assertFalse(s.muted);
        assertEquals(0, s.level);
    }

    @Test
    public void anOkPressMutesAnUnmutedTile() {
        assertTrue(VolumeStep.next(80, false, VolumeStep.Key.OK).muted);
    }
}
