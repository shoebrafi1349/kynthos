package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import org.junit.Test;

/** The pure parts of Widgets: size class, art shapes, game ordering, stats and live lines. */
public class WidgetsLogicTest {
    private static KynthosApi.LibraryEntry game(String key, String uuid) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = key;
        g.apollo_uuid = uuid;
        g.title = key;
        return g;
    }

    private static KynthosApi.PlayedGame played(String uuid, long seconds, String last) {
        KynthosApi.PlayedGame p = new KynthosApi.PlayedGame();
        p.app_uuid = uuid;
        p.app_name = uuid;
        p.total_seconds = seconds;
        p.last_played = last;
        return p;
    }

    private static KynthosApi.History history(KynthosApi.PlayedGame... games) {
        KynthosApi.History h = new KynthosApi.History();
        h.games = new ArrayList<>(Arrays.asList(games));
        return h;
    }

    private static String utc(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms)) + "Z";
    }

    // ------------------------------------------------------------ size class

    @Test
    public void aWidgetSideOfTwoCellsOrMoreIsWideOrTall() {
        assertEquals(Widgets.Size.SMALL, Widgets.sizeClass(110, 110));
        assertEquals(Widgets.Size.WIDE, Widgets.sizeClass(250, 110));
        assertEquals(Widgets.Size.TALL, Widgets.sizeClass(110, 250));
        assertEquals(Widgets.Size.LARGE, Widgets.sizeClass(250, 250));
    }

    @Test
    public void theTwoCellLineIsTwoTwentyDp() {
        assertEquals(Widgets.Size.SMALL, Widgets.sizeClass(219, 219));
        assertEquals(Widgets.Size.LARGE, Widgets.sizeClass(220, 220));
    }

    // ------------------------------------------------------------ art shapes

    @Test
    public void aSetShapeIsUsedWhateverTheWidgetSize() {
        assertEquals("square", Widgets.artShape("square", new float[]{400, 100}).id);
        assertEquals("landscape", Widgets.artShape("landscape", null).id);
    }

    @Test
    public void autoPicksTheShapeWhoseRatioIsClosestToTheWidget() {
        assertEquals("square", Widgets.artShape("auto", new float[]{150, 150}).id);
        assertEquals("landscape", Widgets.artShape("auto", new float[]{300, 140}).id);
        assertEquals("portrait", Widgets.artShape("auto", new float[]{120, 180}).id); // 2:3
        assertEquals("three_four", Widgets.artShape("auto", new float[]{150, 200}).id);
        assertEquals("galaxy", Widgets.artShape("auto", new float[]{110, 155}).id); // 22:31
    }

    @Test
    public void autoWithAnUnknownSizeIsTwoByThree() {
        assertEquals("portrait", Widgets.artShape("auto", null).id);
        assertEquals("portrait", Widgets.artShape("", null).id);
        assertEquals("portrait", Widgets.artShape("nonsense", null).id);
    }

    @Test
    public void everyShapeAsksTheSameWidthWithTheLongEdgeAtFourHundred() {
        for (Widgets.ArtShape s : Widgets.ART_SHAPES) {
            int w = s.requestWidth();
            int h = Math.round(w / s.ratio());
            assertTrue(s.id + " long edge", Math.max(w, h) >= 399 && Math.max(w, h) <= 401);
        }
        assertEquals(400, Widgets.ART_SHAPES[0].requestWidth()); // square
        assertEquals(400, Widgets.ART_SHAPES[4].requestWidth()); // landscape
        assertEquals(267, Widgets.ART_SHAPES[2].requestWidth()); // 2:3 portrait
    }

    // ------------------------------------------------------------ games

    @Test
    public void mostPlayedOrdersByPlayTimeThenTheRest() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        KynthosApi.LibraryEntry b = game("b", "ub");
        KynthosApi.LibraryEntry c = game("c", "uc");
        KynthosApi.LibraryEntry d = game("d", "ud");
        List<KynthosApi.LibraryEntry> out = Widgets.mostPlayed(
                history(played("ua", 100, null), played("uc", 900, null), played("ub", 500, null)),
                Arrays.asList(a, b, c, d));
        assertEquals(Arrays.asList(c, b, a, d), out);
    }

    @Test
    public void recentlyPlayedKeepsTheHistoryOrderAndIgnoresAppsNotInTheLibrary() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        KynthosApi.LibraryEntry b = game("b", "ub");
        KynthosApi.LibraryEntry c = game("c", "uc");
        List<KynthosApi.LibraryEntry> out = Widgets.recentlyPlayed(
                history(played("uc", 1, null), played("desktop", 1, null), played("ua", 1, null)),
                Arrays.asList(a, b, c));
        assertEquals(Arrays.asList(c, a, b), out);
    }

    @Test
    public void noHistoryLeavesTheLibraryOrderAlone() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        KynthosApi.LibraryEntry b = game("b", "ub");
        assertEquals(Arrays.asList(a, b), Widgets.recentlyPlayed(null, Arrays.asList(a, b)));
        assertEquals(Arrays.asList(a, b), Widgets.mostPlayed(new KynthosApi.History(), Arrays.asList(a, b)));
    }

    @Test
    public void aGameListedTwiceInTheHistoryAppearsOnce() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        List<KynthosApi.LibraryEntry> out = Widgets.recentlyPlayed(
                history(played("ua", 1, null), played("ua", 2, null)), Arrays.asList(a));
        assertEquals(1, out.size());
    }

    @Test
    public void lastPlayedIsTheFirstHistoryEntryAsALibraryGameOrAnApp() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        assertSame(a, Widgets.lastPlayed(history(played("ua", 1, null)), Arrays.asList(a)));

        KynthosApi.LibraryEntry desktop = Widgets.lastPlayed(history(played("desk", 1, null)), Arrays.asList(a));
        assertEquals("desk", desktop.apollo_uuid);
        assertEquals("landscape", desktop.orientation);
        assertNull(desktop.game_key);
    }

    @Test
    public void withNoHistoryTheLastPlayedIsTheFirstLibraryGameOrNothing() {
        KynthosApi.LibraryEntry a = game("a", "ua");
        assertSame(a, Widgets.lastPlayed(null, Arrays.asList(a, game("b", "ub"))));
        assertSame(a, Widgets.lastPlayed(new KynthosApi.History(), Arrays.asList(a)));
        assertNull(Widgets.lastPlayed(null, Collections.emptyList()));
        assertNull(Widgets.lastPlayed(null, null));
    }

    @Test
    public void anAppEntryCarriesItsNameAndUuid() {
        KynthosApi.LibraryEntry e = Widgets.appEntry("u1", "Desktop");
        assertEquals("u1", e.apollo_uuid);
        assertEquals("Desktop", e.title);
    }

    // ------------------------------------------------------------ stats

    @Test
    public void statsFindTheGameByItsApolloUuid() {
        KynthosApi.PlayedGame p = played("ua", 60, null);
        assertSame(p, Widgets.stats(history(played("ux", 1, null), p), game("a", "ua")));
        assertNull(Widgets.stats(history(p), game("b", "ub")));
        assertNull(Widgets.stats(null, game("a", "ua")));
        assertNull(Widgets.stats(history(p), null));
    }

    @Test
    public void theStatsLineReadsHoursOrMinutesAndWhenLastPlayed() {
        long now = System.currentTimeMillis();
        assertEquals("Not played yet", Widgets.statsLine(null));
        assertEquals("31h played · last played today", Widgets.statsLine(played("u", 31 * 3600 + 120, utc(now))));
        assertEquals("45 min played · last played today", Widgets.statsLine(played("u", 45 * 60, utc(now))));
        assertEquals("0 min played · last played recently", Widgets.statsLine(played("u", 10, "not a date")));
    }

    @Test
    public void whenSaysTodayYesterdayAWeekdayOrTheDate() {
        long now = System.currentTimeMillis();
        long day = 24 * 3600 * 1000L;
        assertEquals("today", Widgets.when(utc(now)));
        assertEquals("yesterday", Widgets.when(utc(now - day)));
        String weekday = Widgets.when(utc(now - 3 * day));
        assertTrue(weekday, Arrays.asList("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday").contains(weekday));
        String date = Widgets.when(utc(now - 20 * day));
        assertTrue(date, date.matches("\\d{1,2} [A-Z][a-z]{2}"));
        assertEquals("recently", Widgets.when("garbage"));
        assertEquals("recently", Widgets.when(""));
    }

    // ------------------------------------------------------------ the live session

    private static KynthosApi.CurrentSession session(String device, Boolean connected) {
        KynthosApi.CurrentSession s = new KynthosApi.CurrentSession();
        s.device = device;
        s.connected = connected;
        return s;
    }

    @Test
    public void aSessionIsConnectedUnlessThePcSaysNo() {
        assertTrue(Widgets.connected(session("TV", null))); // an older PC does not say
        assertTrue(Widgets.connected(session("TV", true)));
        assertFalse(Widgets.connected(session("TV", false)));
    }

    @Test
    public void theLiveLineNamesTheDeviceOrSaysTheGameRunsOnThePc() {
        assertEquals("Streaming now · Phone", Widgets.liveLine(session("Phone", true)));
        assertEquals("Streaming now · another device", Widgets.liveLine(session(null, null)));
        assertEquals("Streaming now · another device", Widgets.liveLine(session("", true)));
        assertEquals("Running on the PC", Widgets.liveLine(session("TV", false)));
    }

    @Test
    public void onDeviceSaysTheTvAsTheTv() {
        assertEquals("the TV", Widgets.onDevice(session("TV", true)));
        assertEquals("the TV", Widgets.onDevice(session("tv", true)));
        assertEquals("Phone", Widgets.onDevice(session("Phone", true)));
        assertEquals("another device", Widgets.onDevice(session(null, true)));
    }
}
