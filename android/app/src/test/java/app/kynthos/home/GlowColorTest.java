package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GlowColorTest {
    private static final int FALLBACK = 0xFFFF2D55;

    private static float hueOf(int argb) {
        return GlowColor.hsv((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF)[0];
    }

    @Test
    public void goldArtGlowsGold() {
        int gold = 0xFFB08A2E;
        int dark = 0xFF1A1408;
        int glow = GlowColor.fromPixels(new int[]{gold, gold, gold, dark}, FALLBACK);
        float h = hueOf(glow);
        assertTrue("hue " + h, h > 30 && h < 55);
    }

    @Test
    public void blueArtGlowsBlue() {
        int blue = 0xFF3A6EC8;
        int glow = GlowColor.fromPixels(new int[]{blue, blue}, FALLBACK);
        float h = hueOf(glow);
        assertTrue("hue " + h, h > 200 && h < 230);
    }

    @Test
    public void theGlowIsAlwaysVivid() {
        int dull = 0xFF4A4438;
        int glow = GlowColor.fromPixels(new int[]{dull, 0xFF5A4A30}, FALLBACK);
        float[] hsv = GlowColor.hsv((glow >> 16) & 0xFF, (glow >> 8) & 0xFF, glow & 0xFF);
        assertTrue(hsv[1] >= GlowColor.MIN_SATURATION - 0.02f);
        assertTrue(hsv[2] >= GlowColor.MIN_VALUE - 0.02f);
        assertEquals(0xFF, glow >>> 24);
    }

    @Test
    public void greyOrMissingArtUsesTheFallback() {
        assertEquals(FALLBACK, GlowColor.fromPixels(new int[]{0xFF808080, 0xFF202020}, FALLBACK));
        assertEquals(FALLBACK, GlowColor.fromPixels(new int[0], FALLBACK));
        assertEquals(FALLBACK, GlowColor.fromPixels(null, FALLBACK));
    }
}
