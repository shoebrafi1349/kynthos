package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class DesktopTileTest {
    private static KynthosApi.ApolloApp app(String uuid, String name) {
        KynthosApi.ApolloApp a = new KynthosApi.ApolloApp();
        a.uuid = uuid;
        a.name = name;
        return a;
    }

    @Test
    public void theTileShowsWhenTheHostHasAWindowsDesktopEntry() {
        assertEquals("u2", DesktopTile.uuidFrom(Arrays.asList(app("u1", "Desktop"), app("u2", "Windows Desktop"))));
    }

    @Test
    public void theTileHidesWithoutAWindowsDesktopEntry() {
        assertNull(DesktopTile.uuidFrom(Arrays.asList(app("u1", "Desktop"), app("u3", "Sekiro"))));
        assertNull(DesktopTile.uuidFrom(Collections.<KynthosApi.ApolloApp>emptyList()));
        assertNull(DesktopTile.uuidFrom(null));
        assertNull(DesktopTile.uuidFrom(Arrays.asList(app(null, "Windows Desktop"), app("", "Windows Desktop"))));
        assertNull(DesktopTile.entry(null));
        assertNull(DesktopTile.entry(""));
    }

    @Test
    public void theEntryIsAnAppOfTheHostNotALibraryGame() {
        KynthosApi.LibraryEntry e = DesktopTile.entry("u2");
        assertNotNull(e);
        assertEquals("u2", e.apollo_uuid);
        assertEquals("Windows Desktop", e.title);
        assertTrue(DesktopTile.isTile(e));
        e.game_key = "sekiro";
        assertFalse(DesktopTile.isTile(e));
        assertFalse(DesktopTile.isTile(null));
    }

    @Test
    public void theTileIsLastInTheList() {
        List<String> games = Arrays.asList("Sekiro", "Zelda", "Wukong");
        assertEquals(Arrays.asList("Sekiro", "Zelda", "Wukong", "Desktop"), DesktopTile.withTileLast(games, "Desktop"));
        assertEquals(Arrays.asList("Desktop"), DesktopTile.withTileLast(new ArrayList<String>(), "Desktop"));
    }

    @Test
    public void withoutATileTheListIsUnchanged() {
        List<String> games = Arrays.asList("Sekiro", "Zelda");
        assertEquals(games, DesktopTile.withTileLast(games, null));
    }

    @Test
    public void holdOkOffersASharperPictureAndQuitting() {
        assertEquals(Arrays.asList(DesktopTile.Option.SHARPER, DesktopTile.Option.QUIT), DesktopTile.options());
        assertEquals("Sharper picture", DesktopTile.Option.SHARPER.label);
        assertEquals("Quit the session", DesktopTile.Option.QUIT.label);
    }

    @Test
    public void backTwiceEndsOnlyWhenTheSecondPressIsQuick() {
        BackTwice b = new BackTwice();
        assertFalse(b.press(1000));
        assertTrue(b.press(2500));
        assertFalse(b.press(3000));
        assertFalse(b.press(3000 + BackTwice.WINDOW_MS + 1));
        assertTrue(b.press(3000 + BackTwice.WINDOW_MS + 2));
    }
}
