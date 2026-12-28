package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamRouteTest {
    private static StreamStats.Snapshot snap(int rtt, float loss, float received) {
        return new StreamStats.Snapshot(60f, received, received, rtt, 4f, -1f, loss, 0, 20f, 1920, 1080, "HEVC", 60f);
    }

    @Test
    public void homeGoesDirectToThePcWithNoSlowLink() {
        StreamRoute r = StreamRoute.of("home", "Wi-Fi 5 GHz", true);
        assertEquals(2, r.nodes.size());
        assertEquals(1, r.links.size());
        assertEquals("Laptop", r.nodes.get(1).name);
        assertEquals("Wi-Fi 5 GHz", r.links.get(0).label);
        assertFalse(r.links.get(0).wired);
        assertEquals(-1, r.slowLink);
        assertFalse(r.tagsSlowest(StreamRoute.State.POOR));
        assertEquals("Straight to your PC over your home network.", r.sentence(StreamRoute.State.GREAT));

        StreamRoute generic = StreamRoute.of("home", "Wi-Fi", false);
        assertEquals("PC", generic.nodes.get(1).name);
    }

    @Test
    public void awayAndMobileGoThroughTheInternet() {
        assertEquals("Private tunnel", StreamRoute.of("away", "Wi-Fi").links.get(1).label);
        StreamRoute m = StreamRoute.of("mobile", "Wi-Fi");
        assertEquals("Mobile data", m.links.get(0).label);
        assertEquals(0, m.slowLink);
    }

    @Test
    public void aLostStreamSaysSoAndTagsNothing() {
        StreamRoute r = StreamRoute.of("home", "Wi-Fi", true);
        assertFalse(r.tagsSlowest(StreamRoute.State.LOST));
        assertEquals("No link at the moment. The game keeps running on your laptop.", r.sentence(StreamRoute.State.LOST));
    }

    @Test
    public void wifiBandsAreNamedFromTheFrequency() {
        assertEquals("Wi-Fi 5 GHz", StreamRoute.wifiLabel(5180));
        assertEquals("Wi-Fi 2.4 GHz", StreamRoute.wifiLabel(2437));
        assertEquals("Wi-Fi 6 GHz", StreamRoute.wifiLabel(6115));
        assertEquals("Wi-Fi", StreamRoute.wifiLabel(0));
    }

    @Test
    public void theStateFollowsTheStreamNumbers() {
        assertEquals(StreamRoute.State.GREAT, StreamRoute.state(null));
        assertEquals(StreamRoute.State.GREAT, StreamRoute.state(snap(6, 0f, 60f)));
        assertEquals(StreamRoute.State.OKAY, StreamRoute.state(snap(30, 0f, 60f)));
        assertEquals(StreamRoute.State.POOR, StreamRoute.state(snap(85, 6f, 60f)));
        assertEquals(StreamRoute.State.LOST, StreamRoute.state(snap(6, 0f, 0f)));
    }

    @Test
    public void noticesFollowThePlainRules() {
        assertEquals(StreamNotice.Tone.BAD, StreamNotice.of("home", false, 3f).tone);
        assertEquals(StreamNotice.Tone.WARN, StreamNotice.of("away", false, 0.5f).tone);
        assertEquals(StreamNotice.Tone.BAD, StreamNotice.of("away", false, 4f).tone);
        assertEquals(StreamNotice.Tone.OK, StreamNotice.of("home", true, 0f).tone);
        assertNull(StreamNotice.of("home", false, 0f));
        assertNull(StreamNotice.of("home", false, -1f));
        assertNull(StreamNotice.of("mobile", false, 5f));
        assertNull(StreamNotice.of("mobile", true, 0f));
        assertNotNull(StreamNotice.means("home", true, 0f));
        assertNull(StreamNotice.means("away", false, 0f));
    }
}
