package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

public class WashLogicTest {
    @Test
    public void exactlyEightPalettesAreDefined() {
        assertEquals(8, WashLogic.PALETTE_NAMES.size());
        for (String name : WashLogic.PALETTE_NAMES) {
            WashLogic.Palette p = WashLogic.palette(name);
            assertNotNull(p);
            assertEquals(name, p.name);
            assertEquals(3, p.colors().length);
        }
    }

    @Test
    public void exactColorsMatchMockup() {
        WashLogic.Palette ember = WashLogic.palette("ember");
        assertEquals(0xFFF5A524, ember.c1);
        assertEquals(0xFFE2263F, ember.c2);
        assertEquals(0xFF7A3CFF, ember.c3);

        WashLogic.Palette neon = WashLogic.palette("neon");
        assertEquals(0xFF8A5CFF, neon.c1);
        assertEquals(0xFF18D6C4, neon.c2);
        assertEquals(0xFFFF4FA3, neon.c3);

        WashLogic.Palette aurora = WashLogic.palette("aurora");
        assertEquals(0xFF22D3A0, aurora.c1);
        assertEquals(0xFF2A7BFF, aurora.c2);
        assertEquals(0xFF8A5CFF, aurora.c3);

        WashLogic.Palette dusk = WashLogic.palette("dusk");
        assertEquals(0xFFFF7A45, dusk.c1);
        assertEquals(0xFF7A3CFF, dusk.c2);
        assertEquals(0xFFFF3D71, dusk.c3);
    }

    @Test
    public void nextPaletteNeverRepeatsCurrentTwiceInARow() {
        Random rng = new Random(42);
        String current = "ember";
        for (int i = 0; i < 1000; i++) {
            String next = WashLogic.nextPalette(current, rng);
            assertNotEquals("Should never repeat current palette: " + current, current, next);
            assertTrue(WashLogic.PALETTE_NAMES.contains(next));
            current = next;
        }
    }

    @Test
    public void allEightPalettesAreEventuallyChosen() {
        Random rng = new Random(1337);
        String current = "ember";
        Set<String> chosen = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            current = WashLogic.nextPalette(current, rng);
            chosen.add(current);
        }
        assertEquals(8, chosen.size());
    }

    @Test
    public void nullCurrentFallsBackGracefully() {
        Random rng = new Random(7);
        String next = WashLogic.nextPalette(null, rng);
        assertTrue(WashLogic.PALETTE_NAMES.contains(next));
    }

    @Test
    public void colorBlendingInterpolatesCleanly() {
        int black = 0xFF000000;
        int white = 0xFFFFFFFF;
        assertEquals(black, WashLogic.blendColor(black, white, 0f));
        assertEquals(white, WashLogic.blendColor(black, white, 1f));
        int mid = WashLogic.blendColor(black, white, 0.5f);
        int r = (mid >> 16) & 0xFF;
        assertTrue(r >= 127 && r <= 128);
    }

    @Test
    public void hasPaletteAndDisplayNameHelpers() {
        assertTrue(WashLogic.hasPalette("ember"));
        assertTrue(WashLogic.hasPalette("EMBER"));
        assertFalse(WashLogic.hasPalette("unknown"));
        assertFalse(WashLogic.hasPalette(null));

        assertEquals("Ember", WashLogic.displayName("ember"));
        assertEquals("Neon", WashLogic.displayName("neon"));
        assertEquals("Random", WashLogic.displayName("random"));
        assertEquals("Random", WashLogic.displayName(null));
    }
}
