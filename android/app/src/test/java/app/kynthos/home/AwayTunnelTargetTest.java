package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class AwayTunnelTargetTest {
    private static final String HOME = "192.168.1.21";
    private static final String TUNNEL = "100.64.0.11";

    @Test
    public void awayWithTunnelUpGoesToTheTunnelAddress() {
        assertEquals(TUNNEL, KynthosAddress.awayTunnelTarget(HOME, false, true, TUNNEL));
    }

    @Test
    public void atHomeKeepsTheHomeAddress() {
        assertNull(KynthosAddress.awayTunnelTarget(HOME, true, true, TUNNEL));
    }

    @Test
    public void tunnelDownKeepsTheHomeAddress() {
        assertNull(KynthosAddress.awayTunnelTarget(HOME, false, false, TUNNEL));
    }

    @Test
    public void unknownTunnelAddressKeepsTheHomeAddress() {
        assertNull(KynthosAddress.awayTunnelTarget(HOME, false, true, null));
    }

    @Test
    public void aNonAwayAddressIsNeverUsedAsTheTunnel() {
        assertNull(KynthosAddress.awayTunnelTarget(HOME, false, true, "192.168.1.23"));
    }

    @Test
    public void aCallNotAimedAtAHomeAddressIsLeftAlone() {
        assertNull(KynthosAddress.awayTunnelTarget(TUNNEL, false, true, TUNNEL));
    }
}
