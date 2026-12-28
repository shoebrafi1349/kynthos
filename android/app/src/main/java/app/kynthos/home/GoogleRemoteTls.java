package app.kynthos.home;

import android.annotation.SuppressLint;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * The TLS side of talking to the TV. The TV's certificate is self-signed, so nothing can be checked
 * against a store: on the control connection the first certificate seen is saved and every later
 * one must match it. The pairing connection accepts what it meets (the pairing code is what
 * proves the TV). The phone always shows its own certificate, which is how the TV knows it.
 */
final class GoogleRemoteTls {
    private static final String ALIAS = "kynthos";

    private GoogleRemoteTls() {}

    /** A connected, handshaken socket; its peer certificate is the TV's. */
    static SSLSocket open(GoogleRemoteIdentity id, String host, int port, int connectMs, int readMs, boolean pin)
            throws IOException, GeneralSecurityException {
        byte[] pinned = pin ? id.pinned() : null;
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(new KeyManager[]{new Keys(id.key(), id.cert())}, new TrustManager[]{new Trust(pinned)}, new SecureRandom());
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket();
        try {
            s.connect(new InetSocketAddress(host, port), connectMs);
            s.setSoTimeout(readMs);
            s.setTcpNoDelay(true);
            s.startHandshake();
            if (pin && pinned == null) id.savePin(serverCert(s).getEncoded());
            return s;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // Already failing; the original error is the one to report.
            }
            throw e;
        }
    }

    static X509Certificate serverCert(SSLSocket s) throws IOException {
        try {
            return (X509Certificate) s.getSession().getPeerCertificates()[0];
        } catch (RuntimeException e) {
            throw new IOException("The TV showed no certificate", e);
        }
    }

    /** Hands the phone's certificate to any server that asks for one. */
    private static final class Keys implements X509KeyManager {
        private final PrivateKey key;
        private final X509Certificate[] chain;

        Keys(PrivateKey key, X509Certificate cert) {
            this.key = key;
            this.chain = new X509Certificate[]{cert};
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return new String[]{ALIAS};
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return ALIAS;
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return chain.clone();
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return key;
        }
    }

    /** Accepts the TV's self-signed certificate, but only the pinned one once there is a pin. */
    @SuppressLint({"CustomX509TrustManager", "TrustAllX509TrustManager"})
    private static final class Trust implements X509TrustManager {
        private final byte[] pinned;

        Trust(byte[] pinned) {
            this.pinned = pinned;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("The phone does not accept clients");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain == null || chain.length == 0) throw new CertificateException("The TV showed no certificate");
            if (pinned != null && !Arrays.equals(pinned, chain[0].getEncoded())) {
                throw new CertificateException("This is not the TV that was paired");
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
