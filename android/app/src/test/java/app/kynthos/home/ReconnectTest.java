package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.Reconnect.Decision;
import app.kynthos.home.Reconnect.Probe;
import app.kynthos.home.Reconnect.Step;

import org.junit.Test;

public class ReconnectTest {
    private static final long T0 = 1_000_000L;

    private static Reconnect connected() {
        Reconnect r = new Reconnect();
        r.onStreamStart();
        r.onConnected(T0);
        return r;
    }

    @Test
    public void aNetworkDropAsksForAWaitThenTheFirstTry() {
        Decision d = connected().onDropped(T0 + 5_000, true, false, true);
        assertEquals(Step.RETRY, d.step);
        assertEquals(1, d.attempt);
        assertEquals(Reconnect.FIRST_DELAY_MS, d.delayMs);
    }

    @Test
    public void theBannerSaysWhichTry() {
        assertEquals("Reconnecting (1 of 6)", Reconnect.bannerText(1));
        assertEquals("Reconnecting (6 of 6)", Reconnect.bannerText(6));
    }

    @Test
    public void aStreamNeverReconnectsWhenTheSettingIsOff() {
        assertEquals(Step.NONE, connected().onDropped(T0 + 5_000, false, false, true).step);
    }

    @Test
    public void aPersonQuittingNeverReconnects() {
        Reconnect r = connected();
        assertEquals(Step.NONE, r.onDropped(T0 + 5_000, true, true, true).step);
        assertEquals(0, r.attempts());
    }

    @Test
    public void aDropThatIsNotTheNetworkNeverReconnects() {
        assertEquals(Step.NONE, connected().onDropped(T0 + 5_000, true, false, false).step);
    }

    @Test
    public void onlyNetworkStyleErrorsCount() {
        assertFalse(Reconnect.isNetworkStyle(0));
        assertFalse(Reconnect.isNetworkStyle(-102));
        assertFalse(Reconnect.isNetworkStyle(-103));
        assertFalse(Reconnect.isNetworkStyle(-104));
        assertFalse(Reconnect.isNetworkStyle(403));
        assertTrue(Reconnect.isNetworkStyle(-100));
        assertTrue(Reconnect.isNetworkStyle(-101));
        assertTrue(Reconnect.isNetworkStyle(-408));
        assertTrue(Reconnect.isNetworkStyle(-1));
    }

