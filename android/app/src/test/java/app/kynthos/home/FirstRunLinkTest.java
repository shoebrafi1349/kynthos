package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Pairing link v1 and v2, TXT parsing, discovery merge and the first-run decision. */
public class FirstRunLinkTest {
    @Test
    public void v1LinkStillParses() {
        PairLink l = PairLink.parse("fitremote://pair?host=100.64.0.11&port=47110&code=123456");
        assertNotNull(l);
        assertEquals(1, l.version);
        assertEquals("100.64.0.11", l.host);
        assertEquals(47110, l.port);
        assertEquals("123456", l.code);
        assertEquals("", l.alt);
        assertEquals("", l.id);
        assertArrayEquals(new String[]{"100.64.0.11"}, l.hostsToTry());
    }

    @Test
    public void v1LinkWithoutPortUsesDefault() {
        PairLink l = PairLink.parse("fitremote://pair?host=pc.local&code=000123");
        assertNotNull(l);
        assertEquals(PairLink.DEFAULT_PORT, l.port);
    }

    @Test
    public void v2LinkCarriesAltIdAndName() {
        PairLink l = PairLink.parse(
                "fitremote://pair?v=2&host=192.168.1.20&alt=100.64.0.5&port=47110&code=482910&id=abc123&name=Example%20PC");
        assertNotNull(l);
        assertEquals(2, l.version);
        assertEquals("192.168.1.20", l.host);
        assertEquals("100.64.0.5", l.alt);
        assertEquals("abc123", l.id);
        assertEquals("Example PC", l.name);
        assertArrayEquals(new String[]{"192.168.1.20", "100.64.0.5"}, l.hostsToTry());
    }

    @Test
    public void v2LinkWithSameAltTriesOneHost() {
        PairLink l = PairLink.parse("fitremote://pair?v=2&host=10.0.0.2&alt=10.0.0.2&code=111111");
        assertNotNull(l);
        assertEquals(1, l.hostsToTry().length);
    }

    @Test
    public void badLinksAreRejected() {
        assertNull(PairLink.parse(null));
        assertNull(PairLink.parse("https://pair?host=a&code=123456"));
        assertNull(PairLink.parse("fitremote://pair?host=a&code=12345"));
        assertNull(PairLink.parse("fitremote://pair?code=123456"));
        assertNull(PairLink.parse("fitremote://pair?host=a&code=123456&port=99999"));
        assertNull(PairLink.parse("fitremote://pair?host=a&code=123456&v=x"));
        assertNull(PairLink.parse("fitremote://pair"));
    }

    @Test
    public void txtParsingReadsNameIdAndPairWindow() {
        Map<String, String> txt = new HashMap<>();
        txt.put("v", "1");
        txt.put("id", "3f9a1c7e5b2d4a60");
        txt.put("name", "Example-PC");
        txt.put("pair", "1");
        KynthosPcInfo pc = KynthosPcInfo.fromTxt("Example-PC (2)", "192.168.1.20", 47110, txt);
        assertNotNull(pc);
        assertEquals("3f9a1c7e5b2d4a60", pc.hostId);
        assertEquals("Example-PC", pc.name);
        assertTrue(pc.pairOpen);
    }

    @Test
    public void txtParsingFallsBackToInstanceNameAndClosedPairing() {
        KynthosPcInfo pc = KynthosPcInfo.fromTxt("Den PC", "192.168.1.101", 47110, new HashMap<String, String>());
        assertNotNull(pc);
        assertEquals("Den PC", pc.name);
        assertEquals("", pc.hostId);
        assertFalse(pc.pairOpen);
        assertNull(KynthosPcInfo.fromTxt("x", "", 47110, null));
        assertNull(KynthosPcInfo.fromTxt("x", "1.2.3.4", 0, null));
    }

