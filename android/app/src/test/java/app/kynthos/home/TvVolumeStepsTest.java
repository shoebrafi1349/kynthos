package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TvVolumeStepsTest {
    /** Sends every key to a pretend TV and returns its level. */
    private static int run(TvVolumeSteps s, int tv, int perKey) {
        for (TvVolumeSteps.Step k = s.next(); k != TvVolumeSteps.Step.NONE; k = s.next()) {
            tv += k == TvVolumeSteps.Step.UP ? perKey : -perKey;
        }
        return tv;
    }

    @Test
    public void goesUpAndDownToTheSlidersLevel() {
        TvVolumeSteps s = new TvVolumeSteps();
        s.aim(30, 24);
        assertEquals(30, run(s, 24, 1));
        assertFalse(s.correct(30));
        assertFalse(s.busy());
        s.aim(0, 30);
        assertEquals(0, run(s, 30, 1));
    }

    @Test
    public void aNewLevelMidwayCountsFromWhereTheKeysAre() {
        TvVolumeSteps s = new TvVolumeSteps();
        s.aim(40, 20);
        s.next();
        s.next();
        s.aim(21, 20); // the TV has not reported the two presses yet
        assertEquals(TvVolumeSteps.Step.DOWN, s.next());
        assertEquals(TvVolumeSteps.Step.NONE, s.next());
    }

    @Test
    public void lostKeysAreMadeUpForButNotForEver() {
        TvVolumeSteps s = new TvVolumeSteps();
        s.aim(30, 20);
        run(s, 20, 1);
        assertTrue(s.correct(28));
        assertEquals(30, run(s, 28, 1));
        assertTrue(s.correct(29));
        assertFalse(s.correct(29));
        assertFalse(s.busy());
    }

    @Test
    public void sendsNothingWhenTheTvHasNotSaidItsLevel() {
        TvVolumeSteps s = new TvVolumeSteps();
        s.aim(30, -1);
        assertEquals(TvVolumeSteps.Step.NONE, s.next());
        assertFalse(s.correct(-1));
        assertFalse(s.busy());
    }
}
