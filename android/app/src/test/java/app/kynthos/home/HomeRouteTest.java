package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class HomeRouteTest {
    private static HomeRoute.Link link(String ip, int prefix) {
        return new HomeRoute.Link(ip, prefix);
    }

    @Test
    public void aDeviceOnThePcsSubnetReachesItAtItsHomeAddress() {
        String ip = HomeRoute.choose(Arrays.asList("192.168.1.21"), Arrays.asList(link("192.168.1.22", 24)));
        assertEquals("192.168.1.21", ip);
    }

    @Test
    public void theHomeAddressOfTheSubnetTheDeviceIsOnIsChosenAmongSeveral() {
        // The PC also has a hotspot adapter (192.168.137.1); the TV is on the router's network.
        String ip = HomeRoute.choose(Arrays.asList("192.168.137.1", "192.168.1.21"), Arrays.asList(link("192.168.1.22", 24)));
        assertEquals("192.168.1.21", ip);
    }

    @Test
    public void theNetworkPrefixOfTheLinkDecidesNotAFixedTwentyFour() {
        // A /16 home network: 10.0.5.9 and 10.0.2.20 share it, though not their /24.
        assertEquals("10.0.2.20", HomeRoute.choose(Arrays.asList("10.0.2.20"), Arrays.asList(link("10.0.5.9", 16))));
        assertNull(HomeRoute.choose(Arrays.asList("10.0.2.20"), Arrays.asList(link("10.0.5.9", 24))));
    }

    @Test
    public void awayFromHomeThereIsNoHomeAddress() {
        assertNull(HomeRoute.choose(Arrays.asList("192.168.1.21"), Arrays.asList(link("172.20.10.4", 28))));
        assertNull(HomeRoute.choose(Arrays.asList("192.168.1.21"), Collections.emptyList()));
    }

    @Test
    public void theAwayNetworkAndLoopbackNeverCountAsHome() {
        // The tunnel's own address is on the PC's away address range, so it is never a home match.
        assertNull(HomeRoute.choose(Arrays.asList("100.64.0.11"), Arrays.asList(link("100.64.0.24", 10))));
        assertNull(HomeRoute.choose(Arrays.asList("127.0.0.1"), Arrays.asList(link("127.0.0.2", 8))));
        assertNull(HomeRoute.choose(Arrays.asList("169.254.3.4"), Arrays.asList(link("169.254.9.9", 16))));
    }

    @Test
    public void nothingKnownAboutThePcMeansNoHomeAddress() {
        assertNull(HomeRoute.choose(null, Arrays.asList(link("192.168.1.22", 24))));
        assertNull(HomeRoute.choose(Collections.emptyList(), Arrays.asList(link("192.168.1.22", 24))));
        assertNull(HomeRoute.choose(Arrays.asList("192.168.1.21"), null));
    }

    @Test
    public void garbageAddressesAreIgnored() {
        assertEquals("192.168.1.21", HomeRoute.choose(Arrays.asList("not-an-ip", "", "192.168.1.21"),
                Arrays.asList(link("fe80::1", 64), link("192.168.1.22", 24))));
    }
}
