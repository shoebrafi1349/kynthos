package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StreamChoiceDownlinkTest {
    @Test
    public void wifiEstimateIsIgnoredBecauseItIsAGuess() {
        assertEquals(0, StreamChoice.usableDownlinkKbps(true, 6_460));
    }

    @Test
    public void ethernetAndWifiShareTheRule() {
        assertEquals(0, StreamChoice.usableDownlinkKbps(true, 1_048_576));
    }

    @Test
    public void mobileDataKeepsTheSystemFigure() {
        assertEquals(12_000, StreamChoice.usableDownlinkKbps(false, 12_000));
    }

    @Test
    public void aNegativeFigureIsUnknown() {
        assertEquals(0, StreamChoice.usableDownlinkKbps(false, -1));
    }

    @Test
    public void withoutTheCapTheCapRungStarts() {
        // The ladder of the phone (the Sharp cap is rung 0) must not be pulled down by an unknown link.
        StreamPlan.Step top = new StreamPlan.Step(1080, 60, 15_000);
        StreamPlan.Step low = new StreamPlan.Step(720, 45, 4_000);
        java.util.List<StreamPlan.Step> ladder = java.util.Arrays.asList(top, low);
        assertEquals(top, StreamPlan.startStep(ladder, top, null, null,
                StreamChoice.usableDownlinkKbps(true, 6_460)));
    }
}
