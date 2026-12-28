package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PhotoSizeTest {
    @Test
    public void aBigLandscapePhotoShrinksToTheLongestEdge() {
        assertArrayEquals(new int[]{1920, 1440}, PhotoSize.scaledSize(4000, 3000, 1920));
    }

    @Test
    public void aBigPortraitPhotoShrinksByItsHeight() {
        assertArrayEquals(new int[]{1440, 1920}, PhotoSize.scaledSize(3000, 4000, 1920));
    }

    @Test
    public void aSmallPhotoIsNeverEnlarged() {
        assertArrayEquals(new int[]{800, 600}, PhotoSize.scaledSize(800, 600, 1920));
    }

    @Test
    public void aNonsenseSizeBecomesOnePixel() {
        assertArrayEquals(new int[]{1, 1}, PhotoSize.scaledSize(0, -5, 1920));
    }

    @Test
    public void aVeryThinPhotoKeepsAtLeastOnePixel() {
        int[] s = PhotoSize.scaledSize(100000, 10, 1920);
        assertEquals(1920, s[0]);
        assertEquals(1, s[1]);
    }

    @Test
    public void decodingDividesByAPowerOfTwoWithoutGoingUnderTheTarget() {
        assertEquals(2, PhotoSize.sampleSize(4000, 3000, 1920));
        assertEquals(4, PhotoSize.sampleSize(8000, 6000, 1920));
        assertEquals(1, PhotoSize.sampleSize(3000, 2000, 1920));
        assertEquals(1, PhotoSize.sampleSize(800, 600, 1920));
    }

    @Test
    public void theByteLimitIsUnderTwoMegabytes() {
        assertTrue(PhotoSize.fits(1_000_000));
        assertTrue(PhotoSize.fits(PhotoSize.MAX_BYTES));
        assertFalse(PhotoSize.fits(PhotoSize.MAX_BYTES + 1));
        assertFalse(PhotoSize.fits(2 * 1024 * 1024));
        assertFalse(PhotoSize.fits(0));
    }

    @Test
    public void shrinkingStopsAtASmallestEdge() {
        assertEquals(1440, PhotoSize.shrinkEdge(1920));
        assertEquals(1080, PhotoSize.shrinkEdge(1440));
        assertEquals(0, PhotoSize.shrinkEdge(640));
        assertEquals(0, PhotoSize.shrinkEdge(800));
    }
}
