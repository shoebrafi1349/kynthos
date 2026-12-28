package app.kynthos.home;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The matching number: 4 digits (the code flow, v1) or 6 digits (the request flow, {@link #computeV2},
 * v2.1) the PC and this device work out on their own. The person compares
 * the number on the screen of this device with the one the PC shows before clicking Allow. A device
 * that reached the wrong PC (one with its own certificate) works out a different number from the one
 * the real PC shows, so the mistake is caught by the person's eyes.
 * <p>
 * Exactly as the PC computes it (docs/family-edition-http.md, pair_number.rs):
 * {@code SHA-256("Kynthos pairing v1\n" + fp + "\n" + secret)}, first 4 bytes as a big-endian number,
 * modulo 10000, shown with leading zeros.
 * <ul>
 *   <li>{@code fp}: the PC certificate's SHA-256 as 64 lowercase hex digits, as seen on this device's
 *       connection; empty text when the connection is not TLS (the away-from-home network).</li>
 *   <li>{@code secret}: the 6 digit pairing code typed, scanned or shown when there is one, else the
 *       random request nonce the device chose.</li>
 * </ul>
 * Plain Java so it can be unit tested.
 */
final class PairNumber {
    private PairNumber() {}

    private static final String DOMAIN = "Kynthos pairing v1\n";
    private static final int MODULO = 10_000;
    private static final int MODULO_V2 = 1_000_000;

    /** The 4 digit number (with leading zeros) for this connection and secret. */
    static String compute(String fp, String secret) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(DOMAIN.getBytes(StandardCharsets.UTF_8));
            sha.update((fp == null ? "" : fp.toLowerCase(java.util.Locale.US)).getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
            sha.update((secret == null ? "" : secret).getBytes(StandardCharsets.UTF_8));
            byte[] d = sha.digest();
            long n = ((d[0] & 0xffL) << 24) | ((d[1] & 0xffL) << 16) | ((d[2] & 0xffL) << 8) | (d[3] & 0xffL);
            return String.format(java.util.Locale.US, "%04d", n % MODULO);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String DOMAIN_V2 = "Kynthos pairing v2\n";
    private static final String COMMIT_DOMAIN = "Kynthos commit v1\n";

    /**
     * The v2 number of the request flow (docs/pairing-v2-spec.md):
     * {@code SHA-256("Kynthos pairing v2\n" + fp + "\n" + nonce + "\n" + pcRandom)}, first 4 bytes big-endian,
     * modulo 1,000,000, written with 6 digits (v2.1). {@code pcRandom} is what this device RECEIVED from the PC.
     */
    static String computeV2(String fp, String nonce, String pcRandom) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(DOMAIN_V2.getBytes(StandardCharsets.UTF_8));
            sha.update((fp == null ? "" : fp.toLowerCase(java.util.Locale.US)).getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
            sha.update((nonce == null ? "" : nonce).getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
            sha.update((pcRandom == null ? "" : pcRandom).getBytes(StandardCharsets.UTF_8));
            byte[] d = sha.digest();
            long n = ((d[0] & 0xffL) << 24) | ((d[1] & 0xffL) << 16) | ((d[2] & 0xffL) << 8) | (d[3] & 0xffL);
            return String.format(java.util.Locale.US, "%06d", n % MODULO_V2);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A number split into two halves for the screen: "317076" becomes "317 076", "8294" becomes "38 16". */
    static String grouped(String number) {
        if (number == null) return "";
        int n = number.length();
        if (n != 4 && n != 6) return number;
        return number.substring(0, n / 2) + " " + number.substring(n / 2);
    }

    /** The commit sent before the nonce: lowercase hex SHA-256 of {@code "Kynthos commit v1\n" + nonce}. */
    static String commit(String nonce) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(COMMIT_DOMAIN.getBytes(StandardCharsets.UTF_8));
            sha.update((nonce == null ? "" : nonce).getBytes(StandardCharsets.UTF_8));
            byte[] d = sha.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(String.format(java.util.Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
