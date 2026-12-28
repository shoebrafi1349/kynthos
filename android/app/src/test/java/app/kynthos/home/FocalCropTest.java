package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** Unit tests for focal crop math and logo style normalization in FocalCrop. */
public class FocalCropTest {
    @Test
    public void missingOrNonFiniteFocusDefaultsToCenterAndClamps() {
        assertArrayEquals(new float[]{0.5f, 0.5f}, FocalCrop.normalizeFocus(null), 0.0001f);
        assertArrayEquals(new float[]{0.5f, 0.5f}, FocalCrop.normalizeFocus(new float[]{0.2f}), 0.0001f);
        assertArrayEquals(new float[]{0.0f, 1.0f}, FocalCrop.normalizeFocus(new float[]{-0.5f, 1.5f}), 0.0001f);
        assertArrayEquals(new float[]{0.5f, 0.5f}, FocalCrop.normalizeFocus(new float[]{Float.NaN, Float.POSITIVE_INFINITY}), 0.0001f);
    }

    @Test
    public void horizontalOverflowPansFromLeftToCenterToRight() {
        // 1920x620 hero inside 1080x993 portrait hero container: scale = 993 / 620, scaledW = 3075.0967
        int vw = 1080, vh = 993, sw = 1920, sh = 620;
        float expectedScale = (float) vh / sh;
        float overflowX = vw - sw * expectedScale;

        FocalCrop.CropParams left = FocalCrop.compute(vw, vh, sw, sh, new float[]{0f, 0.5f});
        assertEquals(expectedScale, left.scale, 0.0001f);
        assertEquals(0f, left.dx, 0.001f);
        assertEquals(0f, left.dy, 0.001f);

        FocalCrop.CropParams center = FocalCrop.compute(vw, vh, sw, sh, null);
        assertEquals(overflowX * 0.5f, center.dx, 0.01f);

        FocalCrop.CropParams right = FocalCrop.compute(vw, vh, sw, sh, new float[]{1f, 0.5f});
        assertEquals(overflowX, right.dx, 0.01f);
    }

    @Test
    public void verticalOverflowPansFromTopToBottom() {
        // 1600x900 image inside 1920x620 banner box: scale = 1.2, scaledH = 1080, overflowY = -460
        int vw = 1920, vh = 620, sw = 1600, sh = 900;
        FocalCrop.CropParams top = FocalCrop.compute(vw, vh, sw, sh, new float[]{0.5f, 0f});
        assertEquals(1.2f, top.scale, 0.0001f);
        assertEquals(0f, top.dx, 0.001f);
        assertEquals(0f, top.dy, 0.001f);

        FocalCrop.CropParams bottom = FocalCrop.compute(vw, vh, sw, sh, new float[]{0.5f, 1f});
        assertEquals(-460f, bottom.dy, 0.01f);
    }

    @Test
    public void invalidDimensionsReturnSafeIdentityParams() {
        FocalCrop.CropParams p = FocalCrop.compute(0, 100, 1920, 620, null);
        assertEquals(1f, p.scale, 0.0001f);
        assertEquals(0f, p.dx, 0.0001f);
        assertEquals(0f, p.dy, 0.0001f);
    }

    @Test
    public void logoStyleNormalizesShadowAndGlowOnly() {
        assertEquals("shadow", FocalCrop.normalizeLogoStyle("shadow"));
        assertEquals("glow", FocalCrop.normalizeLogoStyle(" GLOW "));
        assertNull(FocalCrop.normalizeLogoStyle(null));
        assertNull(FocalCrop.normalizeLogoStyle(""));
        assertNull(FocalCrop.normalizeLogoStyle("original"));
        assertNull(FocalCrop.normalizeLogoStyle("other"));
    }
}
