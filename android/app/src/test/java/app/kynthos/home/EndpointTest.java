package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class EndpointTest {
    @Test
    public void parsesTheCompactLinkList() {
        List<Endpoint> l = Endpoint.parseCompact("192.168.1.101:47110:home,192.168.137.1:47110:hotspot,100.64.0.20:47110:tailscale");
        assertEquals(3, l.size());
        assertEquals("hotspot", l.get(1).role);
        assertTrue(l.get(0).tls);
        assertFalse(l.get(2).tls);
        assertEquals(32, l.get(2).prefix);
    }

    @Test
    public void refusesPublicAndLoopbackAddresses() {
        assertNull(Endpoint.of("8.8.8.8", 47110, "home", 24, true));
        assertNull(Endpoint.of("127.0.0.1", 47110, "home", 24, true));
        assertEquals(0, Endpoint.parseCompact("8.8.8.8:47110:home").size());
    }

    @Test
    public void anAwayAddressIsAlwaysPlainTailscaleAndAPrivateOneCannotBeTailscale() {
        Endpoint t = Endpoint.of("100.80.1.2", 47110, "home", 24, true);
        assertEquals("tailscale", t.role);
        assertFalse(t.tls);
        assertEquals("home", Endpoint.of("192.168.1.2", 47110, "tailscale", 32, null).role);
    }

    @Test
    public void jsonRoundTripKeepsEverything() {
        List<Endpoint> l = Endpoint.parseCompact("192.168.1.101:47110:home,10.10.10.1:47110:link");
        assertEquals(l, Endpoint.fromJson(Endpoint.toJson(l)));
        assertEquals(0, Endpoint.fromJson("not json").size());
    }

    @Test
    public void subnetUsesTheEndpointsOwnPrefix() {
        Endpoint e = Endpoint.of("192.168.137.1", 47110, "hotspot", 24, true);
        assertTrue(e.containsDevice("192.168.137.77"));
        assertFalse(e.containsDevice("192.168.1.77"));
    }
}
