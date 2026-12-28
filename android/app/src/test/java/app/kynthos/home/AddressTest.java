package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/** Which connection each address gets, and what is accepted from discovery results and links. */
public class AddressTest {
    private static final String FP = "122587218806246c8c1e335f1eb3a387df832aad080f090b9ef158de5617584a";

    @Test
    public void homeAddressesUseThePinnedConnectionAndTheAwayNetworkStaysPlain() {
        assertTrue(KynthosAddress.useTls("192.168.1.20", FP));
        assertTrue(KynthosAddress.useTls("10.1.2.3", FP));
        assertTrue(KynthosAddress.useTls("172.20.0.4", FP));
        assertTrue(KynthosAddress.useTls("my-laptop.local", FP));
        assertFalse(KynthosAddress.useTls("100.64.0.11", FP, true));
        assertFalse(KynthosAddress.useTls("192.168.1.20", "", true));
        assertFalse(KynthosAddress.useTls("192.168.1.20", null, true));
    }

    @Test
    public void plainTextIsAllowedOnlyWhereTheConnectionIsAlreadyPrivate() {
        assertTrue(KynthosAddress.plainAllowed("100.64.0.11", true));
        assertTrue(KynthosAddress.plainAllowed("100.64.0.1", true));
        assertTrue(KynthosAddress.plainAllowed("100.127.255.254", true));
        assertTrue(KynthosAddress.plainAllowed("127.0.0.1", true));
        assertTrue(KynthosAddress.plainAllowed("10.0.2.2", true));
        assertFalse(KynthosAddress.plainAllowed("100.128.0.1", true));
        assertFalse(KynthosAddress.plainAllowed("100.63.255.255", true));
        assertFalse(KynthosAddress.plainAllowed("192.168.1.20", true));
        assertFalse(KynthosAddress.plainAllowed("10.0.0.7", true));
        assertFalse(KynthosAddress.plainAllowed("pc.local", true));
        assertFalse(KynthosAddress.plainAllowed("example.com", true));
        assertFalse(KynthosAddress.plainAllowed("", true));
        assertFalse(KynthosAddress.plainAllowed(null, true));
    }

    @Test
    public void namesNeverGetPlainTextEvenWhenAVpnIsUp() {
        assertFalse(KynthosAddress.plainAllowed("my-pc.tail1234.ts.net", true));
        assertFalse(KynthosAddress.plainAllowed("mypc", true));
        assertFalse(KynthosAddress.plainAllowed("134744072", true));
        assertTrue(KynthosAddress.useTls("mypc", FP, true));
        assertTrue(KynthosAddress.useTls("my-pc.tail1234.ts.net", FP, true));
    }

    @Test
    public void theAwayNetworkGetsPlainTextOnlyWhileAVpnIsUp() {
        assertTrue(KynthosAddress.plainAllowed("100.64.0.11", true));
        assertFalse(KynthosAddress.plainAllowed("100.64.0.11", false));
        assertFalse(KynthosAddress.useTls("100.64.0.11", FP, true));
        // No VPN: with a pin the pinned path is used, without one nothing goes out as plain text.
        assertTrue(KynthosAddress.useTls("100.64.0.11", FP, false));
        assertFalse(KynthosAddress.useTls("100.64.0.11", "", false));
        assertFalse(KynthosAddress.plainAllowed("100.64.0.11", false));
        // This device and the emulator are not VPN dependent.
        assertTrue(KynthosAddress.plainAllowed("127.0.0.1", false));
        assertTrue(KynthosAddress.plainAllowed("10.0.2.2", false));
    }

    @Test
    public void theDeviceCheckDecidesWhenNoStateIsGiven() {
        try {
            KynthosAddress.setVpnProbe(() -> true);
            assertTrue(KynthosAddress.plainAllowed("100.64.0.11"));
            KynthosAddress.setVpnProbe(() -> false);
            assertFalse(KynthosAddress.plainAllowed("100.64.0.11"));
            KynthosAddress.setVpnProbe(() -> { throw new SecurityException("no"); });
            assertFalse(KynthosAddress.plainAllowed("100.64.0.11"));
        } finally {
            KynthosAddress.setVpnProbe(null);
        }
    }

