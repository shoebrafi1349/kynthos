package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Edge cases of Widgets' pure logic that WidgetsLogicTest does not reach. */
public class WidgetsEdgeTest {
    private static KynthosApi.LibraryEntry game(String key, String uuid) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = key;
        g.apollo_uuid = uuid;
        return g;
    }

    private static KynthosApi.PlayedGame played(String uuid, long seconds) {
        KynthosApi.PlayedGame p = new KynthosApi.PlayedGame();
        p.app_uuid = uuid;
        p.app_name = "name-" + uuid;
        p.total_seconds = seconds;
        return p;
    }

    private static KynthosApi.History history(KynthosApi.PlayedGame... games) {
        KynthosApi.History h = new KynthosApi.History();
        h.games = new ArrayList<>(Arrays.asList(games));
        return h;
    }

    // ------------------------------------------------------------ size class

    @Test
    public void aWideButShortWidgetIsWideAndATallButNarrowOneIsTall() {
        assertEquals(Widgets.Size.WIDE, Widgets.sizeClass(220, 219));
        assertEquals(Widgets.Size.TALL, Widgets.sizeClass(219, 220));
    }

    @Test
    public void aZeroSizedWidgetIsSmall() {
        assertEquals(Widgets.Size.SMALL, Widgets.sizeClass(0, 0));
    }

    // ------------------------------------------------------------ art shape

    @Test
    public void aSetShapeIdIsMatchedExactly() {
        assertEquals("portrait", Widgets.artShape("Square", null).id);
        assertEquals("square", Widgets.artShape("square", null).id);
    }

    @Test
    public void autoPicksSquareForAnAlmostSquareWidget() {
        assertEquals("square", Widgets.artShape("auto", new float[]{160, 150}).id);
    }

    @Test
    public void autoPicksLandscapeForAVeryWideStrip() {
        assertEquals("landscape", Widgets.artShape("auto", new float[]{400, 100}).id);
    }

    @Test
    public void autoPicksThe2To3PortraitForAVeryTallStrip() {
        assertEquals("portrait", Widgets.artShape("auto", new float[]{80, 400}).id);
    }

    @Test
    public void theThreeFourShapeAsksThePcForTheGalaxyArt() {
        for (Widgets.ArtShape s : Widgets.ART_SHAPES) {
            if (s.id.equals("three_four")) assertEquals("galaxy", s.api);
        }
    }

    @Test
    public void everyShapeAsksForOneOfTheFourApiArts() {
        List<String> apis = Arrays.asList(Widgets.ART_APIS);
        for (Widgets.ArtShape s : Widgets.ART_SHAPES) {
            assertTrue(s.id, apis.contains(s.api));
        }
    }

    // ------------------------------------------------------------ game order

    @Test
    public void gamesWithEqualPlayTimeKeepTheHistoryOrder() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        KynthosApi.LibraryEntry b = game("b", "ub");
        List<KynthosApi.LibraryEntry> out = Widgets.mostPlayed(history(played("ub", 60), played("ua", 60)), Arrays.asList(a, b));
        assertEquals(Arrays.asList(b, a), out);
    }

    @Test
    public void aHistoryWithNoGamesListLeavesTheLibraryAsItIs() {
        KynthosApi.History h = new KynthosApi.History();
        h.games = null;
        KynthosApi.LibraryEntry a = game("a", "ua");
        assertEquals(Collections.singletonList(a), Widgets.mostPlayed(h, Collections.singletonList(a)));
        assertEquals(Collections.singletonList(a), Widgets.recentlyPlayed(h, Collections.singletonList(a)));
    }

    @Test
    public void mostPlayedDoesNotChangeTheHistoryItWasGiven() {
        KynthosApi.History h = history(played("ua", 10), played("ub", 99));
        Widgets.mostPlayed(h, Arrays.asList(game("a", "ua"), game("b", "ub")));
        assertEquals("ua", h.games.get(0).app_uuid);
    }

    @Test
    public void anEmptyLibraryGivesAnEmptyOrder() {
        assertTrue(Widgets.mostPlayed(history(played("ua", 5)), new ArrayList<>()).isEmpty());
        assertTrue(Widgets.recentlyPlayed(history(played("ua", 5)), new ArrayList<>()).isEmpty());
    }

    @Test
    public void aHistoryEntryWithNoUuidMatchesNothing() {
        KynthosApi.LibraryEntry a = game("a", null);
        List<KynthosApi.LibraryEntry> out = Widgets.recentlyPlayed(history(played(null, 5)), Collections.singletonList(a));
        assertEquals(Collections.singletonList(a), out);
    }

    @Test
    public void lastPlayedWithAHistoryEntryHavingNoUuidIsAnAppEntry() {
        KynthosApi.LibraryEntry e = Widgets.lastPlayed(history(played(null, 5)), Collections.singletonList(game("a", "ua")));
        assertNull(e.game_key);
        assertNull(e.apollo_uuid);
    }

    @Test
    public void lastPlayedWithNoLibraryButAHistoryStillGivesTheApp() {
        KynthosApi.LibraryEntry e = Widgets.lastPlayed(history(played("desk", 5)), null);
        assertEquals("desk", e.apollo_uuid);
        assertEquals("name-desk", e.title);
    }

    @Test
    public void lastPlayedIgnoresPlayTimeAndUsesTheFirstHistoryEntry() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        KynthosApi.LibraryEntry b = game("b", "ub");
        assertSame(a, Widgets.lastPlayed(history(played("ua", 1), played("ub", 9999)), Arrays.asList(b, a)));
    }

    // ------------------------------------------------------------ stats line

    @Test
    public void justUnderAnHourReadsInMinutes() {
        assertTrue(Widgets.statsLine(played("u", 3599)).startsWith("59 min played"));
    }

    @Test
    public void exactlyOneHourReadsInHours() {
        assertTrue(Widgets.statsLine(played("u", 3600)).startsWith("1h played"));
    }

    @Test
    public void aGameNeverPlayedLongEnoughReadsZeroMinutes() {
        assertTrue(Widgets.statsLine(played("u", 0)).startsWith("0 min played"));
    }

    @Test
    public void aMissingLastPlayedDateReadsRecently() {
        assertEquals("0 min played · last played recently", Widgets.statsLine(played("u", 5)));
    }

    @Test
    public void aNullDateReadsRecentlyWithoutCrashing() {
        assertEquals("recently", Widgets.when(null));
    }

    @Test
    public void aDateWithFractionalSecondsAndZoneIsStillRead() {
        assertEquals("recently", Widgets.when("x"));
        String far = Widgets.when("2001-02-03T12:00:00.789Z");
        assertEquals("3 Feb", far);
    }

    // ------------------------------------------------------------ the live line

    @Test
    public void aTvDeviceNameInAnyCaseReadsTheTv() {
        KynthosApi.CurrentSession s = new KynthosApi.CurrentSession();
        s.device = "Tv";
        s.connected = true;
        assertEquals("the TV", Widgets.onDevice(s));
        assertEquals("Streaming now · Tv", Widgets.liveLine(s));
    }

    @Test
    public void aBlankDeviceNameIsAnotherDevice() {
        KynthosApi.CurrentSession s = new KynthosApi.CurrentSession();
        s.device = "";
        s.connected = true;
        assertEquals("another device", Widgets.onDevice(s));
    }
}
