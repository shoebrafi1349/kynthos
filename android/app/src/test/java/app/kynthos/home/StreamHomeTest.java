package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class StreamHomeTest {
    private static Set<String> pc(String... prefixes) {
        return new HashSet<>(Arrays.asList(prefixes));
    }

    @Test
    public void anAddressInTheSameHomeNetworkMatches() {
        assertTrue(StreamProfile.inSameNetwork(pc("192.168.1."), Arrays.asList("192.168.1.4")));
    }

    @Test
    public void aVpnAddressAloneDoesNotMatchButTheWifiAddressBesideItDoes() {
        Set<String> home = pc("192.168.1.");
        assertFalse(StreamProfile.inSameNetwork(home, Collections.singletonList("172.18.11.218")));
        assertTrue(StreamProfile.inSameNetwork(home, Arrays.asList("172.18.11.218", "192.168.1.4")));
    }

    @Test
    public void anotherHomeNetworkDoesNotMatch() {
        assertFalse(StreamProfile.inSameNetwork(pc("192.168.1."), Arrays.asList("192.168.0.4")));
        assertFalse(StreamProfile.inSameNetwork(pc("192.168.1."), Arrays.asList("192.168.10.4")));
    }

    @Test
    public void unknownPcAddressesNeverMatchHere() {
        assertFalse(StreamProfile.inSameNetwork(null, Arrays.asList("192.168.1.4")));
        assertFalse(StreamProfile.inSameNetwork(pc(), Arrays.asList("192.168.1.4")));
    }

    @Test
    public void badAddressesAreSkipped() {
        assertFalse(StreamProfile.inSameNetwork(pc("192.168.1."), Arrays.asList(null, "nohost")));
    }
}
