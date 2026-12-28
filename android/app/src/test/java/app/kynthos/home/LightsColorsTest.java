package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;

/**
 * Unit tests for {@link LightsColors} HSL opposite colour maths and
 * {@link LightsPlusLogic} source/preview helpers.
 */
public class LightsColorsTest {
    @Test
    public void oppositeRotatesHueBy180AndPreservesSaturationAndLightness() {
        assertEquals(0xFF00FFFF, LightsColors.opposite(0xFFFF0000));
        assertEquals(0xFFFF00FF, LightsColors.opposite(0xFF00FF00));
        assertEquals(0xFFFFFF00, LightsColors.opposite(0xFF0000FF));
        assertEquals(0xFFFF0000, LightsColors.opposite(0xFF00FFFF));
        assertEquals(0xFF8CD9D9, LightsColors.opposite(0xFFD98C8C));
    }

    @Test
    public void oppositeFallsBackToBlueForNearGreyWhiteOrBlack() {
        assertEquals(0xFF3B82F6, LightsColors.opposite(0xFFFFFFFF));
        assertEquals(0xFF3B82F6, LightsColors.opposite(0xFF000000));
        assertEquals(0xFF3B82F6, LightsColors.opposite(0xFF808080));
        assertEquals(0xFF3B82F6, LightsColors.opposite(0xFF8A7E7E));
        assertEquals(0xFF3B82F6, LightsColors.opposite(0xFF200000));
        assertEquals(0xFF3B82F6, LightsColors.opposite(0xFFFFE0E0));
    }

    @Test
    public void oppositeHexFormatsAndHandlesInvalidInput() {
        assertEquals("#00FFFF", LightsColors.oppositeHex("#ff0000"));
        assertEquals("#3B82F6", LightsColors.oppositeHex("#FFFFFF"));
        assertEquals("#3B82F6", LightsColors.oppositeHex(null));
        assertEquals("#3B82F6", LightsColors.oppositeHex("not-a-color"));
    }

    @Test
    public void isManualSourceAndSolidLookPreview() {
        LightsModels.LightsState state = new LightsModels.LightsState();
        state.source = "schedule";
        assertFalse(LightsPlusLogic.isManualSource(state));
        state.source = "game";
        assertFalse(LightsPlusLogic.isManualSource(state));
        state.source = "default";
        assertFalse(LightsPlusLogic.isManualSource(state));
        state.source = "manual";
        assertTrue(LightsPlusLogic.isManualSource(state));

        LightsModels.LightsPartInfo part = new LightsModels.LightsPartInfo();
        part.id = "gpu:all";
        state.parts = Collections.singletonList(part);
        state.now = new LightsModels.Look();
        state.now.brightness = 60;

        LightsModels.Look preview = LightsPlusLogic.solidLookForPreview(state, "#22c55e");
        assertEquals("still", preview.effect);
        assertEquals(60, preview.brightness);
        assertNotNull(preview.parts.get("gpu:all"));
        assertTrue(preview.parts.get("gpu:all").on);
        assertEquals(Collections.singletonList("#22C55E"), preview.parts.get("gpu:all").colors);
    }
}
