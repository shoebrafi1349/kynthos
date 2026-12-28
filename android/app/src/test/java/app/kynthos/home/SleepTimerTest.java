package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SleepTimerTest {
    @Test
    public void minutesRoundUpWhileTheTimerIsPending() {
        assertEquals(1, SleepTimer.minutesLeft(1_000 + 1, 1_000));
        assertEquals(30, SleepTimer.minutesLeft(30 * 60_000L, 0 + 1) );
        assertEquals(2, SleepTimer.minutesLeft(61_000, 0));
    }

    @Test
    public void aPassedOrUnsetTimerShowsNoLabel() {
        assertEquals(0, SleepTimer.minutesLeft(0, 5_000));
        assertEquals(0, SleepTimer.minutesLeft(5_000, 5_000));
        assertEquals(0, SleepTimer.minutesLeft(4_000, 5_000));
    }

    private static final class Memory implements SleepTimer.Store {
        long value;

        @Override
        public long get() {
            return value;
        }

        @Override
        public void put(long endAt) {
            value = endAt;
        }
    }

    @Test
    public void saveAndLoadRoundTripAndNegativeBecomesNone() {
        Memory m = new Memory();
        SleepTimer.save(m, 12_345);
        assertEquals(12_345, SleepTimer.load(m));
        SleepTimer.save(m, -5);
        assertEquals(0, SleepTimer.load(m));
    }

    @Test
    public void rearmSchedulesAFutureTimerAndKeepsIt() {
        Memory m = new Memory();
        m.value = 10_000;
        long[] armed = {-1};
        SleepTimer.rearm(m, 5_000, at -> armed[0] = at);
        assertEquals(10_000, armed[0]);
        assertEquals(10_000, m.value);
    }

    @Test
    public void rearmClearsAPassedTimerWithoutScheduling() {
        Memory m = new Memory();
        m.value = 4_000;
        boolean[] armed = {false};
        SleepTimer.rearm(m, 5_000, at -> armed[0] = true);
        assertFalse(armed[0]);
        assertEquals(0, m.value);
    }

    @Test
    public void rearmWithNothingSavedDoesNothing() {
        Memory m = new Memory();
        boolean[] armed = {false};
        SleepTimer.rearm(m, 5_000, at -> armed[0] = true);
        assertFalse(armed[0]);
        assertEquals(0, m.value);
    }

    @Test
    public void onlyAFutureEndTimeIsRearmed() {
        assertTrue(SleepTimer.isPending(10_000, 5_000));
        assertFalse(SleepTimer.isPending(5_000, 5_000));
        assertFalse(SleepTimer.isPending(0, 5_000));
    }
}
