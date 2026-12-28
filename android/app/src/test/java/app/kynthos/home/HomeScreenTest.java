package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HomeScreenTest {

    // ------------------------------------------------------------ what is streaming now

    private static KynthosApi.LibraryEntry game(String uuid) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.apollo_uuid = uuid;
        g.game_key = "key-" + uuid;
        return g;
    }

    private static KynthosApi.CurrentSession session(String uuid, String name) {
        KynthosApi.CurrentSession s = new KynthosApi.CurrentSession();
        s.app_uuid = uuid;
        s.app_name = name;
        return s;
    }

    @Test
    public void theStreamedGameIsTheLibraryEntryWithTheSameApolloUuid() {
        HomeScreen.Data d = new HomeScreen.Data();
        KynthosApi.LibraryEntry sekiro = game("u1");
        d.continuePlaying.add(game("u0"));
        d.continuePlaying.add(sekiro);
        assertSame(sekiro, HomeScreen.streamed(d, session("u1", "Sekiro")));
    }

    @Test
    public void aStreamedAppThatIsNotALibraryGameBecomesAnAppEntry() {
        HomeScreen.Data d = new HomeScreen.Data();
        d.continuePlaying.add(game("u0"));
        KynthosApi.LibraryEntry desktop = HomeScreen.streamed(d, session("desk", "Desktop"));
        assertEquals("desk", desktop.apollo_uuid);
        assertEquals("Desktop", desktop.title);
        assertNull(desktop.game_key);
    }

    @Test
    public void aSessionWithNoAppGivesNothing() {
        assertNull(HomeScreen.streamed(new HomeScreen.Data(), session(null, null)));
    }
}
