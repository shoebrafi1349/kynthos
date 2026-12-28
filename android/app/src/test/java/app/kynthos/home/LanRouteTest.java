package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.security.cert.CertificateException;

/** Certificate learning, authenticated paths and which failures may be repeated on another address. */
public class LanRouteTest {
    private static final String FP_A = "a".repeat(64);
    private static final String FP_B = "b".repeat(64);
    private static final String TUNNEL = "100.64.1.2";
    private static final String LAN = "192.168.1.20";
    private static final int PORT = 47110;


    @Test
    public void learnsFromAnAuthenticatedPath() {
        assertEquals(FP_A, LanRoute.learn("", FP_A, true));
    }

    @Test
    public void neverLearnsFromAnUnauthenticatedPath() {
        assertEquals("", LanRoute.learn("", FP_A, false));
        assertEquals(FP_A, LanRoute.learn(FP_A, FP_B, false));
    }

    @Test
    public void aChangedValueFromTheTunnelReplacesTheOldOne() {
        assertEquals(FP_B, LanRoute.learn(FP_A, FP_B, true));
    }

    @Test
    public void anAbsentOrMalformedValueKeepsWhatWasLearned() {
        assertEquals(FP_A, LanRoute.learn(FP_A, null, true));
        assertEquals(FP_A, LanRoute.learn(FP_A, "", true));
        assertEquals(FP_A, LanRoute.learn(FP_A, "not-a-fingerprint", true));
    }

    @Test
    public void onlyTheTunnelOrPinnedTlsAreAuthenticatedPaths() {
        assertTrue(LanRoute.authenticatedPath(true, false, TUNNEL, true));
        assertFalse("tunnel address with the VPN down", LanRoute.authenticatedPath(true, false, TUNNEL, false));
        assertTrue(LanRoute.authenticatedPath(true, true, LAN, false));
        assertFalse("plain HTTP to a home address", LanRoute.authenticatedPath(true, false, LAN, true));
        assertFalse("answer from the home route", LanRoute.authenticatedPath(false, true, TUNNEL, true));
    }

    @Test
    public void aNewPairingStartsWithoutAHomeCertificateAndKeepsItOnSetupDone() {
        KynthosConfig repaired = new KynthosConfig(TUNNEL, PORT, "tok", "id", "PC", "", "", false);
        assertEquals("", repaired.lanFp);
        KynthosConfig learned = new KynthosConfig(TUNNEL, PORT, "tok", "id", "PC", "", "", false, FP_A.toUpperCase());
        assertEquals(FP_A, learned.lanFp);
        assertEquals(FP_A, learned.withSetupDone().lanFp);
    }

    // ---- Choosing ----

    @Test
    public void retrySafeIsTheConnectPhaseOnly() {
        assertTrue(LanRoute.retrySafe(new ConnectException("x")));
        assertFalse(LanRoute.retrySafe(new SocketTimeoutException("Read timed out")));
        assertFalse(LanRoute.retrySafe(new IOException("reset")));
    }

    @Test
    public void aPinFailureIsRecognisedThroughItsCauses() {
        assertTrue(LanRoute.isPinFailure(new IOException(new KynthosPin.PinException("x"))));
        assertFalse(LanRoute.isPinFailure(new IOException(new CertificateException("x"))));
        assertFalse(LanRoute.isPinFailure(new ConnectException("x")));
    }

    @Test
    public void anAnswerFromAnyOfThePcsPinnedAddressesIsAuthenticatedWhenItsIdMatches() {
        Endpoint hotspot = Endpoint.of("192.168.137.1", PORT, "hotspot", 24, true);
        Endpoint tailscale = Endpoint.of("100.64.0.20", PORT, "tailscale", 32, false);
        assertTrue(LanRoute.authenticatedAnswer(hotspot, LAN, "abc", "abc", true, false));
        assertTrue(LanRoute.authenticatedAnswer(tailscale, LAN, "abc", "ABC", true, true));
        assertFalse("tunnel down", LanRoute.authenticatedAnswer(tailscale, LAN, "abc", "abc", true, false));
    }

    @Test
    public void anAnswerFromAnotherPcIsNeverAuthenticated() {
        Endpoint hotspot = Endpoint.of("192.168.137.1", PORT, "hotspot", 24, true);
        assertFalse(LanRoute.authenticatedAnswer(hotspot, LAN, "abc", "other", true, true));
    }

    @Test
    public void anOlderPcWithoutAnIdPassesOnThePathAlone() {
        Endpoint home = Endpoint.of(LAN, PORT, "home", 24, true);
        assertTrue(LanRoute.authenticatedAnswer(home, LAN, "abc", null, true, false));
    }
}
