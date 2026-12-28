package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.Deque;
import java.util.LinkedList;

public class ScreenGuardTest {
    private static final String UUID = "ABC-123";

    private static KynthosApi.CurrentSession session(String uuid, Boolean paused, Boolean lost) {
        KynthosApi.CurrentSession s = new KynthosApi.CurrentSession();
        s.app_uuid = uuid;
        s.paused = paused;
        s.screen_lost = lost;
        return s;
    }

    @Test
    public void asksWhenThisGameIsPausedWithoutItsScreen() {
        assertTrue(ScreenGuard.decide(session(UUID, true, true), UUID, false));
    }

    @Test
    public void uuidMatchIgnoresCase() {
        assertTrue(ScreenGuard.decide(session("abc-123", true, true), "ABC-123", false));
    }

    @Test
    public void asksOnScreenLostEvenWithoutPausedField() {
        assertTrue(ScreenGuard.decide(session(UUID, null, true), UUID, false));
    }

    @Test
    public void doesNotAskWithoutASession() {
        assertFalse(ScreenGuard.decide(null, UUID, false));
    }

    @Test
    public void doesNotAskWhenTheFieldIsFalseOrAbsent() {
        assertFalse(ScreenGuard.decide(session(UUID, true, false), UUID, false));
        assertFalse(ScreenGuard.decide(session(UUID, true, null), UUID, false));
    }

    @Test
    public void doesNotAskForAnotherGame() {
        assertFalse(ScreenGuard.decide(session("OTHER", true, true), UUID, false));
    }

    @Test
    public void theWaitOutlastsTheTenSecondPcPoll() {
        assertTrue(ScreenGuard.WAIT_MS >= 25_000);
    }

    @Test
    public void theDesktopAppIsRecognisedByNameWhateverTheCase() {
        assertTrue(KynthosLaunch.isDesktop("Desktop"));
        assertTrue(KynthosLaunch.isDesktop("  desktop "));
        assertFalse(KynthosLaunch.isDesktop("Palworld"));
        assertFalse(KynthosLaunch.isDesktop(null));
    }

    @Test
    public void onlyOneQuestionAtATimeAndItReopensAfterExit() {
        ScreenGuard.Gate gate = new ScreenGuard.Gate();
        assertTrue(gate.tryEnter(1_000));
        assertFalse(gate.tryEnter(2_000));
        gate.exit();
        assertTrue(gate.tryEnter(3_000));
    }

    @Test
    public void aGateThatWasNeverReleasedOpensAgainAfterItsLimit() {
        ScreenGuard.Gate gate = new ScreenGuard.Gate();
        assertTrue(gate.tryEnter(0));
        assertFalse(gate.tryEnter(ScreenGuard.Gate.STALE_MS - 1));
        assertTrue(gate.tryEnter(ScreenGuard.Gate.STALE_MS));
    }

    @Test
    public void doesNotAskForTheDesktop() {
        assertFalse(ScreenGuard.decide(session(UUID, true, true), UUID, true));
    }

    @Test
    public void doesNotAskWithMissingIds() {
        assertFalse(ScreenGuard.decide(session(null, true, true), UUID, false));
        assertFalse(ScreenGuard.decide(session(UUID, true, true), null, false));
        assertFalse(ScreenGuard.decide(session(UUID, true, true), "", false));
    }

    @Test
    public void wordingMatchesTheMockUp() {
        assertEquals("Palworld lost its screen", ScreenGuard.title("Palworld"));
        assertEquals("The game is paused on your PC, but its screen is gone, so it cannot continue here. "
                + "Start it again? Anything you had not saved in the game is lost.", ScreenGuard.TEXT);
        assertEquals("Closing Palworld, then starting it fresh. About 20 seconds.", ScreenGuard.closingLine("Palworld"));
    }

    @Test
    public void wordingFallsBackWhenTheNameIsMissing() {
        assertEquals("The game lost its screen", ScreenGuard.title(null));
        assertEquals("Closing the game, then starting it fresh. About 20 seconds.", ScreenGuard.closingLine("  "));
    }

    // ---- waitUntilGone ----

    /** A clock that only moves when the code sleeps. */
    private static final class FakeClock implements ScreenGuard.Clock {
        long now;
        int sleeps;

        @Override public long now() { return now; }

        @Override public void sleep(long ms) {
            now += ms;
            sleeps++;
        }
    }

    private static ScreenGuard.Fetcher answers(Object... results) {
        Deque<Object> queue = new LinkedList<>(); // allows null answers
        for (Object r : results) queue.add(r);
        return () -> {
            Object next = queue.size() > 1 ? queue.poll() : queue.peek();
            if (next instanceof IOException) throw (IOException) next;
            return (KynthosApi.CurrentSession) next;
        };
    }

    @Test
    public void goneAtOnceReturnsWithoutSleeping() {
        FakeClock clock = new FakeClock();
        ScreenGuard.Fetcher none = answers((Object) null);
        assertTrue(ScreenGuard.waitUntilGone(none, UUID, clock, 12_000, 1_000));
        assertEquals(0, clock.sleeps);
    }

    @Test
    public void goneWhenAnotherAppIsRunning() {
        FakeClock clock = new FakeClock();
        assertTrue(ScreenGuard.waitUntilGone(answers(session("OTHER", false, false)), UUID, clock, 12_000, 1_000));
    }

    @Test
    public void goneAfterThreePolls() {
        FakeClock clock = new FakeClock();
        KynthosApi.CurrentSession still = session(UUID, true, true);
        assertTrue(ScreenGuard.waitUntilGone(answers(still, still, null), UUID, clock, 12_000, 1_000));
        assertEquals(2, clock.sleeps);
    }

    @Test
    public void givesUpAtTheTimeout() {
        FakeClock clock = new FakeClock();
        assertFalse(ScreenGuard.waitUntilGone(answers(session(UUID, true, true)), UUID, clock, 12_000, 1_000));
        assertEquals(12_000, clock.now);
    }

    @Test
    public void aFetchErrorKeepsWaiting() {
        FakeClock clock = new FakeClock();
        assertTrue(ScreenGuard.waitUntilGone(answers(new IOException("x"), new IOException("y"), null),
                UUID, clock, 12_000, 1_000));
        assertEquals(2, clock.sleeps);
    }

    @Test
    public void aFetchErrorThatNeverClearsGivesUp() {
        FakeClock clock = new FakeClock();
        assertFalse(ScreenGuard.waitUntilGone(answers(new IOException("x")), UUID, clock, 5_000, 1_000));
    }
}
