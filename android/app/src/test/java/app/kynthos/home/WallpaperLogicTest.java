package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WallpaperLogicTest {

    @Test
    public void dimClampingWithinBounds() {
        assertEquals(0.45f, WallpaperLogic.clampDim(0.45f), 0.001f);
        assertEquals(0.0f, WallpaperLogic.clampDim(0.0f), 0.001f);
        assertEquals(1.0f, WallpaperLogic.clampDim(1.0f), 0.001f);
        assertEquals(0.0f, WallpaperLogic.clampDim(-0.5f), 0.001f);
        assertEquals(1.0f, WallpaperLogic.clampDim(1.8f), 0.001f);
        assertEquals(WallpaperLogic.DEFAULT_DIM, WallpaperLogic.clampDim(Float.NaN), 0.001f);
    }

    @Test
    public void blurClampingWithinBounds() {
        assertEquals(0.30f, WallpaperLogic.clampBlur(0.30f), 0.001f);
        assertEquals(0.0f, WallpaperLogic.clampBlur(0.0f), 0.001f);
        assertEquals(1.0f, WallpaperLogic.clampBlur(1.0f), 0.001f);
        assertEquals(0.0f, WallpaperLogic.clampBlur(-0.2f), 0.001f);
        assertEquals(1.0f, WallpaperLogic.clampBlur(1.5f), 0.001f);
        assertEquals(WallpaperLogic.DEFAULT_BLUR, WallpaperLogic.clampBlur(Float.NaN), 0.001f);
    }

    @Test
    public void paletteValidationMatchesApprovedEight() {
        String[] expected = {"ember", "neon", "aurora", "dusk", "ocean", "rose", "forest", "sunset"};
        for (String p : expected) {
            assertTrue("Palette should be valid: " + p, WallpaperLogic.isValidPalette(p));
            assertTrue("Uppercase should also be valid: " + p, WallpaperLogic.isValidPalette(p.toUpperCase()));
            assertEquals(p, WallpaperLogic.normalizePalette(p));
        }
        assertFalse(WallpaperLogic.isValidPalette("unknown"));
        assertFalse(WallpaperLogic.isValidPalette(null));
        assertFalse(WallpaperLogic.isValidPalette("random"));

        assertNull(WallpaperLogic.normalizePalette(null));
        assertNull(WallpaperLogic.normalizePalette("random"));
        assertNull(WallpaperLogic.normalizePalette("invalid_palette"));
    }

    @Test
    public void typeNormalizationDefaultsToWash() {
        assertEquals("wash", WallpaperLogic.normalizeType("wash"));
        assertEquals("wash", WallpaperLogic.normalizeType("WASH"));
        assertEquals("photo", WallpaperLogic.normalizeType("photo"));
        assertEquals("photo", WallpaperLogic.normalizeType("PHOTO"));
        assertEquals("game", WallpaperLogic.normalizeType("game"));
        assertEquals("game", WallpaperLogic.normalizeType("game_art"));

        assertEquals("wash", WallpaperLogic.normalizeType(null));
        assertEquals("wash", WallpaperLogic.normalizeType(""));
        assertEquals("wash", WallpaperLogic.normalizeType("other"));
    }

    @Test
    public void labelFormattingReflectsPercentages() {
        assertEquals("Dim 45 percent · Blur 30 percent", WallpaperLogic.formatDimBlurLabel(0.45f, 0.30f));
        assertEquals("Dim 0 percent · Blur 100 percent", WallpaperLogic.formatDimBlurLabel(0.0f, 1.0f));
    }

    @Test
    public void centerCropForLandscape16x9Source() {
        int[] crop = WallpaperLogic.calculateCenterCrop(1920, 1080, 16f / 9f);
        assertArrayEquals(new int[]{0, 0, 1920, 1080}, crop);
    }

    @Test
    public void centerCropForPortraitSource() {
        // 1080 x 1920 portrait source, center cropped to 16:9
        int[] crop = WallpaperLogic.calculateCenterCrop(1080, 1920, 16f / 9f);
        int expectedH = Math.round(1080 / (16f / 9f)); // 607.5 -> 608
        int expectedTop = (1920 - expectedH) / 2;
        assertEquals(0, crop[0]);
        assertEquals(expectedTop, crop[1]);
        assertEquals(1080, crop[2]);
        assertEquals(expectedH, crop[3]);
    }

    @Test
    public void centerCropForWiderSource() {
        // Ultra-wide source: 2560 x 1080
        int[] crop = WallpaperLogic.calculateCenterCrop(2560, 1080, 16f / 9f);
        int expectedW = Math.round(1080 * (16f / 9f)); // 1920
        int expectedLeft = (2560 - expectedW) / 2; // 320
        assertEquals(expectedLeft, crop[0]);
        assertEquals(0, crop[1]);
        assertEquals(expectedW, crop[2]);
        assertEquals(1080, crop[3]);
    }

    @Test
    public void choiceSerializationAndDeserialization() {
        WallpaperStore.Choice choice = new WallpaperStore.Choice("wash", "neon", 0.50f, 0.25f);
        String json = WallpaperLogic.choiceToJson(choice);
        assertNotNull(json);

        WallpaperStore.Choice parsed = WallpaperLogic.choiceFromJson(json);
        assertEquals("wash", parsed.type);
        assertEquals("neon", parsed.palette);
        assertEquals(0.50f, parsed.dim, 0.001f);
        assertEquals(0.25f, parsed.blur, 0.001f);
        assertTrue(parsed.isFixedWash());
        assertFalse(parsed.isRandomWash());
    }

    @Test
    public void choiceFallbackOnCorruptJson() {
        WallpaperStore.Choice fallback = WallpaperLogic.choiceFromJson("{invalid json}");
        assertEquals("wash", fallback.type);
        assertNull(fallback.palette);
        assertEquals(WallpaperLogic.DEFAULT_DIM, fallback.dim, 0.001f);
        assertEquals(WallpaperLogic.DEFAULT_BLUR, fallback.blur, 0.001f);
        assertTrue(fallback.isRandomWash());
    }

    @Test
    public void hourLampIsItsOwnChoiceNotARandomOrFixedWash() {
        assertEquals("hour", WallpaperLogic.normalizePalette("Hour"));
        WallpaperStore.Choice hour = new WallpaperStore.Choice("wash", "hour", 0.4f, 0.3f);
        assertTrue(hour.isHourLamp());
        assertFalse(hour.isFixedWash());
        assertFalse(hour.isRandomWash());
        WallpaperStore.Choice random = new WallpaperStore.Choice("wash", "random", 0.4f, 0.3f);
        assertTrue(random.isRandomWash());
        assertFalse(random.isHourLamp());
    }
}
