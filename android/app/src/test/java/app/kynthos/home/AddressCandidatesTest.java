package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class AddressCandidatesTest {
    private static final String STALE = "10.143.112.112";

    @Test
    public void staleOnlyAddressGainsTheLearnedLanThenTheLearnedTunnel() {
        List<String> lan = AddressCandidates.lan(Arrays.asList("192.168.1.21"), true);
        String tunnel = AddressCandidates.tunnel("100.64.0.11", true);

        List<String> all = AddressCandidates.ordered(lan, tunnel, Arrays.asList(STALE));

        assertEquals(Arrays.asList("192.168.1.21", "100.64.0.11", STALE), all);
    }

    @Test
    public void aLearnedAddressThatIsNotPrivateIsRejected() {
        List<String> lan = AddressCandidates.lan(
                Arrays.asList("8.8.8.8", "127.0.0.1", "169.254.3.4", "100.64.0.11", "192.168.1.21"), true);
        assertEquals(Arrays.asList("192.168.1.21"), lan);
    }

    @Test
    public void aTunnelAddressOutsideTheTunnelRangeIsRejected() {
        assertNull(AddressCandidates.tunnel("192.168.1.21", true));
        assertNull(AddressCandidates.tunnel("100.128.0.1", true));
        assertNull(AddressCandidates.tunnel("pc.example.com", true));
        assertNull(AddressCandidates.tunnel(null, true));
    }

    @Test
    public void nothingIsLearnedFromAnUnauthenticatedSource() {
        assertTrue(AddressCandidates.lan(Arrays.asList("192.168.1.21"), false).isEmpty());
        assertNull(AddressCandidates.tunnel("100.64.0.11", false));
        assertEquals(Arrays.asList(STALE), AddressCandidates.ordered(
                AddressCandidates.lan(Arrays.asList("192.168.1.21"), false),
                AddressCandidates.tunnel("100.64.0.11", false), Arrays.asList(STALE)));
    }

    @Test
    public void duplicatesAreDroppedKeepingTheFirstPlace() {
        List<String> lan = AddressCandidates.lan(Arrays.asList("192.168.1.21", " 192.168.1.21 "), true);
        assertEquals(Arrays.asList("192.168.1.21"), lan);

        List<String> all = AddressCandidates.ordered(lan, "100.64.0.11",
                Arrays.asList(STALE, "192.168.1.21", "100.64.0.11", null, STALE));
        assertEquals(Arrays.asList("192.168.1.21", "100.64.0.11", STALE), all);
    }

    @Test
    public void pairedAtHomeTheStreamStillGetsTheTunnelAddressFromThePairing() {
        // Paired on the home Wi-Fi: the home address is the main one, the tunnel one is the alternative.
        assertEquals("100.64.0.11", AddressCandidates.pairedTunnel("192.168.1.21", "100.64.0.11"));
        // Paired over the tunnel: the main address is the tunnel one.
        assertEquals("100.64.0.11", AddressCandidates.pairedTunnel("100.64.0.11", "192.168.1.21"));
    }

    @Test
    public void aPairingWithoutATunnelAddressGivesNone() {
        assertNull(AddressCandidates.pairedTunnel("192.168.1.21", ""));
        assertNull(AddressCandidates.pairedTunnel("192.168.1.21", "100.128.0.1"));
        assertNull(AddressCandidates.pairedTunnel("pc.example.com", null));
        assertNull(AddressCandidates.pairedTunnel(null, null));
    }

    @Test
    public void emptyAndNullInputsGiveAnEmptyList() {
        assertTrue(AddressCandidates.lan(null, true).isEmpty());
        assertTrue(AddressCandidates.ordered(Collections.<String>emptyList(), null, null).isEmpty());
    }

    @Test
    public void gatewaysAreAppendedAfterLanKeepingOrder() {
        List<String> lan = AddressCandidates.withGateways(
                Arrays.asList("192.168.1.21", "10.0.0.5"),
                Arrays.asList("192.168.137.1", "172.16.0.1"));
        assertEquals(Arrays.asList("192.168.1.21", "10.0.0.5", "192.168.137.1", "172.16.0.1"), lan);

        List<String> all = AddressCandidates.ordered(lan, "100.64.0.11", Arrays.asList(STALE));
        assertEquals(Arrays.asList("192.168.1.21", "10.0.0.5", "192.168.137.1", "172.16.0.1", "100.64.0.11", STALE),
                all);
    }

    @Test
    public void duplicateGatewaysAreSkippedKeepingFirstPlace() {
        List<String> lan = AddressCandidates.withGateways(
                Arrays.asList("192.168.137.1", "192.168.1.21"),
                Arrays.asList("192.168.137.1", " 192.168.1.21 ", "192.168.50.1", "192.168.50.1"));
        assertEquals(Arrays.asList("192.168.137.1", "192.168.1.21", "192.168.50.1"), lan);
    }

    @Test
    public void nonPrivateNullAndBlankGatewaysAreDropped() {
        List<String> lan = AddressCandidates.withGateways(
                Arrays.asList("192.168.1.21"),
                Arrays.asList(null, "", "   ", "0.0.0.0", "8.8.8.8", "127.0.0.1",
                        "169.254.3.4", "100.64.0.1", "not-an-ip", " 192.168.137.1 "));
        assertEquals(Arrays.asList("192.168.1.21", "192.168.137.1"), lan);
    }

    @Test
    public void nullListsInWithGatewaysGiveValidRemainingEntries() {
        assertEquals(Arrays.asList("192.168.137.1"),
                AddressCandidates.withGateways(null, Arrays.asList("192.168.137.1")));
        assertEquals(Arrays.asList("192.168.1.21"),
                AddressCandidates.withGateways(Arrays.asList("192.168.1.21"), null));
        assertTrue(AddressCandidates.withGateways(null, null).isEmpty());
    }
}
