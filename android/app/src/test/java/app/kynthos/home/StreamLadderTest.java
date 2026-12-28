package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Step;

import java.util.List;

import org.junit.Test;

public class StreamLadderTest {
    private static final List<Step> L = StreamPlan.ladder(false);
    // 1080p60 15, 1080p30 8, 720p60 8, 720p60 5, 720p45 4, 720p30 3.5, 540p30 2.5, 360p30 1.2
    private static final Step CAP = L.get(3);       // 720p60 5, the person's cap on this network
    private static final Step RUNNING = L.get(5);   // 720p30 3.5, learned leaner

    @Test
    public void stepsBetterThanTheCapAreDimmed() {
        List<StreamLadder.Row> rows = StreamLadder.rows(L, CAP, RUNNING, 0);
        assertFalse(rows.get(0).enabled);
        assertFalse(rows.get(1).enabled);
        assertFalse(rows.get(2).enabled);
        assertTrue(rows.get(3).enabled);
        assertTrue(rows.get(4).enabled);
        assertTrue(rows.get(5).enabled);
    }

    @Test
    public void stepsTheLinkCannotCarryAreDimmedExceptTheCapAndTheStepInUse() {
        // 5.4 Mb/s carries up to 3.78: 3.5 and 2.5 fit; the cap (8) does not but stays choosable.
        List<StreamLadder.Row> rows = StreamLadder.rows(L, L.get(2), RUNNING, 5_400);
        assertFalse(rows.get(0).enabled);
        assertFalse(rows.get(1).enabled);
        assertTrue("the cap stays choosable", rows.get(2).enabled);
        assertFalse(rows.get(3).enabled);
        assertFalse(rows.get(4).enabled);
        assertTrue(rows.get(5).enabled);
        assertTrue(rows.get(6).enabled);
        assertTrue(rows.get(7).enabled);
    }

    @Test
    public void aStepInUseStaysChoosableEvenWhenItDoesNotFit() {
        List<StreamLadder.Row> rows = StreamLadder.rows(L, CAP, CAP, 3_000);
        assertTrue(rows.get(3).enabled);
        assertTrue(rows.get(3).isNow);
        assertFalse(rows.get(4).enabled);
    }

    @Test
    public void theRunningStepAndTheCapAreMarked() {
        List<StreamLadder.Row> rows = StreamLadder.rows(L, CAP, RUNNING, 0);
        assertTrue(rows.get(3).isCap);
        assertFalse(rows.get(3).isNow);
        assertTrue(rows.get(5).isNow);
        assertFalse(rows.get(5).isCap);
        assertFalse(rows.get(0).isNow || rows.get(0).isCap);
    }

    @Test
    public void nothingIsMarkedNowBeforeAnyStreamHasStarted() {
        for (StreamLadder.Row r : StreamLadder.rows(L, CAP, null, 0)) assertFalse(r.isNow);
    }

    @Test
    public void anUnknownLinkDimsOnlyWhatIsBetterThanTheCap() {
        List<StreamLadder.Row> rows = StreamLadder.rows(L, L.get(2), null, 0);
        assertFalse(rows.get(0).enabled);
        assertFalse("1080p30 is taller than a 720p cap", rows.get(1).enabled);
        for (int i = 2; i < rows.size(); i++) assertTrue(rows.get(i).enabled);
    }

    @Test
    public void aCustomCapOffTheLadderGetsItsOwnRowInOrder() {
        Step custom = new Step(1080, 60, 10_000);
        List<StreamLadder.Row> rows = StreamLadder.rows(L, custom, null, 0);
        assertEquals(9, rows.size());
        assertEquals(L.get(0), rows.get(0).step);
        assertEquals(custom, rows.get(1).step);
        assertTrue(rows.get(1).isCap);
        assertFalse(rows.get(0).enabled);
    }

    @Test
    public void rowsReadBitrateWithTheirMarks() {
        List<StreamLadder.Row> rows = StreamLadder.rows(L, CAP, RUNNING, 0);
        assertEquals("15 Mb/s", rows.get(0).right());
        assertEquals("5 Mb/s cap", rows.get(3).right());
        assertEquals("3.5 Mb/s now", rows.get(5).right());
        assertEquals("5 Mb/s now · cap", StreamLadder.rows(L, CAP, CAP, 0).get(3).right());
    }

    @Test
    public void tappingTheCapReleasesTheLockAndAnyOtherStepLocksIt() {
        assertNull(StreamLadder.lockFor(CAP, CAP));
        assertEquals(RUNNING, StreamLadder.lockFor(RUNNING, CAP));
    }

    @Test
    public void tappingTheCapGoesBackToTheChoiceWhichDropsTheLockAndWhatWasLearned() {
        assertTrue(StreamLadder.isBackToChoice(CAP, CAP));
        assertFalse(StreamLadder.isBackToChoice(RUNNING, CAP));
        // The stream ran at a learned step under the cap. After the tap the next start is the cap,
        // so the panel shows it as pending (it differs from what runs now).
        Step before = StreamPlan.startStep(L, CAP, RUNNING, null, 0);
        assertEquals(RUNNING, before);
        Step after = StreamPlan.startStep(L, CAP, null, null, 0);
        assertEquals(CAP, after);
        assertTrue(StreamQualityText.isPending(after, RUNNING));
    }

    @Test
    public void clearingOnlyTheLockWouldLeaveTheLearnedStepInCharge() {
        // Why the cap row must also clear the learned step: with the lock gone the learned step still wins.
        assertEquals(RUNNING, StreamPlan.startStep(L, CAP, RUNNING, null, 0));
    }

    @Test
    public void theStepInUseShowsTheBitrateReallySent() {
        // A game's own ceiling lowered the bitrate under the plan's 3.5 Mb/s.
        List<StreamLadder.Row> rows = StreamLadder.rows(L, CAP, RUNNING, 0, 2_000);
        assertEquals("2 Mb/s now", rows.get(5).right());
        assertEquals("5 Mb/s cap", rows.get(3).right());
        assertEquals("15 Mb/s", rows.get(0).right());
        // Unknown sent bitrate: the plan's own.
        assertEquals("3.5 Mb/s now", StreamLadder.rows(L, CAP, RUNNING, 0, 0).get(5).right());
    }

    @Test
    public void lockThisStepKeepsALeanerStepInUseAndReleasesAnExistingLock() {
        assertEquals(RUNNING, StreamLadder.toggleLock(null, RUNNING, CAP));
        assertNull(StreamLadder.toggleLock(RUNNING, RUNNING, CAP));
    }

    @Test
    public void lockThisStepDoesNothingWhenRunningAtTheCapOrBeforeAStream() {
        assertFalse(StreamLadder.canToggleLock(null, CAP, CAP));
        assertFalse(StreamLadder.canToggleLock(null, null, CAP));
        assertNull(StreamLadder.toggleLock(null, CAP, CAP));
        assertTrue(StreamLadder.canToggleLock(RUNNING, CAP, CAP));
    }
}
