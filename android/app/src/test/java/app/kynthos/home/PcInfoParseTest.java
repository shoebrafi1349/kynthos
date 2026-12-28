package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/** What a PC announces is untrusted input; what the setup text says about host pairing; how a pairing is routed. */
public class PcInfoParseTest {
    private static final String FP = "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String ID = "3f9a1c7e5b2d4a60";

    private static Map<String, String> txt(String id, String name, String pair, String fp) {
        Map<String, String> t = new HashMap<>();
        if (id != null) t.put("id", id);
        if (name != null) t.put("name", name);
        if (pair != null) t.put("pair", pair);
        if (fp != null) t.put("fp", fp);
        return t;
    }

    @Test
    public void namesLoseMarkupControlCharactersAndAreCut() {
        assertEquals("Sam bPC", KynthosPcInfo.cleanName("Sam <b>PC"));
        assertFalse(KynthosPcInfo.cleanName("a<script>&\"'`b").matches(".*[<>&\"'`].*"));
        assertEquals("Sam PC", KynthosPcInfo.cleanName("Sam\u0007 PC\u202e"));
        assertEquals("", KynthosPcInfo.cleanName(null));
        assertEquals(60, KynthosPcInfo.cleanName("x".repeat(200)).length());
    }

    @Test
    public void idsMustBeSixteenHexDigits() {
        assertEquals(ID, KynthosPcInfo.cleanId(ID.toUpperCase()));
        assertEquals("", KynthosPcInfo.cleanId(null));
        assertEquals("", KynthosPcInfo.cleanId(""));
        assertNull(KynthosPcInfo.cleanId("123"));
        assertNull(KynthosPcInfo.cleanId("zzzzzzzzzzzzzzzz"));
        assertNull(KynthosPcInfo.cleanId(ID + "0"));
    }

    @Test
    public void aTxtRecordWithABadOrMissingIdIsDropped() {
        assertNull(KynthosPcInfo.fromTxt("pc", "192.168.1.20", 47110, txt("nothex", null, null, null)));
    }

    @Test
    public void aTxtRecordWithNoIdIsKeptWithAnEmptyId() {
        KynthosPcInfo pc = KynthosPcInfo.fromTxt("pc", "192.168.1.20", 47110, txt(null, null, null, null));
        assertNotNull(pc);
        assertEquals("", pc.hostId);
    }

    @Test
    public void aTxtRecordAtAPublicAddressIsDropped() {
        assertNull(KynthosPcInfo.fromTxt("pc", "8.8.8.8", 47110, txt(ID, null, null, null)));
    }

    @Test
    public void theTxtNameWinsAndAnEmptyOneFallsBackToTheInstanceName() {
        assertEquals("Den", KynthosPcInfo.fromTxt("Inst (2)", "192.168.1.20", 47110, txt(ID, "Den", "1", FP)).name);
        assertEquals("Inst (2)", KynthosPcInfo.fromTxt("Inst (2)", "192.168.1.20", 47110, txt(ID, "", "0", null)).name);
    }

    @Test
    public void theTxtFingerprintIsKeptOnlyWhenItIsAValidHash() {
        assertEquals(FP, KynthosPcInfo.fromTxt("pc", "192.168.1.20", 47110, txt(ID, "Den", "1", FP)).fp);
        assertEquals("", KynthosPcInfo.fromTxt("pc", "192.168.1.20", 47110, txt(ID, "Den", "1", "abc")).fp);
        assertEquals("", KynthosPcInfo.fromTxt("pc", "192.168.1.20", 47110, txt(ID, "Den", "1", "q".repeat(500))).fp);
        assertFalse(KynthosPcInfo.fromTxt("pc", "192.168.1.20", 47110, txt(ID, "Den", "0", null)).pairOpen);
    }

    @Test
    public void aHelloAnswerNeedsAnIdAndAnAcceptableAddress() {
        String bad = "{\"product\":\"Kynthos\",\"hostName\":\"X\",\"hostId\":\"nothex\",\"apiPort\":47110}";
        assertNull(KynthosApi.Hello.parse(bad, "192.168.1.20"));
        String ok = "{\"product\":\"Kynthos\",\"hostName\":\"X\",\"hostId\":\"" + ID + "\",\"apiPort\":47110,\"fp\":\"" + FP + "\"}";
        assertNull(KynthosApi.Hello.parse(ok, "8.8.8.8"));
        KynthosPcInfo pc = KynthosApi.Hello.parse(ok, "100.64.0.11");
        assertNotNull(pc);
        assertEquals(FP, pc.fp);
        assertFalse(pc.pairOpen);
    }

    @Test
    public void aHelloWithoutAPortUsesTheDefaultPort() {
        String json = "{\"product\":\"Kynthos\",\"hostId\":\"" + ID + "\"}";
        assertEquals(PairLink.DEFAULT_PORT, KynthosApi.Hello.parse(json, "192.168.1.20").port);
    }

    @Test
    public void aHostPairRateLimitNeverTellsThePersonToWaitLessThanFiveSeconds() {
        String text = SetupText.explainHostPairError(new KynthosApi.ApiException(429, "x", "rateLimited", 1));
        assertTrue(text.contains("5 seconds"));
        assertTrue(SetupText.explainHostPairError(new KynthosApi.ApiException(429, "x", "rateLimited", 42)).contains("42"));
    }

    @Test
    public void hostPairWordsHaveNoEmDash() {
        String[] reasons = {"alreadyIssued", "notAllowed", "rateLimited", "notSetUp", "hostLoginFailed", "hostUnreachable", "other"};
        for (String r : reasons) {
            String text = SetupText.explainHostPairError(new KynthosApi.ApiException(400, "x", r, 0));
            if (text != null) assertFalse(r, text.contains("\u2014"));
        }
    }

    @Test
    public void aPairingSavedByAnOlderBuildIsFinishedAndAHomePinOnlyCountsWhenValid() {
        KynthosConfig old = new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "");
        assertTrue(old.setupDone);
        assertFalse(old.usesTls());
        KynthosConfig pinned = new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "", FP.toUpperCase(), true);
        assertEquals(FP, pinned.fp);
        assertTrue(pinned.usesTls());
        KynthosConfig badPin = new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "", "abc", true);
        assertEquals("", badPin.fp);
        assertFalse(badPin.usesTls());
    }

    @Test
    public void markingSetupDoneKeepsEverythingElse() {
        KynthosConfig unfinished = new KynthosConfig("192.168.1.20", 47110, "tok", "id", "PC", "100.64.0.11", FP, false);
        KynthosConfig done = unfinished.withSetupDone();
        assertTrue(done.setupDone);
        assertEquals("tok", done.token);
        assertEquals(FP, done.fp);
        assertEquals("100.64.0.11", done.altHost);
        assertEquals("PC", done.name);
    }
}