    @Test
    public void whenThePcRunsTheAppItRejoins() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        assertEquals(Step.REJOIN, r.onProbe(Probe.RUNNING).step);
    }

    @Test
    public void whenTheGameIsGoneItGivesUpAndNeverRestartsIt() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        Decision d = r.onProbe(Probe.NOT_RUNNING);
        assertEquals(Step.GIVE_UP, d.step);
        assertEquals(Reconnect.MSG_NOT_RUNNING, d.message);
        assertEquals(0, r.attempts());
    }

    @Test
    public void anUnansweredPcIsRetriedThenGivenUpAsAsleep() {
        Reconnect r = connected();
        assertEquals(1, r.onDropped(T0 + 5_000, true, false, true).attempt);
        for (int i = 2; i <= Reconnect.MAX_ATTEMPTS; i++) {
            Decision next = r.onProbe(Probe.NO_ANSWER);
            assertEquals(i, next.attempt);
            assertEquals(Reconnect.DELAY_MS, next.delayMs);
        }
        Decision d = r.onProbe(Probe.NO_ANSWER);
        assertEquals(Step.GIVE_UP, d.step);
        assertEquals(Reconnect.MSG_ASLEEP, d.message);
    }

    @Test
    public void thereAreNeverMoreThanTheLimit() {
        Reconnect r = connected();
        int tries = 0;
        Decision d = r.onDropped(T0 + 5_000, true, false, true);
        while (d.step == Step.RETRY) {
            tries++;
            d = r.onProbe(Probe.NO_ANSWER);
        }
        assertEquals(Reconnect.MAX_ATTEMPTS, tries);
    }

    @Test
    public void aRejoinThatDropsAgainQuicklyKeepsCounting() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.onProbe(Probe.RUNNING);
        r.markRejoin();
        assertTrue(r.onStreamStart());
        r.onConnected(T0 + 10_000);
        Decision d = r.onDropped(T0 + 20_000, true, false, true);
        assertEquals(2, d.attempt);
    }

    @Test
    public void aGoodMinuteStartsTheCountAgain() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.onProbe(Probe.RUNNING);
        r.markRejoin();
        r.onStreamStart();
        r.onConnected(T0 + 10_000);
        Decision d = r.onDropped(T0 + 10_000 + Reconnect.GOOD_MS, true, false, true);
        assertEquals(1, d.attempt);
    }

    @Test
    public void justUnderAMinuteDoesNotResetTheCount() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.onProbe(Probe.RUNNING);
        r.markRejoin();
        r.onStreamStart();
        r.onConnected(T0 + 10_000);
        assertEquals(2, r.onDropped(T0 + 10_000 + Reconnect.GOOD_MS - 1, true, false, true).attempt);
    }

    @Test
    public void aFreshStartClearsTheCount() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        assertFalse(r.onStreamStart());
        assertEquals(0, r.attempts());
        assertFalse(r.isRejoinPending());
    }

    @Test
    public void aRejoinStartIsRecognisedOnce() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.markRejoin();
        assertTrue(r.isRejoinPending());
        assertTrue(r.onStreamStart());
        assertFalse(r.isRejoinPending());
        r.onConnected(T0 + 9_000);
        assertFalse(r.isRejoinPending());
    }

    @Test
    public void aSessionNeverGoesOverItsTotalEvenWithGoodMinutesBetween() {
        Reconnect r = connected();
        long now = T0;
        int tries = 0;
        Decision d = null;
        for (int i = 0; i < 30; i++) {
            now += Reconnect.GOOD_MS + 1_000;
            d = r.onDropped(now, true, false, true);
            if (d.step != Step.RETRY) break;
            tries++;
            assertEquals(Step.REJOIN, r.onProbe(Probe.RUNNING).step);
            r.markRejoin();
            assertTrue(r.onStreamStart());
            r.onConnected(now);
        }
        assertEquals(Reconnect.MAX_TOTAL_ATTEMPTS, tries);
        assertEquals(Step.GIVE_UP, d.step);
        assertEquals(Reconnect.MSG_SESSION_LIMIT, d.message);
    }

    @Test
    public void aFreshStartClearsTheSessionTotal() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.onStreamStart();
        r.onConnected(T0);
        assertEquals(1, r.onDropped(T0 + 5_000, true, false, true).attempt);
    }

    @Test
    public void theLimitMessageNamesTheRealLimit() {
        assertTrue(Reconnect.MSG_LIMIT.contains(String.valueOf(Reconnect.MAX_ATTEMPTS)));
    }

    @Test
    public void aFailedFirstStartIsNotOurs() {
        Reconnect r = new Reconnect();
        r.onStreamStart();
        assertEquals(Step.NONE, r.onStartFailed(true, false, true).step);
    }

    private static Reconnect firstStartTriedAgain() {
        Reconnect r = new Reconnect();
        r.onStreamStart();
        Decision d = r.onFirstStartFailed(true, false, true);
        assertEquals(Step.RETRY, d.step);
        // 15 s until the start gives up, 20 s until the host drops that session.
        assertTrue(15_000 + d.delayMs > 20_000);
        return r;
    }

    @Test
    public void aLostAnswerOnAFirstStartIsTriedOnceMore() {
        Reconnect r = firstStartTriedAgain();
        assertTrue(r.isFirstRetry());
        assertEquals(Step.REJOIN, r.onProbe(Probe.RUNNING).step);
        r.markRejoin();
        assertTrue(r.onStreamStart());
        assertTrue(r.isFirstRetry());
        assertEquals(Step.NONE, r.onFirstStartFailed(true, false, true).step);
        assertEquals(Step.NONE, r.onStartFailed(true, false, true).step);
        assertFalse(r.isFirstRetry());
    }

    @Test
    public void aFirstStartIsNotTriedAgainWhenTheGameIsNotRunning() {
        assertEquals(Step.NONE, firstStartTriedAgain().onProbe(Probe.NOT_RUNNING).step);
        assertEquals(Step.NONE, firstStartTriedAgain().onProbe(Probe.NO_ANSWER).step);
    }

    @Test
    public void otherFirstStartFailuresShowTheNormalMessage() {
        for (int i = 0; i < 3; i++) {
            Reconnect r = new Reconnect();
            r.onStreamStart();
            assertEquals(Step.NONE, r.onFirstStartFailed(i != 0, i == 1, i != 2).step);
        }
        assertTrue(Reconnect.isLostAnswer(110));
        assertFalse(Reconnect.isLostAnswer(403));
        assertFalse(Reconnect.isLostAnswer(-408));
        assertFalse(Reconnect.isLostAnswer(0));
    }

    @Test
    public void aDropAfterTheExtraTryStartsItsOwnCount() {
        Reconnect r = firstStartTriedAgain();
        r.onProbe(Probe.RUNNING);
        r.markRejoin();
        r.onStreamStart();
        r.onConnected(T0);
        assertFalse(r.isFirstRetry());
        assertEquals(1, r.onDropped(T0 + 5_000, true, false, true).attempt);
    }

    @Test
    public void aFailedRejoinCountsAsATry() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.onProbe(Probe.RUNNING);
        r.markRejoin();
        r.onStreamStart();
        Decision d = r.onStartFailed(true, false, true);
        assertEquals(Step.RETRY, d.step);
        assertEquals(2, d.attempt);
    }

    @Test
    public void aPermissionRefusalOnARejoinStops() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.onProbe(Probe.RUNNING);
        r.markRejoin();
        r.onStreamStart();
        assertEquals(Step.NONE, r.onStartFailed(true, false, Reconnect.isNetworkStyle(403)).step);
        assertEquals(0, r.attempts());
    }

    @Test
    public void cancelForgetsEverything() {
        Reconnect r = connected();
        r.onDropped(T0 + 5_000, true, false, true);
        r.cancel();
        assertEquals(0, r.attempts());
        assertFalse(r.isRejoinPending());
    }

    @Test
    public void theGiveUpMessagesHaveNoDashesOrCodes() {
        for (String m : new String[]{Reconnect.MSG_ASLEEP, Reconnect.MSG_LIMIT, Reconnect.MSG_NOT_RUNNING,
                Reconnect.MSG_SESSION_LIMIT}) {
            assertNotNull(m);
            assertFalse(m.indexOf((char) 0x2014) >= 0);
            assertFalse(m.indexOf((char) 0x2013) >= 0);
        }
        assertNull(Decision.NONE.message);
    }

    @Test
    public void bannerWordsAreFamilyFriendly() {
        assertEquals("Connection lost", Reconnect.TITLE);
        assertEquals("Reconnect now", Reconnect.RECONNECT_NOW);
        assertEquals("End", Reconnect.END);
        assertTrue(Reconnect.BANNER_RETRY.contains("keeps running on the PC"));
        assertFalse(Reconnect.BANNER_RETRY.contains("—"));
    }
}
