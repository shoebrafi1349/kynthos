package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Game widget pick logic and automatic-game settings helpers. */
public class GameWidgetTest {
    private static KynthosApi.LibraryEntry game(String key, String uuid, String title) {
        KynthosApi.LibraryEntry e = new KynthosApi.LibraryEntry();
        e.game_key = key;
        e.apollo_uuid = uuid;
        e.title = title;
        return e;
    }

    private static KynthosApi.PlayedGame played(String uuid, long seconds) {
        KynthosApi.PlayedGame p = new KynthosApi.PlayedGame();
        p.app_uuid = uuid;
        p.total_seconds = seconds;
        return p;
    }

    private static KynthosApi.History history(KynthosApi.PlayedGame... items) {
        KynthosApi.History h = new KynthosApi.History();
        h.games = Arrays.asList(items);
        return h;
    }

    @Test
    public void defaultSettingsUseMostPlayed() {
        Widgets.Settings s = new Widgets.Settings();
        assertEquals("", s.game);
        assertTrue(s.isMostPlayed());
        assertFalse(s.isRecentGame());
        assertTrue(s.isAutomaticGame());
    }

    @Test
    public void recentSentinelHelpersAndCollisionResistance() {
        Widgets.Settings recent = new Widgets.Settings();
        recent.game = Widgets.GAME_RECENT;
        assertFalse(recent.isMostPlayed());
        assertTrue(recent.isRecentGame());
        assertTrue(recent.isAutomaticGame());

        Widgets.Settings namedRecent = new Widgets.Settings();
        namedRecent.game = "recent";
        assertNotEquals(Widgets.GAME_RECENT, namedRecent.game);
        assertFalse(namedRecent.isMostPlayed());
        assertFalse(namedRecent.isRecentGame());
        assertFalse(namedRecent.isAutomaticGame());

        Widgets.Settings nullGame = new Widgets.Settings();
        nullGame.game = null;
        assertTrue(nullGame.isMostPlayed());
        assertFalse(nullGame.isRecentGame());
        assertTrue(nullGame.isAutomaticGame());
    }

    @Test
    public void mostPlayedPicksHighestPlaytimeAndRecentlyPlayedPicksFirstHistoryEntry() {
        KynthosApi.LibraryEntry first = game("first", "uuid-1", "First");
        KynthosApi.LibraryEntry most = game("most", "uuid-2", "Most Played");
        KynthosApi.LibraryEntry recent = game("recent", "uuid-3", "Recently Played");
        List<KynthosApi.LibraryEntry> library = Arrays.asList(first, most, recent);
        // History is ordered most recently played first.
        KynthosApi.History h = history(played("uuid-3", 600), played("uuid-2", 36000), played("uuid-1", 1200));

        Widgets.Settings mostSettings = new Widgets.Settings();
        assertSame(most, GameWidget.pick(mostSettings, library, h));

        Widgets.Settings recentSettings = new Widgets.Settings();
        recentSettings.game = Widgets.GAME_RECENT;
        assertSame(recent, GameWidget.pick(recentSettings, library, h));
    }

    @Test
    public void recentlyPlayedSkipsHistoryEntriesNotInLibrary() {
        KynthosApi.LibraryEntry alpha = game("alpha", "uuid-a", "Alpha");
        KynthosApi.LibraryEntry beta = game("beta", "uuid-b", "Beta");
        List<KynthosApi.LibraryEntry> library = Arrays.asList(alpha, beta);
        KynthosApi.History h = history(played("desktop-uuid", 9000), played("uuid-b", 300));

        Widgets.Settings s = new Widgets.Settings();
        s.game = Widgets.GAME_RECENT;
        assertSame(beta, GameWidget.pick(s, library, h));
    }

    @Test
    public void missingOrEmptyHistoryFallsBackToFirstLibraryGameForBothAutomaticModes() {
        KynthosApi.LibraryEntry first = game("first", "uuid-1", "First");
        KynthosApi.LibraryEntry second = game("second", "uuid-2", "Second");
        List<KynthosApi.LibraryEntry> library = Arrays.asList(first, second);
        KynthosApi.History emptyHistory = history();

        Widgets.Settings most = new Widgets.Settings();
        assertSame(first, GameWidget.pick(most, library, null));
        assertSame(first, GameWidget.pick(most, library, emptyHistory));

        Widgets.Settings recent = new Widgets.Settings();
        recent.game = Widgets.GAME_RECENT;
        assertSame(first, GameWidget.pick(recent, library, null));
        assertSame(first, GameWidget.pick(recent, library, emptyHistory));
    }

    @Test
    public void nonMatchingHistoryFallsBackToFirstLibraryGame() {
        KynthosApi.LibraryEntry first = game("first", "uuid-1", "First");
        KynthosApi.LibraryEntry second = game("second", "uuid-2", "Second");
        List<KynthosApi.LibraryEntry> library = Arrays.asList(first, second);
        KynthosApi.History h = history(played("other-app", 500));

        Widgets.Settings recent = new Widgets.Settings();
        recent.game = Widgets.GAME_RECENT;
        assertSame(first, GameWidget.pick(recent, library, h));
    }

    @Test
    public void pinnedGameMatchesByKeyAndLiteralRecentKeyDoesNotTriggerRecentMode() {
        KynthosApi.LibraryEntry first = game("first", "uuid-1", "First");
        KynthosApi.LibraryEntry literalRecent = game("recent", "uuid-2", "Literal Recent");
        List<KynthosApi.LibraryEntry> library = Arrays.asList(first, literalRecent);
        KynthosApi.History h = history(played("uuid-1", 100));

        Widgets.Settings s = new Widgets.Settings();
        s.game = "recent";
        assertSame(literalRecent, GameWidget.pick(s, library, h));

        s.game = "removed";
        assertNull(GameWidget.pick(s, library, h));
    }

    @Test
    public void emptyOrNullLibraryReturnsNull() {
        Widgets.Settings s = new Widgets.Settings();
        s.game = Widgets.GAME_RECENT;
        assertNull(GameWidget.pick(s, Collections.emptyList(), history(played("uuid-1", 100))));
        assertNull(GameWidget.pick(s, null, null));
    }
}
