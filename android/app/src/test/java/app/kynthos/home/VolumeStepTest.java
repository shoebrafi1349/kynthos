package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VolumeStepTest {
    @Test
    public void rightRaisesAndUnmutesFromMuted() {
        VolumeStep s = VolumeStep.next(40, true, VolumeStep.Key.RIGHT);
        assertEquals(45, s.level);
        assertFalse(s.muted);
    }

    @Test
    public void leftLowersAndUnmutes() {
        VolumeStep s = VolumeStep.next(40, true, VolumeStep.Key.LEFT);
        assertEquals(35, s.level);
        assertFalse(s.muted);
    }

    @Test
    public void levelStaysBetweenZeroAndHundred() {
        assertEquals(100, VolumeStep.next(98, false, VolumeStep.Key.RIGHT).level);
        assertEquals(0, VolumeStep.next(2, false, VolumeStep.Key.LEFT).level);
    }

    @Test
    public void okTogglesMuteAndKeepsTheLevel() {
        VolumeStep on = VolumeStep.next(65, false, VolumeStep.Key.OK);
        assertTrue(on.muted);
        assertEquals(65, on.level);
        assertFalse(VolumeStep.next(65, true, VolumeStep.Key.OK).muted);
    }
}