    @Test
    public void aTypedAddressMustBeARealHomeOrAwayIpv4OrAName() {
        assertTrue(KynthosAddress.isAcceptableTypedTarget("192.168.1.20"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("10.0.0.5"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("172.20.0.4"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("100.64.0.11"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("10.0.2.2"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("my-laptop.local"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("my-pc.tail1234.ts.net"));
        assertTrue(KynthosAddress.isAcceptableTypedTarget("mypc"));
    }

    @Test
    public void aTypedAddressThatCouldReachAPublicHostIsRefused() {
        assertFalse(KynthosAddress.isAcceptableTypedTarget("134744072"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("0x08080808"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("0x8.0x8.0x8.0x8"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("8.8.8.8"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("1.2.3"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("010.1.1.1"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("192.168.01.20"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("example.com"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("::1"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("[fe80::1]"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("fe80::1"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget("a..local"));
        assertFalse(KynthosAddress.isAcceptableTypedTarget(""));
        assertFalse(KynthosAddress.isAcceptableTypedTarget(null));
    }

    @Test
    public void aTypedNameAndTheTypedDigitFormsNeverGetPlainText() {
        assertFalse(KynthosAddress.plainAllowed("mypc", true));
        assertFalse(KynthosAddress.plainAllowed("my-laptop.local", true));
        assertFalse(KynthosAddress.plainAllowed("0x08080808", true));
        assertTrue(KynthosAddress.useTls("mypc", FP, false));
        assertTrue(KynthosAddress.useTls("my-laptop.local", FP, false));
    }

    @Test
    public void theSharedApiClientNeverFollowsRedirects() {
        okhttp3.OkHttpClient c = new KynthosApi(new KynthosConfig("127.0.0.1", 47110, "t")).sharedClient();
        assertFalse(c.followRedirects());
        assertFalse(c.followSslRedirects());
    }

    @Test
    public void onlyHomeAndAwayAddressesAreAcceptedFromDiscovery() {
        assertNotNull(KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, null));
        assertNotNull(KynthosPcInfo.fromTxt("PC", "100.64.0.11", 47110, null));
        assertNull(KynthosPcInfo.fromTxt("PC", "8.8.8.8", 47110, null));
        assertNull(KynthosPcInfo.fromTxt("PC", "203.0.113.9", 47110, null));
        assertNull(KynthosPcInfo.fromTxt("PC", "not-an-ip", 47110, null));
        assertNull(KynthosPcInfo.fromTxt("PC", "192.168.1.20", 70000, null));
    }

    @Test
    public void ipv4ParsingRejectsLookAlikes() {
        assertNull(KynthosAddress.ipv4("192.168.1"));
        assertNull(KynthosAddress.ipv4("192.168.1.256"));
        assertNull(KynthosAddress.ipv4("192.168.1.x"));
        assertNull(KynthosAddress.ipv4("1234.1.1.1"));
        assertNull(KynthosAddress.ipv4("192.168.1.1.1"));
        assertNull(KynthosAddress.ipv4(null));
    }

    @Test
    public void announcedNamesAreShortAndFreeOfMarkup() {
        Map<String, String> txt = new HashMap<>();
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 400; i++) longName.append('x');
        txt.put("name", longName.toString());
        KynthosPcInfo pc = KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt);
        assertNotNull(pc);
        assertEquals(60, pc.name.length());

        txt.put("name", "<b>Dad's</b> PC‮\n&amp;");
        pc = KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt);
        assertNotNull(pc);
        assertEquals("bDads/b PCamp;", pc.name);
        assertFalse(pc.name.contains("<"));
        assertFalse(pc.name.contains("‮"));
        assertFalse(pc.name.contains("\n"));
    }

    @Test
    public void aMalformedIdDropsTheSighting() {
        Map<String, String> txt = new HashMap<>();
        txt.put("id", "<script>");
        assertNull(KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt));
        txt.put("id", "3F9A1C7E5B2D4A60");
        KynthosPcInfo pc = KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt);
        assertNotNull(pc);
        assertEquals("3f9a1c7e5b2d4a60", pc.hostId);
        txt.put("id", "3f9a");
        assertNull(KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt));
    }

    @Test
    public void announcedFingerprintIsKeptOnlyWhenWellFormed() {
        Map<String, String> txt = new HashMap<>();
        txt.put("fp", FP);
        assertEquals(FP, KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt).fp);
        txt.put("fp", "nonsense");
        assertEquals("", KynthosPcInfo.fromTxt("PC", "192.168.1.20", 47110, txt).fp);
    }

    @Test
    public void helloAnswersAreCheckedLikeAnnouncements() {
        String body = "{\"product\":\"Kynthos\",\"hostName\":\"%s\",\"hostId\":\"%s\",\"apiPort\":47110}";
        assertNotNull(KynthosApi.Hello.parse(String.format(body, "PC", "3f9a1c7e5b2d4a60"), "192.168.1.20"));
        assertNull(KynthosApi.Hello.parse(String.format(body, "PC", "3f9a1c7e5b2d4a60"), "8.8.8.8"));
        assertNull(KynthosApi.Hello.parse(String.format(body, "PC", "../../x"), "192.168.1.20"));
    }

    @Test
    public void linksMustPointAtAHomeOrAwayPc() {
        assertTrue(PairLink.parse("fitremote://pair?v=2&host=192.168.1.20&alt=100.64.0.11&code=123456&id=3f9a1c7e5b2d4a60&fp=" + FP).isAcceptable());
        assertFalse(PairLink.parse("fitremote://pair?host=203.0.113.9&code=123456").isAcceptable());
        assertFalse(PairLink.parse("fitremote://pair?host=evil.example.com&code=123456").isAcceptable());
        assertFalse(PairLink.parse("fitremote://pair?host=192.168.1.20&alt=8.8.8.8&code=123456").isAcceptable());
        assertFalse(PairLink.parse("fitremote://pair?host=192.168.1.20&code=123456&id=short").isAcceptable());
        assertTrue(PairLink.parse("fitremote://pair?host=my-laptop.local&code=123456").isAcceptable());
    }

    @Test
    public void aLinkWithABrokenFingerprintIsRejectedNotDowngraded() {
        assertNull(PairLink.parse("fitremote://pair?host=192.168.1.20&code=123456&fp=1234"));
        PairLink ok = PairLink.parse("fitremote://pair?host=192.168.1.20&code=123456&fp=" + FP.toUpperCase());
        assertNotNull(ok);
        assertEquals(FP, ok.fp);
        assertEquals("", PairLink.parse("fitremote://pair?host=100.64.0.11&code=123456").fp);
    }

    @Test
    public void aLinkNameIsCleanedForDisplay() {
        PairLink l = PairLink.parse("fitremote://pair?host=192.168.1.20&code=123456&name=%3Cb%3EDad%3C%2Fb%3E");
        assertNotNull(l);
        assertEquals("bDad/b", l.displayName());
    }

    @Test
    public void configUsesHttpsOnlyOnTheHomeNetworkWithAPin() {
        KynthosAddress.setVpnProbe(() -> true);
        try {
            checkConfigUrls();
        } finally {
            KynthosAddress.setVpnProbe(null);
        }
    }

    private void checkConfigUrls() {
        KynthosConfig home = new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "100.64.0.11", FP, true);
        assertEquals("https://192.168.1.20:47110/api/v1", home.baseUrl());
        KynthosConfig away = new KynthosConfig("100.64.0.11", 47110, "t", "id", "PC", "", FP, true);
        assertEquals("http://100.64.0.11:47110/api/v1", away.baseUrl());
        KynthosConfig old = new KynthosConfig("100.64.0.11", 47110, "token");
        assertEquals("http://100.64.0.11:47110/api/v1", old.baseUrl());
        assertFalse(old.usesTls());
        assertTrue(old.setupDone);
    }
}
