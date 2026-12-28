package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class UpdateVerifyTest {
    // SHA-256 of the ASCII text "abc".
    private static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static File file(String text) throws IOException {
        File f = File.createTempFile("verify", ".apk");
        f.deleteOnExit();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.US_ASCII));
        return f;
    }

    @Test
    public void hashOfFile() throws IOException {
        assertEquals(ABC, UpdateVerify.sha256Of(file("abc")));
    }

    @Test
    public void matchingHashPasses_caseAndSpacesIgnored() throws IOException {
        File f = file("abc");
        UpdateVerify.verify(f, " " + ABC.toUpperCase() + " ");
        assertTrue(f.exists());
    }

    @Test
    public void noHashKeepsOldBehaviour() throws IOException {
        File f = file("abc");
        UpdateVerify.verify(f, null);
        UpdateVerify.verify(f, "");
        assertTrue(f.exists());
    }

    @Test
    public void aDownloadWithoutAPublishedHashIsRefusedWhenStrict() throws IOException {
        for (String none : new String[]{null, "", "  "}) {
            File f = file("abc");
            try {
                UpdateVerify.verifyStrict(f, none);
                fail("expected a failure");
            } catch (KynthosApi.ApiException e) {
                assertEquals(UpdateVerify.DAMAGED, KynthosText.failureWords(e));
            }
            assertFalse(f.exists());
        }
        File good = file("abc");
        UpdateVerify.verifyStrict(good, ABC);
        assertTrue(good.exists());
    }

    @Test
    public void mismatchDeletesFileAndSaysDamaged() throws IOException {
        File f = file("abd");
        try {
            UpdateVerify.verify(f, ABC);
            fail("expected a failure");
        } catch (KynthosApi.ApiException e) {
            assertEquals(UpdateVerify.DAMAGED, KynthosText.failureWords(e));
        }
        assertFalse(f.exists());
    }

    @Test
    public void malformedHashCountsAsMismatch() throws IOException {
        File f = file("abc");
        try {
            UpdateVerify.verify(f, "not-a-hash");
            fail("expected a failure");
        } catch (KynthosApi.ApiException expected) {
            assertFalse(f.exists());
        }
    }

    @Test
    public void sumsLineIsFound() {
        String sums = ABC + "  kynthos-phone-arm64-v8a-57.apk\r\n"
                + "0000000000000000000000000000000000000000000000000000000000000000 *other.apk\n";
        assertEquals(ABC, UpdateVerify.hashFromSums(sums, "kynthos-phone-arm64-v8a-57.apk"));
        assertEquals("0".repeat(64), UpdateVerify.hashFromSums(sums, "other.apk"));
        assertNull(UpdateVerify.hashFromSums(sums, "missing.apk"));
        assertNull(UpdateVerify.hashFromSums("garbage", "x.apk"));
        assertNull(UpdateVerify.hashFromSums(null, "x.apk"));
    }

    @Test
    public void releaseWithSumsAssetExposesItsUrl() throws IOException {
        String json = "{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v1\",\"body\":\"\",\"assets\":["
                + "{\"name\":\"kynthos-phone-arm64-v8a-57.apk\",\"size\":1,"
                + "\"browser_download_url\":\"https://example.com/a.apk\"},"
                + "{\"name\":\"SHA256SUMS.txt\",\"size\":1,\"browser_download_url\":\"https://example.com/s.txt\"}]}";
        UpdateFeed.Parsed p = UpdateFeed.parseRelease(json, "arm64-v8a", "phone");
        assertEquals("https://example.com/s.txt", p.sumsUrl);
        UpdateFeed.Parsed none = UpdateFeed.parseRelease(json.replace("SHA256SUMS.txt", "x.txt"),
                "arm64-v8a", "phone");
        assertNull(none.sumsUrl);
    }
}
