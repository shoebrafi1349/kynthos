package app.kynthos.home;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** The text a phone signs to unlock the PC, and the check number. The PC has the same rules (wake_unlock/proof.rs). */
final class UnlockProof {
    /** This phone just woke the PC. Counts only shortly after the PC woke up. */
    static final String WAKE = "wake";
    /** The PC was awake and locked, and the person pressed Unlock. */
    static final String PRESS = "press";
    /** The point is the last 65 bytes of an exported EC P-256 key. */
    private static final int POINT_LENGTH = 65;

    private UnlockProof() {}

    static String message(String pcId, String phoneId, String purpose, String challenge) {
        return "kynthos-unlock-v1\npc=" + pcId + "\nphone=" + phoneId + "\npurpose=" + purpose + "\nchallenge=" + challenge;
    }

    static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }

    /** Twenty digits from the phone's key, shown on the phone and on the PC, so the owner allows the right phone. */
    static String checkNumber(byte[] exportedKey) {
        if (exportedKey == null || exportedKey.length < POINT_LENGTH) return "";
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Android has it
        }
        sha.update(exportedKey, exportedKey.length - POINT_LENGTH, POINT_LENGTH);
        byte[] digest = sha.digest();
        java.math.BigInteger number = new java.math.BigInteger(1, java.util.Arrays.copyOf(digest, 16))
                .mod(java.math.BigInteger.TEN.pow(20));
        String digits = String.format(Locale.ROOT, "%020d", number);
        return digits.replaceAll("(\\d{4})(?=\\d)", "$1 ");
    }

    static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
