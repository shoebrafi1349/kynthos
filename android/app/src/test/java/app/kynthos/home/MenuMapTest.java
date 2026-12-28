package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/** Round 49, The rule of 2026-11-08: no setting is removed from the phone; every entry stays reachable. */
public class MenuMapTest {
    /** The 18 entries the 3 dot menu had before round 49, by their old labels. */
    private static final List<String> OLD_MENU = Arrays.asList(
            "Live and sensors", "Stream health", "Display and sound", "Storage", "Files", "Power",
            "Streaming and pairing", "TV remote", "Type on TV", "Wallpaper", "PCs and pairing",
            "Stream settings", "Stream quality", "Settings", "Draw on TV",
            "Updates");

    @Test
    public void everyOldMenuEntryStillHasAWayToReachIt() {
        for (String label : OLD_MENU) {
            MenuMap.Entry found = null;
            for (MenuMap.Entry e : MenuMap.Entry.values()) {
                if (MenuMap.label(e).equals(label)) found = e;
            }
            assertTrue("no entry for the old row: " + label, found != null);
            assertFalse("not reachable any more: " + label, MenuMap.placesOf(found).isEmpty());
        }
        assertEquals(16, OLD_MENU.size());
    }

    @Test
    public void everyEntryOfTheMenuIsReachable() {
        for (MenuMap.Entry e : MenuMap.Entry.values()) {
            assertFalse("unreachable: " + e, MenuMap.placesOf(e).isEmpty());
        }
    }

    @Test
    public void settingsHoldsTheRowsTheMenuRowsMovedTo() {
        assertTrue(MenuMap.placesOf(MenuMap.Entry.SETTINGS).contains(MenuMap.Place.GEAR));
        assertTrue(MenuMap.settingsRows().contains(MenuMap.Entry.CONTROLLERS));
        assertTrue(MenuMap.settingsRows().contains(MenuMap.Entry.HIDDEN_GAMES));
        assertTrue(MenuMap.placesOf(MenuMap.Entry.STREAM_SETTINGS).contains(MenuMap.Place.QUALITY_PAGE));
    }

    @Test
    public void theLaptopOnlyEntriesDimWhenThePcIsOff() {
        assertTrue(MenuMap.needsPc(MenuMap.Entry.POWER));
        assertTrue(MenuMap.needsPc(MenuMap.Entry.DESKTOP));
        assertFalse(MenuMap.needsPc(MenuMap.Entry.TV_REMOTE));
        assertFalse(MenuMap.needsPc(MenuMap.Entry.PCS));
        assertFalse(MenuMap.needsPc(MenuMap.Entry.STREAM_SETTINGS));
    }

    @Test
    public void theTvAndPcTabsOfRound56HoldTheirRows() {
        assertTrue(MenuMap.tvTab().contains(MenuMap.Entry.TV_REMOTE));
        assertTrue(MenuMap.tvTab().contains(MenuMap.Entry.SKETCHES));
        assertTrue(MenuMap.pcTab().contains(MenuMap.Entry.POWER));
        assertTrue(MenuMap.pcTab().contains(MenuMap.Entry.UPDATES));
        assertTrue(MenuMap.placesOf(MenuMap.Entry.WALLPAPER).contains(MenuMap.Place.TV_TAB));
    }
}
