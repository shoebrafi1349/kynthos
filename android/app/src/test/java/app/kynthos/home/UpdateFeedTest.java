package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.junit.Test;

/** The public update feed: a GitHub "latest release" answer becomes the same record the PC's feed gives. */
public class UpdateFeedTest {
    private static final String RELEASE = "{\"tag_name\":\"v1.4.0\",\"draft\":false,\"prerelease\":false,"
            + "\"body\":\"Faster start\",\"assets\":["
            + "{\"name\":\"kynthos-phone-arm64-v8a-140.apk\",\"size\":1000,"
            + "\"browser_download_url\":\"https://github.com/example/kynthos/releases/download/v1.4.0/a.apk\"},"
            + "{\"name\":\"kynthos-tv-armeabi-v7a-140.apk\",\"size\":2000,"
            + "\"browser_download_url\":\"https://github.com/example/kynthos/releases/download/v1.4.0/b.apk\"},"
            + "{\"name\":\"notes.txt\",\"size\":5,\"browser_download_url\":\"https://example.com/n\"}]}";

    @Test
    public void picksTheAssetOfThisVariantAndCpu() throws IOException {
        UpdateFeed.Parsed p = UpdateFeed.parseRelease(RELEASE, "armeabi-v7a", "tv");
        assertNotNull(p);
        assertEquals(140, p.latest.version_code);
        assertEquals("1.4.0", p.latest.version_name);
        assertEquals(2000, p.latest.size_bytes);
        assertEquals("Faster start", p.latest.notes);
        assertTrue(p.asset.url.endsWith("/b.apk"));
    }

    @Test
    public void noAssetForThisDeviceMeansNoUpdate() throws IOException {
        assertNull(UpdateFeed.parseRelease(RELEASE, "x86_64", "phone"));
    }

    @Test
    public void draftsAndPrereleasesAreIgnored() throws IOException {
        assertNull(UpdateFeed.parseRelease(RELEASE.replace("\"draft\":false", "\"draft\":true"),
                "arm64-v8a", "phone"));
        assertNull(UpdateFeed.parseRelease(RELEASE.replace("\"prerelease\":false", "\"prerelease\":true"),
                "arm64-v8a", "phone"));
    }

    @Test
    public void plainHttpDownloadsAreRefused() throws IOException {
        String http = RELEASE.replace("https://github.com", "http://github.com");
        assertNull(UpdateFeed.parseRelease(http, "arm64-v8a", "phone"));
    }

    @Test(expected = IOException.class)
    public void anAnswerThatIsNotJsonIsAnError() throws IOException {
        UpdateFeed.parseRelease("<html>", "arm64-v8a", "phone");
    }

    @Test
    public void tagsLoseTheirV() {
        assertEquals("2.0", UpdateFeed.versionName("v2.0"));
        assertEquals("2.0", UpdateFeed.versionName("2.0"));
        assertEquals("", UpdateFeed.versionName(null));
    }

    @Test
    public void repoNamesAreChecked() {
        assertTrue(UpdateFeed.validRepo("example/kynthos"));
        assertFalse(UpdateFeed.validRepo(""));
        assertFalse(UpdateFeed.validRepo("example/kynthos/../x"));
        assertFalse(UpdateFeed.validRepo("a b/c"));
    }

    @Test
    public void privateBuildsKeepThePcFeedAndPublicOnesUseGithub() throws IOException {
        UpdateFeed pc = new UpdateFeed() {
            @Override
            public KynthosApi.KynthosLatest latest(String abi, String variant) {
                return null;
            }

            @Override
            public void download(String abi, java.io.File dest, KynthosApi.ByteProgress progress) {
            }
        };
        assertSame(pc, UpdateFeed.choose(pc, true, ""));
        UpdateFeed pub = UpdateFeed.choose(pc, false, "");
        assertTrue(pub instanceof UpdateFeed.Github);
        assertNull(pub.latest("arm64-v8a", "phone")); // no public repo yet: does nothing
    }
}
