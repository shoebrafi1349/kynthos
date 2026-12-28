package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class WakeTest {
    @Test
    public void packetIsSixFFThenTheMacSixteenTimes() {
        byte[] p = KynthosWake.magicPacket("AA:BB:CC:DD:EE:01");
        assertEquals(102, p.length);
        for (int i = 0; i < 6; i++) assertEquals((byte) 0xFF, p[i]);
        byte[] mac = {(byte) 0xAA, (byte) 0xBB, (byte) 0xCC, (byte) 0xDD, (byte) 0xEE, 0x01};
        for (int r = 0; r < 16; r++) {
            assertArrayEquals(mac, Arrays.copyOfRange(p, 6 + r * 6, 12 + r * 6));
        }
    }

    @Test
    public void macAcceptsDashesLowerCaseAndBareHex() {
        byte[] a = KynthosWake.magicPacket("aa-bb-cc-dd-ee-01");
        assertArrayEquals(KynthosWake.magicPacket("AA:BB:CC:DD:EE:01"), a);
        assertArrayEquals(a, KynthosWake.magicPacket("aabbccddee01"));
    }

    @Test
    public void badMacsGiveNoPacket() {
        assertNull(KynthosWake.magicPacket(null));
        assertNull(KynthosWake.magicPacket(""));
        assertNull(KynthosWake.magicPacket("AA:BB:CC:DD:EE"));
        assertNull(KynthosWake.magicPacket("AA:BB:CC:DD:EE:ZZ"));
    }

    @Test
    public void ipv4Check() {
        assertTrue(KynthosWake.isIpv4("192.168.1.255"));
        assertFalse(KynthosWake.isIpv4("192.168.1"));
        assertFalse(KynthosWake.isIpv4("192.168.1.256"));
        assertFalse(KynthosWake.isIpv4("fe80::1"));
        assertFalse(KynthosWake.isIpv4(null));
    }

    @Test
    public void targetsUseTheSavedBroadcastAndAlwaysTheLimitedOne() {
        assertEquals(Arrays.asList("192.168.1.255", "255.255.255.255"),
                KynthosWake.targets(Collections.singletonList("192.168.1.255"), Collections.singletonList("10.0.0.5")));
    }

    @Test
    public void targetsGuessASlash24WhenThePcDidNotSayBroadcast() {
        assertEquals(Arrays.asList("192.168.1.255", "255.255.255.255"),
                KynthosWake.targets(null, Collections.singletonList("192.168.1.20")));
    }

    @Test
    public void targetsWithNothingKnownIsJustTheLimitedBroadcast() {
        assertEquals(Collections.singletonList("255.255.255.255"), KynthosWake.targets(null, null));
    }

    @Test
    public void targetsHaveNoDuplicatesAndSkipJunk() {
        assertEquals(Arrays.asList("192.168.1.255", "255.255.255.255"),
                KynthosWake.targets(Arrays.asList("192.168.1.255", "192.168.1.255", "junk", "255.255.255.255"), null));
    }

    // ---- Is this the home subnet? ----

    @Test
    public void sameSubnetUsesThePrefixLength() {
        assertTrue(KynthosWake.sameSubnet("192.168.1.40", 24, "192.168.1.20"));
        assertFalse(KynthosWake.sameSubnet("192.168.1.40", 24, "192.168.2.20"));
        assertTrue(KynthosWake.sameSubnet("192.168.1.40", 16, "192.168.2.20"));
        assertTrue(KynthosWake.sameSubnet("10.0.5.9", 8, "10.200.1.1"));
    }

    @Test
    public void sameSubnetRefusesJunkAndBadPrefixes() {
        assertFalse(KynthosWake.sameSubnet(null, 24, "192.168.1.20"));
        assertFalse(KynthosWake.sameSubnet("192.168.1.40", 24, "junk"));
        assertFalse(KynthosWake.sameSubnet("192.168.1.40", 0, "10.0.0.1"));
        assertFalse(KynthosWake.sameSubnet("192.168.1.40", 33, "192.168.1.20"));
    }

    @Test
    public void aSubnetWithoutThePcOrItsBroadcastIsNotHome() {
        java.util.List<String> lan = Collections.singletonList("192.168.1.20");
        assertTrue(KynthosWake.onSavedSubnet("192.168.1.40", 24, lan, null));
        assertFalse(KynthosWake.onSavedSubnet("192.168.0.40", 24, lan, null));
        assertFalse(KynthosWake.onSavedSubnet("10.1.2.3", 24, lan, null));
    }

    @Test
    public void aSavedBroadcastAddressAlsoMatches() {
        java.util.List<String> bc = Collections.singletonList("192.168.1.255");
        assertTrue(KynthosWake.onSavedSubnet("192.168.1.40", 24, null, bc));
        assertFalse(KynthosWake.onSavedSubnet("192.168.7.40", 24, null, bc));
    }

    @Test
    public void theLimitedBroadcastNeverMakesAnyWifiHome() {
        java.util.List<String> bc = Collections.singletonList("255.255.255.255");
        assertFalse(KynthosWake.onSavedSubnet("192.168.1.40", 24, null, bc));
    }

    @Test
    public void nothingSavedMeansNotKnownToBeHome() {
        assertFalse(KynthosWake.onSavedSubnet("192.168.1.40", 24, null, null));
        assertFalse(KynthosWake.onSavedSubnet("192.168.1.40", 24, Collections.emptyList(), Collections.emptyList()));
    }

    @Test
    public void anAwayNetworkAddressInTheSavedListIsIgnored() {
        java.util.List<String> lan = Arrays.asList("100.64.0.11", "192.168.1.20");
        assertFalse(KynthosWake.onSavedSubnet("100.64.0.12", 10, lan, null));
        assertTrue(KynthosWake.onSavedSubnet("192.168.1.40", 24, lan, null));
    }

    @Test
    public void aFreshPhoneUsesItsPairedHomeAddressUntilThePcHasReported() {
        java.util.List<String> none = Collections.emptyList();
        java.util.List<String> lan = KynthosWake.lanOrPaired(none, none, "192.168.1.21", "");
        assertEquals(Collections.singletonList("192.168.1.21"), lan);
        assertTrue(KynthosWake.onSavedSubnet("192.168.1.40", 24, lan, none));
    }

    @Test
    public void aTunnelOrNamePairingGivesNoHomeAddress() {
        java.util.List<String> none = Collections.emptyList();
        assertTrue(KynthosWake.lanOrPaired(none, none, "100.64.0.11", "kynthos.example.ts.net").isEmpty());
        assertTrue(KynthosWake.lanOrPaired(null, null, null, null).isEmpty());
    }

    @Test
    public void whatThePcReportedIsNotMixedWithThePairedAddress() {
        java.util.List<String> saved = Collections.singletonList("192.168.1.23");
        assertEquals(saved, KynthosWake.lanOrPaired(saved, Collections.<String>emptyList(), "192.168.1.21", ""));
    }
}
