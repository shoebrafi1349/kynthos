package app.kynthos.home;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for pure static palette tokens and helpers.
 * Plain Java only, no Android classes.
 */
public class PhoneThemeTest {

    @Test
    public void theIconFollowsTheAccentOnThePhoneAndStaysIceOnTheTv() {
        assertEquals("E1", KynthosPalettes.iconKey(false, "ice"));
        assertEquals("E3", KynthosPalettes.iconKey(false, "mint"));
        assertEquals("E8", KynthosPalettes.iconKey(false, "mono"));
        assertEquals("E1", KynthosPalettes.iconKey(false, "unknown"));
        assertEquals("E1", KynthosPalettes.iconKey(false, null));
        for (KynthosPalettes.Palette p : KynthosPalettes.PALETTES) assertEquals("E1", KynthosPalettes.iconKey(true, p.key));
    }

    @Test
    public void testPalettesCountAndUniqueKeys() {
        assertEquals(8, KynthosPalettes.PALETTES.length);
        Set<String> keys = new HashSet<>();
        for (KynthosPalettes.Palette p : KynthosPalettes.PALETTES) {
            assertNotNull(p.key);
            assertNotNull(p.name);
            assertTrue("Duplicate key: " + p.key, keys.add(p.key));
        }
    }

    @Test
    public void testIcePaletteTokens() {
        KynthosPalettes.Palette ice = KynthosPalettes.find("ice");
        assertNotNull(ice);
        assertEquals("ice", ice.key);
        assertEquals(0xFFA9DCFF, ice.accent);
        assertEquals(0xFF5F8CF0, ice.accentDeep);
        assertEquals(0xFF182860, ice.onAccent);
    }

    @Test
    public void testCrimsonPaletteTokens() {
        KynthosPalettes.Palette crimson = KynthosPalettes.find("crimson");
        assertNotNull(crimson);
        assertEquals("crimson", crimson.key);
        assertEquals(0xFF9FE9F7, crimson.accent);
        assertEquals(0xFF27A5C9, crimson.accentDeep);
        assertEquals(0xFF0B3D55, crimson.onAccent);
    }

    @Test
    public void testFindFallbackToIce() {
        KynthosPalettes.Palette fallbackNull = KynthosPalettes.find(null);
        assertNotNull(fallbackNull);
        assertEquals("ice", fallbackNull.key);

        KynthosPalettes.Palette fallbackUnknown = KynthosPalettes.find("unknown_key");
        assertNotNull(fallbackUnknown);
        assertEquals("ice", fallbackUnknown.key);
    }

    @Test
    public void testSlotOffset() {
        assertEquals(0, KynthosPalettes.slotOffset(0, 100));
        assertEquals(100, KynthosPalettes.slotOffset(1, 100));
        assertEquals(200, KynthosPalettes.slotOffset(2, 100));
    }
}
