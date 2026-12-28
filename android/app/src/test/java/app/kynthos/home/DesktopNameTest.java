package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

/** The PC's is_desktop and display_name: absent from an older PC app, then the name rule and the title stand. */
public class DesktopNameTest {
    private static KynthosApi.LibraryEntry entry(String title, Boolean isDesktop, String displayName) {
        KynthosApi.LibraryEntry e = new KynthosApi.LibraryEntry();
        e.title = title;
        e.is_desktop = isDesktop;
        e.display_name = displayName;
        return e;
    }

    private static KynthosApi.ApolloApp app(String uuid, String name, Boolean isDesktop) {
        KynthosApi.ApolloApp a = new KynthosApi.ApolloApp();
        a.uuid = uuid;
        a.name = name;
        a.is_desktop = isDesktop;
        return a;
    }

    @Test
    public void thePcsWordDecidesWhenItIsThere() {
        assertTrue(KynthosLaunch.isDesktopEntry(entry("My screen", true, null)));
        assertFalse(KynthosLaunch.isDesktopEntry(entry("Desktop", false, null)));
    }

    @Test
    public void withoutItTheNameDecides() {
        assertTrue(KynthosLaunch.isDesktopEntry(entry("Windows Desktop", null, null)));
        assertTrue(KynthosLaunch.isDesktopEntry(entry("Desktop", null, null)));
        assertFalse(KynthosLaunch.isDesktopEntry(entry("Desktop Dungeons", null, null)));
        assertFalse(KynthosLaunch.isDesktopEntry(entry(null, null, "Windows Desktop")));
        assertFalse(KynthosLaunch.isDesktopEntry((KynthosApi.LibraryEntry) null));
    }

    @Test
    public void thePickedNameIsShownTrimmedAndBlankMeansNone() {
        assertEquals("My PC", KynthosLaunch.shownName(entry("Windows Desktop", true, "  My PC ")));
        assertEquals("Windows Desktop", KynthosLaunch.shownName(entry("Windows Desktop", true, "   ")));
        assertEquals("Windows Desktop", KynthosLaunch.shownName(entry("Windows Desktop", null, null)));
        assertEquals("Sekiro", KynthosLaunch.cleanName(entry("Sekiro v1.06", null, "")));
        assertEquals("PC - office", KynthosLaunch.cleanName(entry("Windows Desktop", true, "PC - office")));
    }

    @Test
    public void theTileKeepsTheHostNameAndAsksOnlyANewPcForPictures() {
        KynthosApi.LibraryEntry named = DesktopTile.entry("u2", true, "My PC");
        assertEquals("Windows Desktop", named.title);
        assertTrue(DesktopTile.isTile(named));
        assertEquals("apollo:u2", DesktopTile.artKey(named));
        assertNull(DesktopTile.artKey(DesktopTile.entry("u2")));
        KynthosApi.LibraryEntry game = entry("Sekiro", false, null);
        game.game_key = "sekiro";
        assertEquals("sekiro", DesktopTile.artKey(game));
    }

    @Test
    public void theTileFollowsThePcsWordAndStillSkipsTheBuiltInDesktop() {
        assertEquals("u2", DesktopTile.uuidFrom(Arrays.asList(
                app("u1", "Desktop", true), app("u2", "Windows Desktop", true))));
        assertNull(DesktopTile.uuidFrom(Arrays.asList(
                app("u1", "Desktop", true), app("u3", "Windows Desktop", false), app("u4", "Desktop Dungeons", null))));
    }

    @Test
    public void theDesktopShowsOnceWhenTheLibraryListsItToo() {
        KynthosApi.LibraryEntry tile = DesktopTile.entry("D1", true, "My PC");
        KynthosApi.LibraryEntry same = new KynthosApi.LibraryEntry();
        same.apollo_uuid = "d1";
        KynthosApi.LibraryEntry game = new KynthosApi.LibraryEntry();
        game.apollo_uuid = "G1";
        org.junit.Assert.assertEquals(java.util.Arrays.asList(game, tile),
                DesktopTile.gamesWithTile(java.util.Arrays.asList(same, game), tile));
        org.junit.Assert.assertEquals(java.util.Arrays.asList(same, game),
                DesktopTile.gamesWithTile(java.util.Arrays.asList(same, game), null));
    }
}
