package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

/** The one-time probe for an address typed by hand: only a self-consistent /hello is believed. */
public class PinProbeTest {
    private static final String FP = "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String OTHER = "00bbccddeeff00112233445566778899aabbccddeeff00112233445566778899";
    private static final String ID = "0123456789abcdef";

    @Test
    public void matchingFingerprintAndIdGiveThePin() {
        assertEquals(FP, KynthosPin.verifiedProbeFp(FP, FP, ID));
    }

    @Test
    public void caseAndColonsDoNotMatter() {
        assertEquals(FP, KynthosPin.verifiedProbeFp(FP, FP.toUpperCase().replaceAll("(..)(?!$)", "$1:"), ID));
    }

    @Test
    public void aDifferentFingerprintIsRefused() {
        assertNull(KynthosPin.verifiedProbeFp(FP, OTHER, ID));
    }

    @Test
    public void missingOrBadFingerprintsAreRefused() {
        assertNull(KynthosPin.verifiedProbeFp("", FP, ID));
        assertNull(KynthosPin.verifiedProbeFp(FP, "", ID));
        assertNull(KynthosPin.verifiedProbeFp(FP, null, ID));
        assertNull(KynthosPin.verifiedProbeFp(null, null, ID));
        assertNull(KynthosPin.verifiedProbeFp("zz", "zz", ID));
    }

    @Test
    public void theIdMustBeSixteenHexDigits() {
        assertNull(KynthosPin.verifiedProbeFp(FP, FP, null));
        assertNull(KynthosPin.verifiedProbeFp(FP, FP, ""));
        assertNull(KynthosPin.verifiedProbeFp(FP, FP, "0123"));
        assertNull(KynthosPin.verifiedProbeFp(FP, FP, "0123456789abcdeg"));
        assertNull(KynthosPin.verifiedProbeFp(FP, FP, "<script>0123456"));
    }

    @Test
    public void recordingTrustRefusesAnEmptyChainAndClientCertificates() {
        KynthosPin.RecordingTrust t = new KynthosPin.RecordingTrust();
        try {
            t.checkServerTrusted(new X509Certificate[0], "x");
            fail("an empty chain must not be accepted");
        } catch (CertificateException expected) {
            assertEquals("", t.seenFp());
        }
        try {
            t.checkClientTrusted(new X509Certificate[0], "x");
            fail("a client certificate must not be accepted");
        } catch (CertificateException expected) {
            assertEquals("", t.seenFp());
        }
    }

    @Test
    public void theProbeClientNeverFollowsRedirectsAndHasATotalTimeLimit() {
        okhttp3.OkHttpClient c = KynthosApi.probeClient(new KynthosPin.RecordingTrust());
        assertFalse(c.followRedirects());
        assertFalse(c.followSslRedirects());
        assertEquals(8000, c.callTimeoutMillis());
    }

    @Test
    public void aProbeAnswerCountsOnlyFromTheTypedHostOverHttps() {
        assertTrue(KynthosApi.probeAnswerIsFrom("192.168.1.20", okhttp3.HttpUrl.get("https://192.168.1.20:47110/api/v1/hello")));
        assertFalse(KynthosApi.probeAnswerIsFrom("192.168.1.20", okhttp3.HttpUrl.get("https://192.168.1.99:47110/api/v1/hello")));
        assertFalse(KynthosApi.probeAnswerIsFrom("192.168.1.20", okhttp3.HttpUrl.get("http://192.168.1.20:47110/api/v1/hello")));
        assertFalse(KynthosApi.probeAnswerIsFrom(null, okhttp3.HttpUrl.get("https://192.168.1.20/")));
    }

    @Test
    public void aTypedHomeAddressIsAnAcceptableTargetButNeverPlain() {
        assertTrue(KynthosAddress.isAcceptableTarget("192.168.1.20"));
        assertTrue(KynthosAddress.isAcceptableTarget("10.0.0.5"));
        assertFalse(KynthosAddress.plainAllowed("192.168.1.20"));
        assertFalse(KynthosAddress.plainAllowed("10.0.0.5"));
        assertTrue(KynthosAddress.plainAllowed("100.64.0.11", true));
        assertFalse(KynthosAddress.isAcceptableTarget("8.8.8.8"));
    }
}
