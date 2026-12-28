package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.TimeZone;

public class ClockFollowTest {
    private static final long UTC_15_21 = 1_760_109_660_000L; // 2025-10-10 15:21 UTC
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    @Test
    public void twentyFourHourHasNoAmPmAndKeepsTheLeadingZero() {
        assertEquals("20:51", KynthosClock.format(UTC_15_21, IST, true));
        assertEquals("08:51", KynthosClock.format(UTC_15_21 + 12 * 3_600_000L, IST, true));
    }

    @Test
    public void twelveHourStillMatchesTheOldFormat() {
        assertEquals("8:51 PM", KynthosClock.format(UTC_15_21, IST, false));
        assertEquals(KynthosClock.format(UTC_15_21, IST), KynthosClock.format(UTC_15_21, IST, false));
    }

    @Test
    public void theIdleScreenDateIsInPlainWordsInTheGivenZone() {
        // 15:21 UTC on 2025-10-10 is 20:51 in India, still Friday 10 October.
        assertEquals("Friday 10 October", KynthosClock.dateLine(UTC_15_21, IST));
        // Four hours later it is already Saturday in India.
        assertEquals("Saturday 11 October", KynthosClock.dateLine(UTC_15_21 + 4 * 3_600_000L, IST));
    }
}
