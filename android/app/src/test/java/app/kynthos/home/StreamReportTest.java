package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StreamReportTest {
    @Test
    public void noEstimateFromNativeIsNotAnRttValue() {
        assertEquals(0L, KynthosStreamReport.rttMs(-1L));
    }

    @Test
    public void packedValueGivesTheUpperWordAsMilliseconds() {
        long packed = (12L << 32) | 3L; // RTT 12 ms, variance 3
        assertEquals(12L, KynthosStreamReport.rttMs(packed));
    }

    @Test
    public void zeroStaysZero() {
        assertEquals(0L, KynthosStreamReport.rttMs(0L));
    }
}
