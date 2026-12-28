package app.kynthos.home;

import app.kynthos.home.GoogleRemoteProto.Fields;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.security.cert.X509Certificate;
import java.util.Locale;

import javax.net.ssl.SSLSocket;

/**
 * Pairs the phone with the TV (port 6467). {@link #begin} makes the TV show a 6 character hex code;
 * {@link #finish} proves the phone has it. The proof is a SHA-256 over both certificates' public
 * keys and the code, so only a phone that sees the real TV's certificate and was told the real code
 * can make it. Both calls block: run them off the main thread.
 */
final class GoogleRemotePairing implements Closeable {
    static final int PORT = 6467;
    private static final int CONNECT_MS = 5000;
    private static final int STEP_MS = 10000;
    static final int CODE_LENGTH = 6;

    /** A pairing step failed; {@link #message} is a plain sentence for the person. */
    static final class PairingException extends Exception {
        final boolean wrongCode;

        PairingException(String message, boolean wrongCode) {
            super(message);
            this.wrongCode = wrongCode;
        }
    }

    private final GoogleRemoteIdentity identity;
    private final String clientName;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private X509Certificate serverCert;

    GoogleRemotePairing(GoogleRemoteIdentity identity, String clientName) {
        this.identity = identity;
        this.clientName = clientName;
    }

    /** Connects and runs the opening steps; when this returns the TV is showing its code. */
    void begin(String host) throws IOException, PairingException {
        close();
        try {
            identity.ensureClient();
            socket = GoogleRemoteTls.open(identity, host, PORT, CONNECT_MS, STEP_MS, false);
            serverCert = GoogleRemoteTls.serverCert(socket);
            in = socket.getInputStream();
            out = socket.getOutputStream();
            send(GoogleRemoteMessages.pairingRequest(clientName));
            expect(GoogleRemoteMessages.PAIR_REQUEST_ACK);
            send(GoogleRemoteMessages.pairingOptions());
            expect(GoogleRemoteMessages.PAIR_OPTIONS);
            send(GoogleRemoteMessages.pairingConfiguration());
            expect(GoogleRemoteMessages.PAIR_CONFIGURATION_ACK);
        } catch (GeneralSecurityException e) {
            close();
            throw new IOException("Could not make the phone's certificate", e);
        } catch (IOException | PairingException e) {
            close();
            throw e;
        }
    }

    /** Sends the proof for {@code code}; a wrong code leaves the session open so it can be typed again. */
    void finish(String code) throws IOException, PairingException {
        if (socket == null) throw new PairingException("Ask the TV for a new code first.", false);
        String clean = normalize(code);
        if (!isValidCode(clean)) throw new PairingException("The code is 6 letters and numbers, 0 to 9 and A to F.", true);
        byte[] secret;
        try {
            RSAPublicKey client = (RSAPublicKey) identity.cert().getPublicKey();
            RSAPublicKey server = (RSAPublicKey) serverCert.getPublicKey();
            secret = secret(client.getModulus(), client.getPublicExponent(), server.getModulus(), server.getPublicExponent(), clean);
        } catch (GeneralSecurityException | ClassCastException e) {
            throw new IOException("Could not read the certificates", e);
        }
        if (!codeChecks(secret, clean)) throw new PairingException("That code is not the one on the TV. Check it and try again.", true);
        send(GoogleRemoteMessages.pairingSecret(secret));
        try {
            expect(GoogleRemoteMessages.PAIR_SECRET_ACK);
        } catch (PairingException e) {
            throw new PairingException("That code is not the one on the TV. Check it and try again.", true);
        }
        // Only now: giving up halfway must not break a remote that worked before.
        identity.forgetPaired();
        identity.markPaired();
        close();
    }

    @Override
    public void close() {
        SSLSocket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // Nothing left to clean up.
            }
        }
    }

    private void send(byte[] message) throws IOException {
        out.write(GoogleRemoteProto.frame(message));
        out.flush();
    }

    private void expect(int kind) throws IOException, PairingException {
        byte[] raw = GoogleRemoteProto.readFrame(in);
        if (raw == null) throw new IOException("The TV closed the connection");
        Fields outer;
        try {
            outer = Fields.parse(raw);
        } catch (IllegalArgumentException e) {
            throw new IOException("The TV sent something unreadable", e);
        }
        if (GoogleRemoteMessages.pairingStatus(outer) != GoogleRemoteMessages.STATUS_OK) {
            throw new PairingException("The TV turned the pairing down. Try again.", false);
        }
        if (GoogleRemoteMessages.pairingKind(outer) != kind) throw new IOException("The TV answered out of order");
    }

    // ---------------------------------------------------------------- The proof (pure)

    static String normalize(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.US);
    }

    static boolean isValidCode(String code) {
        if (code == null || code.length() != CODE_LENGTH) return false;
        for (int i = 0; i < code.length(); i++) {
            if (Character.digit(code.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    /**
     * SHA-256 of the phone's modulus and exponent, the TV's modulus and exponent (each as the
     * fewest big-endian bytes), then the code without its first two characters.
     */
    static byte[] secret(BigInteger clientModulus, BigInteger clientExponent, BigInteger serverModulus,
                         BigInteger serverExponent, String code) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(unsigned(clientModulus));
            sha.update(unsigned(clientExponent));
            sha.update(unsigned(serverModulus));
            sha.update(unsigned(serverExponent));
            sha.update(hexBytes(code.substring(2)));
            return sha.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The TV's code starts with the first byte of the proof; a phone that disagrees has a wrong code. */
    static boolean codeChecks(byte[] secret, String code) {
        return (secret[0] & 0xFF) == Integer.parseInt(code.substring(0, 2), 16);
    }

    static byte[] unsigned(BigInteger n) {
        byte[] b = n.toByteArray();
        if (b.length > 1 && b[0] == 0) {
            byte[] trimmed = new byte[b.length - 1];
            System.arraycopy(b, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return b;
    }

    private static byte[] hexBytes(String hex) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i + 1 < hex.length(); i += 2) {
            out.write((Character.digit(hex.charAt(i), 16) << 4) | Character.digit(hex.charAt(i + 1), 16));
        }
        return out.toByteArray();
    }
}
