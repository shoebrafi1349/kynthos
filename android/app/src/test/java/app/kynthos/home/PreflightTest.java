package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PreflightTest {
    @Test
    public void startsWakingAndWaiting() {
        Preflight p = new Preflight(0);
        assertEquals(Preflight.Phase.WAKING, p.phase());
        assertEquals(0, p.step());
        assertTrue(p.isWaiting());
        assertFalse(p.isFinished());
    }

    @Test
    public void apiAnsweringMovesToStartingTheHost() {
        Preflight p = new Preflight(0);
        p.onPoll(2_000, false, false);
        assertEquals(Preflight.Phase.WAKING, p.phase());
        p.onPoll(4_000, true, false);
        assertEquals(Preflight.Phase.STARTING_HOST, p.phase());
        assertEquals(1, p.step());
    }

    @Test
    public void hostUpMeansConnectingAndDone() {
        Preflight p = new Preflight(0);
        p.onPoll(1_000, true, false);
        p.onPoll(3_000, true, true);
        assertEquals(Preflight.Phase.CONNECTING, p.phase());
        assertEquals(2, p.step());
        assertTrue(p.isFinished());
    }

    @Test
    public void everythingUpAtOnceGoesStraightToConnecting() {
        Preflight p = new Preflight(0);
        assertEquals(Preflight.Phase.CONNECTING, p.onPoll(100, true, true));
    }

    @Test
    public void failsAfterThirtySeconds() {
        Preflight p = new Preflight(1_000);
        p.onPoll(20_000, false, false);
        assertEquals(Preflight.Phase.WAKING, p.phase());
        p.onPoll(31_000, false, false);
        assertEquals(Preflight.Phase.FAILED, p.phase());
        assertEquals(-1, p.step());
        assertTrue(p.isFinished());
    }

    @Test
    public void hostThatNeverStartsFailsToo() {
        Preflight p = new Preflight(0);
        p.onPoll(5_000, true, false);
        p.onPoll(30_000, true, false);
        assertEquals(Preflight.Phase.FAILED, p.phase());
    }

    @Test
    public void successAtTheLastMomentStillWins() {
        Preflight p = new Preflight(0);
        p.onPoll(30_000, true, true);
        assertEquals(Preflight.Phase.CONNECTING, p.phase());
    }

    @Test
    public void cancelWorksAtEveryStepAndSticks() {
        Preflight a = new Preflight(0);
        a.cancel();
        assertEquals(Preflight.Phase.CANCELLED, a.phase());
        a.onPoll(1_000, true, true);
        assertEquals(Preflight.Phase.CANCELLED, a.phase());

        Preflight b = new Preflight(0);
        b.onPoll(1_000, true, false);
        b.cancel();
        assertEquals(Preflight.Phase.CANCELLED, b.phase());
    }

    @Test
    public void cancelAfterConnectingChangesNothing() {
        Preflight p = new Preflight(0);
        p.onPoll(1_000, true, true);
        p.cancel();
        assertEquals(Preflight.Phase.CONNECTING, p.phase());
    }

    @Test
    public void pollingNeverGoesBackward() {
        Preflight p = new Preflight(0);
        p.onPoll(1_000, true, false);
        p.onPoll(2_000, false, false);
        assertEquals(Preflight.Phase.STARTING_HOST, p.phase());
    }

    @Test
    public void backoffGrowsAndIsCapped() {
        Preflight p = new Preflight(0);
        assertEquals(1_000, p.nextDelayMs());
        long last = 0;
        for (int i = 0; i < 12; i++) {
            p.onPoll(i, false, false);
            long d = p.nextDelayMs();
            assertTrue(d >= last);
            assertTrue(d <= Preflight.MAX_DELAY_MS);
            last = d;
        }
        assertEquals(Preflight.MAX_DELAY_MS, last);
    }

    @Test
    public void remainingTimeCountsDown() {
        Preflight p = new Preflight(5_000);
        assertEquals(30_000, p.remainingMs(5_000));
        assertEquals(0, p.remainingMs(99_000));
    }
}
