package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** The route picker: ranking, the pc_id check and per-PC separation. */
public class RouteTest {
    private static final Endpoint HOME = Endpoint.of("192.168.1.101", 47110, "home", 24, true);
    private static final Endpoint HOTSPOT = Endpoint.of("192.168.137.1", 47110, "hotspot", 24, true);
    private static final Endpoint TAIL = Endpoint.of("100.64.0.20", 47110, "tailscale", 32, false);
    private static final Endpoint LINK = Endpoint.of("10.10.10.1", 47110, "link", 24, true);
    private static final List<Endpoint> ALL = Arrays.asList(HOME, HOTSPOT, TAIL, LINK);

    private static KynthosRoute.Net wifi(String ip, boolean tailscale) {
        return new KynthosRoute.Net(Collections.singletonList(new HomeRoute.Link(ip, 24)), tailscale, "ssid:x");
    }

    private static KynthosRoute.Net mobile(boolean tailscale) {
        return new KynthosRoute.Net(new ArrayList<HomeRoute.Link>(), tailscale, "mobile");
    }

    /** A fake device: endpoints per PC and last good addresses. */
    private static final class FakeHost implements KynthosRoute.Host {
        final Map<String, List<Endpoint>> eps = new HashMap<>();
        final Map<String, String> good = new HashMap<>();
        KynthosRoute.Net net = mobile(false);

        public List<Endpoint> endpoints(String pcId) {
            return eps.containsKey(pcId) ? eps.get(pcId) : new ArrayList<Endpoint>();
        }

        public KynthosRoute.Net net() {
            return net;
        }

        public String lastGood(String pcId, String key) {
            return good.getOrDefault(pcId + "|" + key, "");
        }

        public void setLastGood(String pcId, String key, String ep) {
            good.put(pcId + "|" + key, ep);
        }
    }

    @Before
    public void reset() {
        KynthosRoute.resetAll();
    }

    @After
    public void clear() {
        KynthosRoute.setHost(null);
        KynthosRoute.resetAll();
    }

    @Test
    public void aPhoneOnThePcHotspotPicksTheHotspotEndpointFirst() {
        List<Endpoint> ranked = KynthosRoute.rank(ALL, wifi("192.168.137.23", true), true, null);
        assertEquals(HOTSPOT, ranked.get(0));
        assertEquals(TAIL, ranked.get(1));
    }

    @Test
    public void aPhoneOnMobileDataPicksTailscale() {
        List<Endpoint> ranked = KynthosRoute.rank(ALL, mobile(true), true, null);
        assertEquals(TAIL, ranked.get(0));
        assertFalse("link needs a matching subnet", ranked.contains(LINK));
    }

    @Test
    public void tailscaleIsDroppedWhenTheTunnelIsDown() {
        assertFalse(KynthosRoute.rank(ALL, mobile(false), true, null).contains(TAIL));
    }

    @Test
    public void aLinkEndpointIsUsedOnlyOnItsOwnSubnet() {
        assertTrue(KynthosRoute.rank(ALL, wifi("10.10.10.7", false), true, null).contains(LINK));
        assertFalse(KynthosRoute.rank(ALL, wifi("192.168.1.30", false), true, null).contains(LINK));
    }

    @Test
    public void tlsEndpointsAreUnusableWithoutAPinnedCertificate() {
        List<Endpoint> ranked = KynthosRoute.rank(ALL, wifi("192.168.1.30", true), false, null);
        assertEquals(Collections.singletonList(TAIL), ranked);
    }

    @Test
    public void aBadAddressGoesLast() {
        List<Endpoint> ranked = KynthosRoute.rank(ALL, wifi("192.168.1.30", true), true,
                new HashSet<>(Collections.singletonList(HOME.key())));
        assertEquals(HOME, ranked.get(ranked.size() - 1));
    }

