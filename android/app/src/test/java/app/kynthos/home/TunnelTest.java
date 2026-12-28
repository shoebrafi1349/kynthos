package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** What counts as "the tunnel is up": the tunnel's own interface address, not just any VPN. */
public class TunnelTest {
    @Test
    public void aVpnWithATunnelRangeAddressIsTheTunnel() {
        assertTrue(Tailscale.hasTunnelAddress(Arrays.asList("fe80::1", "100.64.0.11")));
        assertTrue(Tailscale.hasTunnelAddress(Collections.singletonList("100.64.0.1")));
        assertTrue(Tailscale.hasTunnelAddress(Collections.singletonList("100.127.255.254")));
    }

    @Test
    public void anotherVpnAddressIsNotTheTunnel() {
        assertFalse(Tailscale.hasTunnelAddress(Collections.singletonList("172.18.0.2")));
        assertFalse(Tailscale.hasTunnelAddress(Collections.singletonList("10.8.0.2")));
        assertFalse(Tailscale.hasTunnelAddress(Collections.singletonList("100.63.0.1")));
        assertFalse(Tailscale.hasTunnelAddress(Collections.singletonList("100.128.0.1")));
        assertFalse(Tailscale.hasTunnelAddress(Collections.emptyList()));
        assertFalse(Tailscale.hasTunnelAddress(null));
    }

    @Test
    public void onlyPlainRequestsToTheAwayNetworkAreBoundToTheTunnel() {
        assertTrue(KynthosAddress.needsTunnelBinding("100.64.0.11", false));
        assertFalse("pinned TLS is not bound", KynthosAddress.needsTunnelBinding("100.64.0.11", true));
        assertFalse(KynthosAddress.needsTunnelBinding("192.168.1.20", false));
        assertFalse(KynthosAddress.needsTunnelBinding("127.0.0.1", false));
        assertFalse(KynthosAddress.needsTunnelBinding(null, false));
    }

    @Test
    public void lanAddressesAreKeptOnlyFromAnAuthenticatedAnswer() {
        KynthosApi.Status s = new KynthosApi.Status();
        s.lan_ips = Arrays.asList("192.168.1.5");
        assertNull("not authenticated by default", s.trustedLanIps());
        s.lanAuthenticated = true;
        assertEquals(Arrays.asList("192.168.1.5"), s.trustedLanIps());
        s.lan_ips = null;
        assertNull(s.trustedLanIps());
    }

    @Test
    public void theAuthenticatedFlagIsNotPartOfTheWireFormat() {
        KynthosApi.Status s = new KynthosApi.Status();
        s.lanAuthenticated = true;
        assertFalse(new com.google.gson.Gson().toJson(s).contains("lanAuthenticated"));
        KynthosApi.Status read = new com.google.gson.Gson().fromJson("{\"lanAuthenticated\":true}", KynthosApi.Status.class);
        assertFalse("a PC cannot vouch for itself", read.lanAuthenticated);
    }

    @Test
    public void aRepairingDropsTheLearnedCertificateAndASetupDoneKeepsIt() {
        assertTrue(KynthosConfig.samePairing("id", "tok", "id", "tok"));
        assertFalse(KynthosConfig.samePairing("id", "tok", "other", "tok"));
        assertFalse(KynthosConfig.samePairing("id", "tok", "id", "tok2"));
        assertFalse("nothing stored", KynthosConfig.samePairing(null, null, "id", "tok"));
    }

    @Test
    public void aPinFailureIsOnlyTheTypedPinException() {
        assertTrue(LanRoute.isPinFailure(new java.io.IOException(new KynthosPin.PinException("x"))));
        assertFalse(LanRoute.isPinFailure(new javax.net.ssl.SSLHandshakeException("protocol")));
        assertFalse(LanRoute.isPinFailure(new java.io.IOException(new java.security.cert.CertificateException("x"))));
    }

    @Test
    public void connectTimeoutsAreRecognisedByTypeAndMessage() {
        assertTrue(LanRoute.isConnectFailure(new java.net.SocketTimeoutException("connect timed out")));
        assertTrue(LanRoute.isConnectFailure(
                new java.net.SocketTimeoutException("failed to connect to /192.168.1.20 after 3000ms")));
        assertFalse(LanRoute.isConnectFailure(new java.net.SocketTimeoutException("Read timed out")));
        assertFalse("wrong type", LanRoute.isConnectFailure(new java.io.IOException("connect")));
    }
}
