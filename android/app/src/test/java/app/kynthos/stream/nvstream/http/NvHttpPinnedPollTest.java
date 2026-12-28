package app.kynthos.stream.nvstream.http;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.security.cert.X509Certificate;

import static org.mockito.Mockito.mock;

/** The home address is polled only over HTTPS pinned to a certificate we already hold. */
public class NvHttpPinnedPollTest {
    private static final X509Certificate CERT = mock(X509Certificate.class);

    @Test
    public void noRequestAtAllWithoutAPinnedCertificate() {
        assertFalse(NvHTTP.pinnedPollPossible(null, 47984));
    }

    @Test
    public void noRequestWhenTheHttpsPortIsUnknownBecauseLearningItWouldGoOverPlainHttp() {
        assertFalse(NvHTTP.pinnedPollPossible(CERT, 0));
    }

    @Test
    public void pollsWithACertificateAndAnHttpsPort() {
        assertTrue(NvHTTP.pinnedPollPossible(CERT, 47984));
    }
}
