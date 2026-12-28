package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

public class ConfigTest {
    private static final String FP = "AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:"
            + "AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89";

    @After
    public void resetVpnProbe() {
        KynthosAddress.setVpnProbe(null);
    }

    @Test
    public void anOldPairingHasEmptyFamilyFieldsAndIsDone() {
        KynthosConfig c = new KynthosConfig("100.64.0.11", 47110, "tok");
        assertEquals("", c.hostId);
        assertEquals("", c.name);
        assertEquals("", c.altHost);
        assertEquals("", c.fp);
        assertTrue(c.setupDone);
    }

    @Test
    public void nullFamilyFieldsBecomeEmptyAndTheFingerprintIsNormalised() {
        KynthosConfig c = new KynthosConfig("192.168.1.20", 47110, "t", null, null, null, FP, true);
        assertEquals("", c.hostId);
        assertEquals("", c.name);
        assertEquals("", c.altHost);
        assertEquals(FP.replace(":", "").toLowerCase(), c.fp);
        assertEquals("", new KynthosConfig("192.168.1.20", 47110, "t", "", "", "", "not a fingerprint", true).fp);
    }

    @Test
    public void aHomeAddressWithAPinnedFingerprintIsReachedOverHttps() {
        KynthosConfig c = new KynthosConfig("192.168.1.20", 47110, "t", "id", "PC", "", FP, true);
        assertTrue(c.usesTls());
        assertEquals("https://192.168.1.20:47110", c.origin());
        assertEquals("https://192.168.1.20:47110/api/v1", c.baseUrl());
    }

    @Test
    public void withoutAFingerprintTheOriginIsPlainHttp() {
        KynthosConfig c = new KynthosConfig("192.168.1.20", 47110, "t");
        assertFalse(c.usesTls());
        assertEquals("http://192.168.1.20:47110", c.origin());
        assertEquals("http://192.168.1.20:47110/api/v1", c.baseUrl());
    }

    @Test
    public void theAwayNetworkIsPlainHttpOnlyWhileAVpnIsUp() {
        KynthosConfig c = new KynthosConfig("100.64.0.11", 47110, "t", "id", "PC", "", FP, true);
        KynthosAddress.setVpnProbe(() -> false);
        assertEquals("https://100.64.0.11:47110", c.origin());
        KynthosAddress.setVpnProbe(() -> true);
        assertEquals("http://100.64.0.11:47110", c.origin());
    }

    @Test
    public void markingSetupDoneKeepsEverythingElse() {
        KynthosConfig unfinished = new KynthosConfig("192.168.1.20", 4711, "tok", "id", "PC", "100.64.0.11", FP, false);
        assertFalse(unfinished.setupDone);
        KynthosConfig done = unfinished.withSetupDone();
        assertTrue(done.setupDone);
        assertEquals(unfinished.host, done.host);
        assertEquals(unfinished.port, done.port);
        assertEquals(unfinished.token, done.token);
        assertEquals(unfinished.hostId, done.hostId);
        assertEquals(unfinished.name, done.name);
        assertEquals(unfinished.altHost, done.altHost);
        assertEquals(unfinished.fp, done.fp);
        assertFalse(unfinished.setupDone); // the original is untouched
    }
}
