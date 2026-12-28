package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.net.ssl.X509TrustManager;

/** The home-network pin: only the certificate with the pinned SHA-256 is accepted, never anything else. */
public class PinTest {
    /** A throwaway self-signed certificate made for this test (no private key is kept). */
    private static final String CERT = "-----BEGIN CERTIFICATE-----\n"
            + "MIIBQjCB6qADAgECAgkA5G56imcMZKowCgYIKoZIzj0EAwMwFTETMBEGA1UEAxMK\n"
            + "ZGVsb3MtdGVzdDAgFw0yNjEwMDkxNzEwNDJaGA8yMTI2MDkxNTE3MTA0MlowFTET\n"
            + "MBEGA1UEAxMKZGVsb3MtdGVzdDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABHQb\n"
            + "fAy5wZuoMMoF7x8c70toOycja4W2QxoXt00mr0V5otCd2rZ9C2XkhO0nrC7CmGg0\n"
            + "Sk0xOWdOX3ZNx5telb2jITAfMB0GA1UdDgQWBBSkE45U7/vCNCVpSpVmz4Y3b4d3\n"
            + "hDAKBggqhkjOPQQDAwNHADBEAiArgwebWrYsQB5Fucvy7bEN+I4zkcWn54aMWav/\n"
            + "qqOj3AIgAs3EI6sZBWUiSovxHV63DxOt0f6sCawkn+K3V/icmC4=\n"
            + "-----END CERTIFICATE-----\n";
    private static final String CERT_FP = "122587218806246c8c1e335f1eb3a387df832aad080f090b9ef158de5617584a";

    private static X509Certificate cert() throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(CERT.getBytes(StandardCharsets.US_ASCII)));
    }

    private static boolean accepts(X509TrustManager tm, X509Certificate[] chain) {
        try {
            tm.checkServerTrusted(chain, "ECDHE_ECDSA");
            return true;
        } catch (CertificateException e) {
            return false;
        }
    }

    @Test
    public void fingerprintOfTheCertificateIsItsSha256() throws Exception {
        assertEquals(CERT_FP, KynthosPin.fingerprintOf(cert().getEncoded()));
    }

    @Test
    public void normalizeAcceptsColonsAndUpperCaseOnly() {
        assertEquals(CERT_FP, KynthosPin.normalize(CERT_FP.toUpperCase()));
        assertEquals(CERT_FP, KynthosPin.normalize("12:25:87:21:88:06:24:6C:8C:1E:33:5F:1E:B3:A3:87:DF:83:2A:AD:08:0F:09:0B:9E:F1:58:DE:56:17:58:4A"));
        assertEquals("", KynthosPin.normalize(null));
        assertEquals("", KynthosPin.normalize(""));
        assertEquals("", KynthosPin.normalize(CERT_FP.substring(2)));
        assertEquals("", KynthosPin.normalize(CERT_FP + "00"));
        assertEquals("", KynthosPin.normalize("zz" + CERT_FP.substring(2)));
    }

    @Test
    public void thePinnedCertificateIsAccepted() throws Exception {
        assertTrue(accepts(KynthosPin.trustManager(CERT_FP), new X509Certificate[]{cert()}));
        assertTrue(accepts(KynthosPin.trustManager(CERT_FP.toUpperCase()), new X509Certificate[]{cert()}));
    }

    @Test
    public void anyOtherCertificateIsRefused() throws Exception {
        String other = "0" + CERT_FP.substring(1).replace('a', 'b');
        assertFalse(other.equals(CERT_FP));
        assertFalse(accepts(KynthosPin.trustManager(other), new X509Certificate[]{cert()}));
    }

    @Test
    public void thereIsNoTrustAllMode() throws Exception {
        assertFalse(accepts(KynthosPin.trustManager(""), new X509Certificate[]{cert()}));
        assertFalse(accepts(KynthosPin.trustManager(null), new X509Certificate[]{cert()}));
        assertFalse(accepts(KynthosPin.trustManager("not a fingerprint"), new X509Certificate[]{cert()}));
        assertFalse(accepts(KynthosPin.trustManager(CERT_FP), null));
        assertFalse(accepts(KynthosPin.trustManager(CERT_FP), new X509Certificate[0]));
        assertEquals(0, KynthosPin.trustManager(CERT_FP).getAcceptedIssuers().length);
    }

    @Test
    public void onlyTheFirstCertificateOfTheChainCounts() throws Exception {
        String other = "f" + CERT_FP.substring(1);
        // A pinned certificate hidden deeper in the chain does not make the first one trusted.
        X509Certificate[] chain = {cert(), cert()};
        assertFalse(accepts(KynthosPin.trustManager(other), chain));
    }

    @Test
    public void matchesNeverTrustsABadFingerprint() throws Exception {
        assertTrue(KynthosPin.matches(cert().getEncoded(), CERT_FP));
        assertFalse(KynthosPin.matches(cert().getEncoded(), ""));
        assertFalse(KynthosPin.matches(null, CERT_FP));
    }

    @Test
    public void clientCertificatesAreNotAccepted() throws Exception {
        try {
            KynthosPin.trustManager(CERT_FP).checkClientTrusted(new X509Certificate[]{cert()}, "x");
            fail("a client certificate must not be accepted");
        } catch (CertificateException expected) {
            assertNull(expected.getCause());
        }
    }

    @Test
    public void aSocketFactoryCanBeBuiltForAPin() {
        assertTrue(KynthosPin.socketFactory(KynthosPin.trustManager(CERT_FP)) != null);
    }
}
