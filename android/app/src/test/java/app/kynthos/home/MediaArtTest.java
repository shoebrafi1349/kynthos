package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class MediaArtTest {
    @Test
    public void schemeIsReadCaseInsensitively() {
        assertEquals(MediaArt.Scheme.HTTPS, MediaArt.schemeOf("https://i.scdn.co/image/abc"));
        assertEquals(MediaArt.Scheme.HTTPS, MediaArt.schemeOf("  HTTPS://i.scdn.co/image/abc"));
        assertEquals(MediaArt.Scheme.HTTP, MediaArt.schemeOf("http://example.com/a.jpg"));
        assertEquals(MediaArt.Scheme.OTHER, MediaArt.schemeOf("content://media/art/1"));
        assertEquals(MediaArt.Scheme.OTHER, MediaArt.schemeOf("file:///sdcard/a.jpg"));
        assertEquals(MediaArt.Scheme.OTHER, MediaArt.schemeOf(null));
    }

    @Test
    public void onlyWebAddressesWithAHostAndNoLoginAreLoaded() {
        assertTrue(MediaArt.isWebArt("https://i.scdn.co/image/abc"));
        assertFalse(MediaArt.isWebArt("content://media/art/1"));
        assertFalse(MediaArt.isWebArt("https:///no-host"));
        assertFalse(MediaArt.isWebArt("https://user:pw@example.com/a.jpg"));
        assertFalse(MediaArt.isWebArt("https://exa mple.com/a.jpg"));
        assertFalse(MediaArt.isWebArt(null));
    }

    @Test
    public void anHttpsAddressIsTriedOnce() {
        assertEquals(Collections.singletonList("https://i.scdn.co/a"), MediaArt.candidates("https://i.scdn.co/a"));
    }

    @Test
    public void anHttpAddressIsTriedAsHttpsFirstThenAsGiven() {
        assertEquals(Arrays.asList("https://example.com/a.jpg", "http://example.com/a.jpg"),
                MediaArt.candidates("http://example.com/a.jpg"));
    }

    @Test
    public void anAddressThatIsNotWebHasNothingToTry() {
        assertTrue(MediaArt.candidates("content://media/art/1").isEmpty());
    }

    @Test
    public void aDeclaredLengthOverTheCapIsRefusedAndAnUnknownOneIsAllowed() {
        assertTrue(MediaArt.lengthAllowed(MediaArt.MAX_BYTES, MediaArt.MAX_BYTES));
        assertFalse(MediaArt.lengthAllowed(MediaArt.MAX_BYTES + 1L, MediaArt.MAX_BYTES));
        assertTrue(MediaArt.lengthAllowed(-1, MediaArt.MAX_BYTES));
    }

    @Test
    public void theCapIsTwoMegabytes() {
        assertEquals(2 * 1024 * 1024, MediaArt.MAX_BYTES);
    }

    @Test
    public void aCoverIsShrunkInPowersOfTwoButNeverBelowTheTarget() {
        assertEquals(1, MediaArt.sampleSize(640, 640, 512));
        assertEquals(1, MediaArt.sampleSize(800, 800, 512));
        assertEquals(2, MediaArt.sampleSize(1024, 1024, 512));
        assertEquals(4, MediaArt.sampleSize(2400, 2400, 512));
        assertEquals(1, MediaArt.sampleSize(300, 300, 512));
    }

    @Test
    public void theLongerSideDecidesTheShrink() {
        assertEquals(2, MediaArt.sampleSize(1100, 400, 512));
    }
}
