package app.kynthos.stream.nvstream.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ComputerDetailsTest {
    private static ComputerDetails withLocal(String ip) {
        ComputerDetails d = new ComputerDetails();
        d.localAddress = new ComputerDetails.AddressTuple(ip, 47989);
        return d;
    }

    @Test
    public void aHostPolledThroughTheTunnelDoesNotMakeTheTunnelItsLocalAddress() {
        ComputerDetails known = withLocal("192.168.1.21");
        known.update(withLocal("100.64.0.11"));
        assertEquals("192.168.1.21", known.localAddress.address);
    }

    @Test
    public void aHomeAddressReportedByTheHostIsKept() {
        ComputerDetails known = withLocal("192.168.1.99");
        known.update(withLocal("192.168.1.21"));
        assertEquals("192.168.1.21", known.localAddress.address);
    }

    @Test
    public void loopbackIsStillIgnored() {
        ComputerDetails known = withLocal("192.168.1.21");
        known.update(withLocal("127.0.0.1"));
        assertEquals("192.168.1.21", known.localAddress.address);
    }

    @Test
    public void onlyTheTunnelRangeIsATunnelAddress() {
        assertTrue(ComputerDetails.isTunnelAddress("100.64.0.1"));
        assertTrue(ComputerDetails.isTunnelAddress("100.127.255.254"));
        assertFalse(ComputerDetails.isTunnelAddress("100.63.255.255"));
        assertFalse(ComputerDetails.isTunnelAddress("100.128.0.1"));
        assertFalse(ComputerDetails.isTunnelAddress("192.168.1.21"));
        assertFalse(ComputerDetails.isTunnelAddress("my-pc.local"));
        assertFalse(ComputerDetails.isTunnelAddress(null));
    }
}
