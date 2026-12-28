package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.TimeZone;

public class ClockTest {
    private static final long UTC_15_21 = 1_760_109_660_000L; // 2025-10-10 15:21 UTC

    @Test
    public void formatsTwelveHourWithAmPmInTheGivenZone() {
        assertEquals("8:51 PM", KynthosClock.format(UTC_15_21, TimeZone.getTimeZone("Asia/Kolkata")));
        assertEquals("3:21 PM", KynthosClock.format(UTC_15_21, TimeZone.getTimeZone("UTC")));
    }

    @Test
    public void morningHasNoLeadingZero() {
        assertEquals("9:21 AM", KynthosClock.format(UTC_15_21 - 6 * 3_600_000L, TimeZone.getTimeZone("UTC")));
    }
}
