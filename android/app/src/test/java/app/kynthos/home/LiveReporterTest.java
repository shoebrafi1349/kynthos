package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class LiveReporterTest {
    @Test
    public void buildPayloadIncludesExpectedFieldsAndEndedFlag() {
        Map<String, Object> active = LiveReporter.buildPayload(
                "Elden Ring", 119.6f, 42600, "home", 2560, 1440, false);
        assertEquals("Elden Ring", active.get("app"));
        assertEquals(120, active.get("fps"));
        assertEquals(42600, active.get("bitrate_kbps"));
        assertEquals("home", active.get("route"));
        assertEquals(2560, active.get("width"));
        assertEquals(1440, active.get("height"));
        assertNull(active.get("ended"));

        Map<String, Object> ended = LiveReporter.buildPayload(
                "", 0f, 0, "away", 0, 0, true);
        assertEquals("Stream", ended.get("app"));
        assertEquals("away", ended.get("route"));
        assertEquals(Boolean.TRUE, ended.get("ended"));
        assertFalse(ended.containsKey("fps"));
        assertFalse(ended.containsKey("bitrate_kbps"));
        assertFalse(ended.containsKey("width"));
        assertFalse(ended.containsKey("height"));
    }

    @Test
    public void routeDetectsTailscaleFromEndpointOrAddress() {
        Endpoint awayEp = Endpoint.of("100.80.1.2", 47999, "tailscale", 32, false);
        Endpoint homeEp = Endpoint.of("192.168.1.50", 47999, "home", 24, true);

        assertEquals("away", LiveReporter.routeFor(awayEp, "192.168.1.50"));
        assertEquals("home", LiveReporter.routeFor(homeEp, "100.80.1.2"));
        assertEquals("away", LiveReporter.routeFor(null, "100.80.1.2"));
        assertEquals("away", LiveReporter.routeFor(null, "my-pc.ts.net"));
        assertEquals("home", LiveReporter.routeFor(null, "192.168.1.50"));
        assertEquals("home", LiveReporter.routeFor(null, null));
    }

    @Test
    public void throttleAllowsAtMostOneReportPerFiveSeconds() {
        List<Map<String, Object>> sent = new ArrayList<>();
        LiveReporter reporter = new LiveReporter(sent::add);

        assertTrue(reporter.maybeSend(0L, "Elden Ring", 120f, 42600, "home", 2560, 1440));
        assertFalse(reporter.maybeSend(1000L, "Elden Ring", 120f, 42600, "home", 2560, 1440));
        assertFalse(reporter.maybeSend(4999L, "Elden Ring", 120f, 42600, "home", 2560, 1440));
        assertTrue(reporter.maybeSend(5000L, "Elden Ring", 60f, 18400, "away", 1920, 1080));
        assertFalse(reporter.maybeSend(9999L, "Elden Ring", 60f, 18400, "away", 1920, 1080));
        assertTrue(reporter.maybeSend(10000L, "Elden Ring", 120f, 42600, "home", 2560, 1440));

        assertEquals(3, sent.size());
        assertEquals("home", sent.get(0).get("route"));
        assertEquals("away", sent.get(1).get("route"));
        assertEquals(18400, sent.get(1).get("bitrate_kbps"));
        assertEquals(120, sent.get(2).get("fps"));
    }
}