    @Test
    public void theRaceRejectsAnAnswerFromAnotherPc() {
        KynthosRoute.Prober prober = ep -> ep.equals(HOME) ? "someoneelse" : (ep.equals(TAIL) ? "mypc" : "");
        HashSet<String> failed = new HashSet<>();
        Endpoint won = KynthosRoute.race(Arrays.asList(HOME, TAIL), prober, "mypc", 1000, failed);
        assertEquals(TAIL, won);
    }

    @Test
    public void theRaceReturnsNullWhenEveryoneIsAnotherPc() {
        KynthosRoute.Prober prober = ep -> "other";
        assertNull(KynthosRoute.race(Arrays.asList(HOME, TAIL), prober, "mypc", 1000, new HashSet<String>()));
    }

    @Test
    public void aFailingProbeDoesNotBlockAWorkingOne() {
        KynthosRoute.Prober prober = ep -> {
            if (ep.equals(HOME)) throw new IOException("timeout");
            return "mypc";
        };
        assertEquals(HOTSPOT, KynthosRoute.race(Arrays.asList(HOME, HOTSPOT), prober, "mypc", 1000, new HashSet<String>()));
    }

    @Test
    public void idMatchingIgnoresCaseAndAbsentIds() {
        assertTrue(KynthosRoute.idMatches("ABC", "abc"));
        assertTrue(KynthosRoute.idMatches("", "abc"));
        assertTrue(KynthosRoute.idMatches("abc", ""));
        assertFalse(KynthosRoute.idMatches("abc", "abd"));
    }

    @Test
    public void twoPcsNeverShareAddressesOrAWinner() {
        FakeHost host = new FakeHost();
        Endpoint aHome = Endpoint.of("192.168.1.101", 47110, "home", 24, true);
        Endpoint bHome = Endpoint.of("192.168.1.50", 47110, "home", 24, true);
        host.eps.put("pcA", Collections.singletonList(aHome));
        host.eps.put("pcB", Collections.singletonList(bHome));
        host.net = wifi("192.168.1.30", false);
        KynthosRoute.setHost(host);
        List<String> probed = new ArrayList<>();
        KynthosRoute.Prober prober = ep -> {
            synchronized (probed) { probed.add(ep.key()); }
            return ep.equals(aHome) ? "pcA" : "pcB";
        };
        Endpoint a = KynthosRoute.forPc("pcA").repick(host.net, host.endpoints("pcA"), true, "pcA", prober);
        Endpoint b = KynthosRoute.forPc("pcB").repick(host.net, host.endpoints("pcB"), true, "pcB", prober);
        assertEquals(aHome, a);
        assertEquals(bHome, b);
        assertEquals(aHome.key(), host.good.get("pcA|ssid:x"));
        assertEquals(bHome.key(), host.good.get("pcB|ssid:x"));
        // Each PC's current route is its own.
        assertEquals(aHome, KynthosRoute.forPc("pcA").current(host.net, host.endpoints("pcA"), true));
        assertEquals(bHome, KynthosRoute.forPc("pcB").current(host.net, host.endpoints("pcB"), true));
        // An unknown PC has no route and never borrows another's addresses.
        assertNull(KynthosRoute.forPc("pcC").current(host.net, host.endpoints("pcC"), true));
    }

    @Test
    public void theWinnerIsRememberedPerNetworkAndReusedWithoutProbing() {
        FakeHost host = new FakeHost();
        host.eps.put("pcA", Arrays.asList(HOME, HOTSPOT));
        host.good.put("pcA|ssid:x", HOTSPOT.key());
        host.net = wifi("192.168.137.9", false);
        KynthosRoute.setHost(host);
        assertEquals(HOTSPOT, KynthosRoute.forPc("pcA").current(host.net, host.endpoints("pcA"), true));
        // Another network has no saved winner.
        KynthosRoute.Net other = new KynthosRoute.Net(host.net.links, false, "ssid:other");
        assertNull(KynthosRoute.forPc("pcA").current(other, host.endpoints("pcA"), true));
    }

