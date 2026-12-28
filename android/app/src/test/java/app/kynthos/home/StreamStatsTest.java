package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class StreamStatsTest {
    private static StreamStats.Snapshot snap(float fps, int rtt, float decode, float loss, float mbps) {
        return new StreamStats.Snapshot(fps, fps, fps, rtt, decode, -1f, loss, 0, mbps, 2340, 1080, "HEVC", 60f);
    }

    private static StreamStats.Snapshot frames(float total, float received, float rendered) {
        return new StreamStats.Snapshot(total, received, rendered, 6, 3f, -1f, 0f, 0, 42f, 2340, 1080, "HEVC", 60f);
    }

    @Test
    public void healthyStreamIsOk() {
        assertEquals(StreamStats.Health.OK, StreamStats.health(snap(60, 6, 3.1f, 0f, 42f)));
    }

    @Test
    public void aHostThatSendsFewerFramesThanAskedStaysOk() {
        // Asked for 60, the host limiter sends 30, the TV shows all 30: nothing is wrong.
        assertEquals(StreamStats.Health.OK, StreamStats.health(snap(30, 6, 3f, 0f, 42f)));
        assertEquals(StreamStats.Health.OK, StreamStats.health(frames(31, 31, 31)));
    }

    @Test
    public void someLossOrSlowDelayIsAWarning() {
        assertEquals(StreamStats.Health.WARN, StreamStats.health(snap(60, 6, 3f, 1.5f, 42f)));
        assertEquals(StreamStats.Health.WARN, StreamStats.health(snap(60, 40, 3f, 0f, 42f)));
        // 60 arrived, the TV showed 50 (83 percent).
        assertEquals(StreamStats.Health.WARN, StreamStats.health(frames(60, 60, 50)));
    }

    @Test
    public void heavyLossOrCollapsedFramesIsBad() {
        assertEquals(StreamStats.Health.BAD, StreamStats.health(snap(60, 6, 3f, 6f, 42f)));
        // 60 arrived, the TV showed 30 (50 percent).
        assertEquals(StreamStats.Health.BAD, StreamStats.health(frames(60, 60, 30)));
        assertEquals(StreamStats.Health.BAD, StreamStats.health(snap(60, 90, 3f, 0f, 42f)));
    }

    @Test
    public void noFramesArrivingIsBad() {
        assertEquals(StreamStats.Health.BAD, StreamStats.health(frames(0, 0, 0)));
    }

    @Test
    public void renderedShareIsFramesShownOverFramesThatArrived() {
        assertEquals(0.5f, StreamStats.renderedShare(frames(60, 60, 30)), 0.001f);
        assertEquals(1f, StreamStats.renderedShare(frames(0, 0, 0)), 0f);
        assertTrue(StreamStats.stalled(frames(0, 0, 0)));
        assertTrue(!StreamStats.stalled(frames(30, 30, 30)));
    }

    @Test
    public void delayIsNetworkPlusDecodePlusHostWhenReported() {
        assertEquals(9, snap(60, 6, 3f, 0f, 42f).delayMs());
        StreamStats.Snapshot withHost = new StreamStats.Snapshot(60, 60, 60, 6, 3f, 4f, 0f, 0, 42f, 1920, 1080, "H.264", 60f);
        assertEquals(13, withHost.delayMs());
    }

    @Test
    public void pillShowsFpsDelayAndBitrateInOrder() {
        List<String> parts = StreamStats.pillParts(snap(60, 6, 3f, 0f, 42f));
        assertEquals("60 fps", parts.get(0));
        assertEquals("9 ms", parts.get(1));
        assertEquals("42 Mb/s", parts.get(2));
    }

    @Test
    public void unmeasuredBitrateIsLeftOutNotInvented() {
        List<String> parts = StreamStats.pillParts(snap(60, 6, 3f, 0f, -1f));
        assertEquals(2, parts.size());
        assertNull(StreamStats.bitrateText(snap(60, 6, 3f, 0f, -1f)));
        assertEquals("4.5 Mb/s", StreamStats.bitrateText(snap(60, 6, 3f, 0f, 4.5f)));
    }

    @Test
    public void detailRowsCarryTheMeasuredValues() {
        List<String[]> rows = StreamStats.rows(snap(60, 6, 3.1f, 0f, 42f));
        assertEquals("frames", rows.get(0)[0]);
        assertEquals("60 fps · 0 dropped", rows.get(0)[1]);
        assertEquals("3.1 ms", rows.get(1)[1]);
        assertEquals("6 ms · 0.0 % lost", rows.get(2)[1]);
        assertEquals("2340×1080 HEVC", rows.get(rows.size() - 1)[1]);
    }

    @Test
    public void codecNameFollowsTheVideoFormat() {
        assertEquals("HEVC 10-bit", StreamStats.codecName(false, true, false, true));
        assertEquals("H.264", StreamStats.codecName(true, false, false, false));
        assertEquals("AV1", StreamStats.codecName(false, false, true, false));
    }

    @Test
    public void historyKeepsOnlyTheNewestAndNeverMutatesTheInput() {
        List<Float> h = new ArrayList<>();
        for (int i = 0; i < 5; i++) h = StreamStats.pushHistory(h, i, 3);
        assertEquals(3, h.size());
        assertEquals(4f, h.get(2), 0f);
        List<Float> original = new ArrayList<>(h);
        StreamStats.pushHistory(original, 9f, 3);
        assertTrue(original.size() == 3 && original.get(2) == 4f);
    }
}
