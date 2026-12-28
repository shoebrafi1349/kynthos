package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamEndTest {
    @Test
    public void noEndMarkedIsNotPending() {
        assertFalse(StreamEnd.isPending(0L, 0L));
    }

    @Test
    public void markedEndIsPendingUntilTaken() {
        assertTrue(StreamEnd.isPending(1000L, 0L));
        assertFalse(StreamEnd.isPending(1000L, 1000L));
    }

    @Test
    public void aNewerEndIsPendingAgain() {
        assertTrue(StreamEnd.isPending(2000L, 1000L));
    }

    @Test
    public void afterStreamBypassesTheTenMinuteGuard() {
        long now = 1_000_000L;
        assertTrue(TonightRow.attemptAllowed(now, now - 1000L, true));
        assertFalse(TonightRow.attemptAllowed(now, now - 1000L, false));
    }
}
