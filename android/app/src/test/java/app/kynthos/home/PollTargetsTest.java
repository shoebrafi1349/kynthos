package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** the stream engine polling addresses: two PCs never cross, a wrong uuid is dropped, no match means no Kynthos address. */
public class PollTargetsTest {
    private static Endpoint ep(String ip, String role) {
        return Endpoint.of(ip, 47110, role, 24, null);
    }

    private static final class Fake implements PollTargets.Source {
        final List<String> ids = new ArrayList<>();
        final Map<String, String> uuids = new HashMap<>();
        final Map<String, List<Endpoint>> eps = new HashMap<>();
        final Map<String, String> tunnels = new HashMap<>();

        Fake add(String id, String uuid, Endpoint... list) {
            ids.add(id);
            uuids.put(id, uuid);
            eps.put(id, Arrays.asList(list));
            return this;
        }

        @Override public List<String> pcIds() { return ids; }
        @Override public String hostUuid(String pcId) { return uuids.get(pcId); }
        @Override public List<Endpoint> endpoints(String pcId) { return eps.get(pcId); }
        @Override public String fallbackTunnel(String pcId) { return tunnels.get(pcId); }
    }

    private Fake twoPcs() {
        return new Fake()
                .add("laptop0000000001", "uuid-laptop",
                        ep("192.168.1.102", "home"), ep("100.64.0.21", "tailscale"))
                .add("desktop000000002", "uuid-desktop",
                        ep("192.168.1.101", "home"), ep("192.168.137.1", "hotspot"),
                        ep("100.64.0.20", "tailscale"), ep("10.10.10.1", "link"));
    }

    @Test
    public void eachComputerGetsOnlyItsOwnPcsAddresses() {
        Fake f = twoPcs();
        PollTargets.Plan a = PollTargets.planFor(f, PollTargets.pcIdForUuid(f, "uuid-laptop"));
        PollTargets.Plan b = PollTargets.planFor(f, PollTargets.pcIdForUuid(f, "uuid-desktop"));
        assertEquals(Arrays.asList("192.168.1.102"), a.lan);
        assertEquals("100.64.0.21", a.tunnel);
        assertEquals(Arrays.asList("192.168.1.101", "192.168.137.1"), b.lan);
        assertEquals("100.64.0.20", b.tunnel);
        assertFalse(b.lan.contains("192.168.1.102"));
        assertFalse(a.lan.contains("192.168.1.101"));
    }

    @Test
    public void cableAddressIsNeverPolled() {
        Fake f = twoPcs();
        PollTargets.Plan b = PollTargets.planFor(f, "desktop000000002");
        assertFalse(b.lan.contains("10.10.10.1"));
    }

    @Test
    public void computerWithNoMatchingPcGetsNothing() {
        Fake f = twoPcs();
        assertNull(PollTargets.pcIdForUuid(f, "uuid-friend"));
        assertNull(PollTargets.pcIdForUuid(f, ""));
        assertNull(PollTargets.pcIdForUuid(f, null));
        assertNull(PollTargets.planFor(f, null));
        assertNull(PollTargets.planFor(f, "nobody"));
    }

    @Test
    public void unsavedHostUuidDoesNotMatchAnotherPc() {
        Fake f = twoPcs();
        f.uuids.put("desktop000000002", "");
        assertNull(PollTargets.pcIdForUuid(f, ""));
        assertEquals("laptop0000000001", PollTargets.pcIdForUuid(f, "uuid-laptop"));
    }

    @Test
    public void tunnelFallsBackToPairingAddress() {
        Fake f = new Fake().add("p", "u", ep("192.168.1.101", "home"));
        f.tunnels.put("p", "100.64.0.20");
        assertEquals("100.64.0.20", PollTargets.planFor(f, "p").tunnel);
    }

    @Test
    public void answerWithDifferentUuidIsDropped() {
        assertTrue(PollTargets.answerMatches("u1", "", "u1"));
        assertFalse(PollTargets.answerMatches("u1", "", "u2"));
        assertFalse(PollTargets.answerMatches("u1", "u1", null));
        assertFalse(PollTargets.answerMatches("u1", "u1", ""));
    }

    @Test
    public void newComputerBoundToPcMustAnswerWithThatPcsUuid() {
        assertTrue(PollTargets.answerMatches(null, "uuid-desktop", "uuid-desktop"));
        assertFalse(PollTargets.answerMatches(null, "uuid-desktop", "uuid-laptop"));
        assertFalse(PollTargets.answerMatches("", "uuid-desktop", "uuid-laptop"));
        // Nothing saved yet for the PC: the first answer is taken (and then saved).
        assertTrue(PollTargets.answerMatches(null, "", "uuid-desktop"));
    }
}