    @Test
    public void aFailedAddressIsDemotedForThatPcOnly() {
        FakeHost host = new FakeHost();
        host.eps.put("pcA", Collections.singletonList(HOME));
        host.eps.put("pcB", Collections.singletonList(HOME));
        host.good.put("pcA|ssid:x", HOME.key());
        host.good.put("pcB|ssid:x", HOME.key());
        host.net = wifi("192.168.1.30", false);
        KynthosRoute.setHost(host);
        KynthosRoute.forPc("pcA").noteFailed(HOME);
        assertNull(KynthosRoute.forPc("pcA").current(host.net, host.endpoints("pcA"), true));
        assertEquals(HOME, KynthosRoute.forPc("pcB").current(host.net, host.endpoints("pcB"), true));
    }

    private static okhttp3.Response ok(okhttp3.Request req) {
        return new okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200)
                .message("OK").build();
    }

    private static okhttp3.Request status() {
        return new okhttp3.Request.Builder().url("https://192.168.137.1:47110/api/v1/status").get().build();
    }

    @Test
    public void aDeadHotspotAddressFallsBackToTheHomeAddress() throws IOException {
        FakeHost host = new FakeHost();
        host.eps.put("pcA", Arrays.asList(HOTSPOT, HOME));
        host.good.put("pcA|ssid:x", HOTSPOT.key());
        host.net = wifi("192.168.137.23", false);
        KynthosRoute.setHost(host);
        KynthosRoute.Prober prober = ep -> {
            if (ep.equals(HOTSPOT)) throw new IOException("refused");
            return "pcA";
        };
        List<String> sent = new ArrayList<>();
        KynthosRoute.Sender sender = (r, ep) -> {
            sent.add(ep.key());
            if (ep.equals(HOTSPOT)) throw new java.net.ConnectException("refused");
            return ok(r);
        };
        Endpoint[] used = {null};
        KynthosRoute.forPc("pcA").execute(status(), HOTSPOT, true, "pcA", prober, sender, used);
        assertEquals(HOME, used[0]);
        assertEquals(Arrays.asList(HOTSPOT.key(), HOME.key()), sent);
    }

    @Test
    public void everyOtherAddressIsTriedEvenWhenThePickerIsPaused() throws IOException {
        FakeHost host = new FakeHost();
        host.eps.put("pcA", Arrays.asList(HOTSPOT, HOME));
        host.net = wifi("192.168.137.23", false);
        KynthosRoute.setHost(host);
        KynthosRoute route = KynthosRoute.forPc("pcA");
        // A first race finds nobody, which pauses probing for this network.
        assertNull(route.repick(host.net, host.endpoints("pcA"), true, "pcA", ep -> { throw new IOException("x"); }));
        KynthosRoute.Prober prober = ep -> ep.equals(HOME) ? "pcA" : null;
        KynthosRoute.Sender sender = (r, ep) -> {
            if (!ep.equals(HOME)) throw new java.net.ConnectException("refused");
            return ok(r);
        };
        Endpoint[] used = {null};
        route.execute(status(), HOTSPOT, true, "pcA", prober, sender, used);
        assertEquals(HOME, used[0]);
    }

    @Test
    public void theFallbackNeverLandsOnAnotherPc() {
        FakeHost host = new FakeHost();
        host.eps.put("pcA", Arrays.asList(HOTSPOT, HOME));
        host.net = wifi("192.168.137.23", false);
        KynthosRoute.setHost(host);
        KynthosRoute.Prober prober = ep -> "someoneElse";
        KynthosRoute.Sender sender = (r, ep) -> {
            if (ep.equals(HOTSPOT)) throw new java.net.ConnectException("refused");
            return ok(r);
        };
        try {
            KynthosRoute.forPc("pcA").execute(status(), HOTSPOT, true, "pcA", prober, sender, null);
            org.junit.Assert.fail("should not reach another PC");
        } catch (IOException expected) {
            assertTrue(expected instanceof java.net.ConnectException);
        }
    }
}
