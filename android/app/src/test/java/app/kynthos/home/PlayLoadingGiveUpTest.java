package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlayLoadingGiveUpTest {
    private static final PlayLoadingLogic.State CONNECTING = PlayLoadingLogic.State.CONNECTING;
    private static final PlayLoadingLogic.State STARTING = PlayLoadingLogic.State.STARTING_GAME;
    private static final PlayLoadingLogic.State WAKING = PlayLoadingLogic.State.WAKING;

    @Test
    public void connectingGivesUpAfterThirtySeconds() {
        assertFalse(PlayLoadingLogic.isGivenUp(CONNECTING, 29_999L));
        assertTrue(PlayLoadingLogic.isGivenUp(CONNECTING, 30_000L));
        assertEquals(PlayLoadingLogic.STATUS_NO_ANSWER, PlayLoadingLogic.statusLine(CONNECTING, 31_000L));
    }

    @Test
    public void stillWorkingBeforeThatAfterEightSeconds() {
        assertEquals(PlayLoadingLogic.STATUS_SLOW, PlayLoadingLogic.statusLine(CONNECTING, 9_000L));
    }

    @Test
    public void startingTheGameNeverGivesUp() {
        assertFalse(PlayLoadingLogic.isGivenUp(STARTING, 300_000L));
        assertEquals(PlayLoadingLogic.STATUS_SLOW, PlayLoadingLogic.statusLine(STARTING, 300_000L));
    }

    @Test
    public void wakingHasALongerLimit() {
        assertFalse(PlayLoadingLogic.isGivenUp(WAKING, 60_000L));
        assertEquals(PlayLoadingLogic.STATUS_WAKING, PlayLoadingLogic.statusLine(WAKING, 60_000L));
        assertEquals(PlayLoadingLogic.STATUS_NO_WAKE, PlayLoadingLogic.statusLine(WAKING, 90_000L));
    }

    @Test
    public void theHintShowsOnlyOnceGivenUp() {
        assertNull(PlayLoadingLogic.hint(CONNECTING, 10_000L));
        assertNotNull(PlayLoadingLogic.hint(CONNECTING, 30_000L));
    }
}
