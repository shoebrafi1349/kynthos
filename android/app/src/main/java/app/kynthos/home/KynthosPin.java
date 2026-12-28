package app.kynthos.home;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Certificate pinning for the home-network connection. The PC's certificate is self-signed, so
 * nothing is trusted because a company vouched for it: the connection is accepted only when the
 * SHA-256 of the server's certificate equals the fingerprint ({@code fp}) that came with the QR
 * code or the PC's announcement. There is no trust-all mode: an empty or malformed fingerprint
 * accepts nothing.
 */
final class KynthosPin {
    private KynthosPin() {}

    private static final int FP_HEX_LENGTH = 64;

    /** The fingerprint as 64 lowercase hex digits (colons and spaces dropped), or "" when it is not one. */
    static String normalize(String fp) {
        if (fp == null) return "";
        StringBuilder sb = new StringBuilder(FP_HEX_LENGTH);
        for (int i = 0; i < fp.length(); i++) {
            char c = fp.charAt(i);
            if (c == ':' || c == ' ' || c == '-') continue;
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return "";
            sb.append(Character.toLowerCase(c));
            if (sb.length() > FP_HEX_LENGTH) return "";
        }
        return sb.length() == FP_HEX_LENGTH ? sb.toString() : "";
    }

    /** SHA-256 of a certificate's DER bytes as lowercase hex. */
    static String fingerprintOf(byte[] der) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(der);
            StringBuilder sb = new StringBuilder(FP_HEX_LENGTH);
            for (byte b : h) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** True when the certificate's fingerprint equals {@code fp}. A bad {@code fp} never matches. */
    static boolean matches(byte[] der, String fp) {
        String want = normalize(fp);
        if (want.isEmpty() || der == null) return false;
        return MessageDigest.isEqual(want.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                fingerprintOf(der).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    /**
     * The pin's own refusal (wrong, missing or absent certificate). {@link LanRoute#isPinFailure}
     * matches this type only, so an unrelated TLS failure (protocol, handshake alert) is not mistaken
     * for "this is not your PC".
     */
    static final class PinException extends CertificateException {
        PinException(String message) {
            super(message);
        }
    }

    /** Accepts exactly one server certificate: the one whose SHA-256 is {@code fp}. */
    static X509TrustManager trustManager(String fp) {
        final String want = normalize(fp);
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new PinException("This app does not accept client certificates");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (want.isEmpty()) throw new PinException("No fingerprint to check the PC against");
                if (chain == null || chain.length == 0) throw new PinException("The PC sent no certificate");
                byte[] der = chain[0].getEncoded();
                if (!matches(der, want)) throw new PinException("This is not the PC you paired with");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    /**
     * The one-time probe for an address typed by hand: it records the SHA-256 of the server's leaf
     * certificate and accepts it, for a single {@code GET /hello} only. It is never used for anything
     * that carries a token or a code; the recorded value is checked against what the PC says in
     * {@link #verifiedProbeFp}, and from then on that value is the pin. This is trust on first use
     * protected by the matching number, so the pairing after it must not send a code
     * ({@link PairFlow#planFor}).
     */
    static final class RecordingTrust implements X509TrustManager {
        private volatile String seenFp = "";

        /** The fingerprint of the certificate the server showed, or "" when none was shown yet. */
        String seenFp() {
            return seenFp;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("This app does not accept client certificates");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain == null || chain.length == 0) throw new CertificateException("The PC sent no certificate");
            seenFp = fingerprintOf(chain[0].getEncoded());
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * The pin to use after a probe, or null when the probe is not good enough: the PC's own
     * {@code hello.fp} must equal the certificate that was actually shown, and its id must be a
     * 16-hex id. Anything else (a missing or different fp, no id) means "do not trust this".
     */
    static String verifiedProbeFp(String recordedFp, String helloFp, String hostId) {
        String seen = normalize(recordedFp);
        String said = normalize(helloFp);
        if (seen.isEmpty() || said.isEmpty()) return null;
        if (!MessageDigest.isEqual(seen.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                said.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return null;
        String id = KynthosPcInfo.cleanId(hostId);
        if (id == null || id.isEmpty()) return null;
        return seen;
    }

    /** A socket factory whose only trusted certificate is the one with fingerprint {@code fp}. */
    static SSLSocketFactory socketFactory(X509TrustManager tm) {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{tm}, null);
            return ctx.getSocketFactory();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