    @Test
    public void mergeDedupesBySameIdAtTheSameAddress() {
        List<KynthosPcInfo> list = new ArrayList<>();
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "PC", "192.168.1.20", 47110, false));
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "PC", "192.168.1.20", 47110, true));
        assertEquals(1, list.size());
        assertTrue(list.get(0).pairOpen);
    }

    @Test
    public void sameIdAtAnotherAddressIsNeverSilentlyReplaced() {
        List<KynthosPcInfo> list = new ArrayList<>();
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "PC", "192.168.1.20", 47110, false));
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "PC", "192.168.1.99", 47110, true));
        assertEquals(2, list.size());
        assertEquals("192.168.1.20", list.get(0).ip);
        assertEquals("192.168.1.99", list.get(1).ip);
    }

    @Test
    public void mergeKeepsTwoDifferentPcsInOrder() {
        List<KynthosPcInfo> list = new ArrayList<>();
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "One", "192.168.1.20", 47110, false));
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("b", "Two", "192.168.1.30", 47110, false));
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "One", "192.168.1.20", 47110, true));
        assertEquals(2, list.size());
        assertEquals("One", list.get(0).name);
        assertEquals("Two", list.get(1).name);
    }

    @Test
    public void mergeDedupesIdlessSightingAtKnownAddress() {
        List<KynthosPcInfo> list = new ArrayList<>();
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "PC", "192.168.1.20", 47110, false));
        list = KynthosPcInfo.merge(list, new KynthosPcInfo("", "PC", "192.168.1.20", 47110, false));
        assertEquals(1, list.size());
        assertEquals("a", list.get(0).hostId);
    }

    @Test
    public void mergeDoesNotChangeTheListPassedIn() {
        List<KynthosPcInfo> list = new ArrayList<>();
        List<KynthosPcInfo> next = KynthosPcInfo.merge(list, new KynthosPcInfo("a", "PC", "1.2.3.4", 47110, false));
        assertEquals(0, list.size());
        assertEquals(1, next.size());
        assertEquals(1, KynthosPcInfo.merge(next, null).size());
    }

    @Test
    public void typedAddressesAreSplitIntoHostAndPort() {
        assertArrayEquals(new String[]{"192.168.1.20", "47110"}, SetupText.splitAddress(" 192.168.1.20 "));
        assertArrayEquals(new String[]{"pc.local", "5000"}, SetupText.splitAddress("http://pc.local:5000/x"));
        assertNull(SetupText.splitAddress(""));
        assertNull(SetupText.splitAddress("not an address"));
        assertNull(SetupText.splitAddress("1.2.3.4:99999"));
        assertNull(SetupText.splitAddress("1.2.3.4:abc"));
        assertNull(SetupText.splitAddress(null));
    }

    @Test
    public void helloAndBeaconAnswersBecomePcs() {
        String json = "{\"product\":\"Kynthos\",\"version\":\"20.2.6\",\"hostName\":\"SAMS-PC\",\"hostId\":\"3f9a1c7e5b2d4a60\","
                + "\"apiPort\":47110,\"apiPath\":\"/api/v1\",\"pairing\":{\"open\":true,\"expiresInSeconds\":540}}";
        KynthosPcInfo pc = KynthosApi.Hello.parse(json, "192.168.1.20");
        assertNotNull(pc);
        assertEquals("SAMS-PC", pc.name);
        assertEquals("3f9a1c7e5b2d4a60", pc.hostId);
        assertTrue(pc.pairOpen);
        assertNull(KynthosApi.Hello.parse("{\"product\":\"Other\"}", "1.2.3.4"));
        assertNull(KynthosApi.Hello.parse("not json", "1.2.3.4"));
    }

    @Test
    public void awayAddressesAreTheOnesInTheSharedRange() {
        assertTrue(Tailscale.isAwayAddress("100.64.0.11"));
        assertTrue(Tailscale.isAwayAddress("100.64.0.1"));
        assertFalse(Tailscale.isAwayAddress("100.128.0.1"));
        assertFalse(Tailscale.isAwayAddress("192.168.1.20"));
        assertFalse(Tailscale.isAwayAddress(null));
    }

    @Test
    public void pairErrorsAreExplainedInPlainWords() {
        assertTrue(SetupText.explainPairError(new KynthosApi.ApiException(403, "x", "wrong", 0)).contains("not right"));
        assertTrue(SetupText.explainPairError(new KynthosApi.ApiException(403, "x", "expired", 0)).contains("ran out"));
        assertTrue(SetupText.explainPairError(new KynthosApi.ApiException(429, "x", "rateLimited", 37)).contains("37"));
        assertEquals(SetupText.UNREACHABLE, SetupText.explainPairError(new java.io.IOException("timeout")));
        assertFalse(SetupText.UNREACHABLE.toLowerCase().contains("tailscale"));
    }

    @Test
    public void aPairingNeverFinishedResumesTheLastStep() {
        KynthosConfig unfinished = new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "", "", false);
        assertTrue(FirstRun.needsSetup(unfinished));
        assertFalse(FirstRun.needsSetup(unfinished.withSetupDone()));
    }

    @Test
    public void onlyAnInstallWithNoSavedPairingSeesFirstRun() {
        assertTrue(FirstRun.needsSetup((KynthosConfig) null));
        // Every install paired the old way: a saved host and token.
        assertFalse(FirstRun.needsSetup(new KynthosConfig("100.64.0.11", 47110, "token")));
        assertFalse(FirstRun.needsSetup(new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "")));
    }
}
