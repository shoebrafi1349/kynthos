package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LiveBitrateTest {
    @Test
    public void noPictureAndNoDataMeansThePcIsGone() {
        LiveBitrate.PcGone g = new LiveBitrate.PcGone();
        assertFalse(g.isGone(0, 10_000));
        for (int s = 1; s < 6; s++) assertFalse(g.isGone(s * 1000L, 10_000));
        assertTrue(g.isGone(6_000, 10_500));
    }

    @Test
    public void soundStillArrivingMeansThePcIsThere() {
        LiveBitrate.PcGone g = new LiveBitrate.PcGone();
        for (int s = 1; s < 20; s++) assertFalse(g.isGone(s * 1000L, s * 12_000L));
    }

    @Test
    public void aPictureStartsTheCountAgain() {
        LiveBitrate.PcGone g = new LiveBitrate.PcGone();
        g.isGone(5_000, 1_000);
        g.isGone(10, 500_000);
        assertFalse(g.isGone(5_000, 500_000));
        assertTrue(g.isGone(6_000, 500_100));
    }

    @Test
    public void withoutAByteCountItNeverGuesses() {
        assertFalse(new LiveBitrate.PcGone().isGone(60_000, -1));
    }
}
