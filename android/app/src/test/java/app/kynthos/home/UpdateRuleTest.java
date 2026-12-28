package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

public class UpdateRuleTest {
    @After
    public void reset() {
        UpdateRule.postpone(0);
    }

    @Test
    public void aNewerBuildIsOffered() {
        assertTrue(UpdateRule.shouldOffer(200, 100, 0));
    }

    @Test
    public void anOlderOrSameBuildIsNotOffered() {
        assertFalse(UpdateRule.shouldOffer(100, 100, 0));
        assertFalse(UpdateRule.shouldOffer(90, 100, 0));
    }

    @Test
    public void aPostponedBuildIsNotOfferedAgainInTheSameRun() {
        assertFalse(UpdateRule.shouldOffer(200, 100, 200));
    }

    @Test
    public void aStillNewerBuildIsOfferedEvenAfterLater() {
        assertTrue(UpdateRule.shouldOffer(300, 100, 200));
    }

    @Test
    public void laterIsHeldInMemoryOnlyAndStartsEmpty() {
        assertEquals(0, UpdateRule.postponed());
        UpdateRule.postpone(200);
        assertEquals(200, UpdateRule.postponed());
    }

    private static final long TEN_MINUTES = 10 * 60 * 1000L;

    @Test
    public void aCheckIsDueOnlyTenMinutesAfterTheLastOne() {
        long now = 5_000_000_000L;
        assertFalse(UpdateRule.isCheckDue(now, now));
        assertFalse(UpdateRule.isCheckDue(now, now - TEN_MINUTES + 1));
        assertTrue(UpdateRule.isCheckDue(now, now - TEN_MINUTES));
        assertTrue(UpdateRule.isCheckDue(now, now - TEN_MINUTES - 1));
    }

    @Test
    public void aCheckThatNeverRanOrWasResetByLaterIsDue() {
        assertTrue(UpdateRule.isCheckDue(System.currentTimeMillis(), 0));
    }

    @Test
    public void theProgressFractionUsesTheExpectedSizeUntilTheTotalIsKnown() {
        assertEquals(0.25, UpdateRule.fraction(10, 0, 40), 1e-9);
        assertEquals(0.5, UpdateRule.fraction(10, 20, 40), 1e-9);
        assertEquals(0.0, UpdateRule.fraction(10, 0, 0), 1e-9);
        assertEquals(1.0, UpdateRule.fraction(50, 20, 40), 1e-9);
        assertEquals(0.0, UpdateRule.fraction(-5, 20, 40), 1e-9);
    }

    @Test
    public void theProgressLineSaysStartingBeforeASpeedIsKnown() {
        long mb = 1048576L;
        assertEquals("0 of 41 MB · starting", UpdateRule.progressLine(0, 41 * mb, 0, 10_000));
        assertEquals("1 of 41 MB · starting", UpdateRule.progressLine(mb, 41 * mb, 0, 400));
        assertEquals("3 MB · starting", UpdateRule.progressLine(3 * mb, 0, 0, 10_000));
    }

    @Test
    public void theProgressLineTellsTheWaitInSecondsThenMinutes() {
        long mb = 1048576L;
        // 10 of 40 MB in 10 s: 30 MB left at 1 MB/s.
        assertEquals("10 of 40 MB · about 30 s", UpdateRule.progressLine(10 * mb, 40 * mb, 0, 10_000));
        // 10 of 100 MB in 10 s: 90 s is 90 seconds, so minutes: 2 min (1.5 rounds up).
        assertEquals("10 of 100 MB · about 2 min", UpdateRule.progressLine(10 * mb, 100 * mb, 0, 10_000));
        // Nearly done never says 0 s.
        assertEquals("40 of 40 MB · about 1 s", UpdateRule.progressLine(40 * mb - 1, 40 * mb, 0, 10_000));
    }
}
