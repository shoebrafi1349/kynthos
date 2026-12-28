package app.kynthos.home;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Checks a downloaded update file against a published SHA-256 before it is offered for install. */
final class UpdateVerify {
    static final String DAMAGED = "The update file was damaged. Try again later.";
    static final String SUMS_NAME = "SHA256SUMS.txt";

    private UpdateVerify() {}

    /** A clean lower-case 64-digit hex hash, or null when {@code s} is not one (blank counts as none). */
    static String cleanHash(String s) {
        if (s == null) return null;
        String t = s.trim().toLowerCase(Locale.ROOT);
        return t.matches("[0-9a-f]{64}") ? t : null;
    }

    /** The SHA-256 of a file, lower-case hex. */
    static String sha256Of(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("No SHA-256 here", e);
        }
    }

    /**
     * Checks {@code file} against {@code expected}. A blank or missing hash means the source did not
     * publish one: nothing is checked. A hash that is present must match, or the file is deleted and
     * the plain "damaged" message is thrown.
     */
    static void verify(File file, String expected) throws IOException {
        if (expected == null || expected.trim().isEmpty()) return;
        String want = cleanHash(expected);
        if (want == null || !want.equals(sha256Of(file))) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw new KynthosApi.ApiException(0, DAMAGED);
        }
    }

    /**
     * For a download from the internet: a release that published no hash is refused too, so nobody can
     * get around the check by leaving the hash file out.
     */
    static void verifyStrict(File file, String expected) throws IOException {
        if (expected == null || expected.trim().isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw new KynthosApi.ApiException(0, DAMAGED);
        }
        verify(file, expected);
    }

    /** The hash listed for {@code fileName} in a SHA256SUMS text ("hex  name" per line), or null. */
    static String hashFromSums(String sums, String fileName) {
        if (sums == null || fileName == null) return null;
        for (String line : sums.split("\\r?\\n")) {
            String l = line.trim();
            int sp = l.indexOf(' ');
            if (sp != 64) continue;
            String name = l.substring(sp + 1).trim();
            if (name.startsWith("*")) name = name.substring(1);
            if (name.equals(fileName)) return cleanHash(l.substring(0, sp));
        }
        return null;
    }
}
