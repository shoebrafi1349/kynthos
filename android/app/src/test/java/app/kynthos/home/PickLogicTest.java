package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.TimeZone;

public class PickLogicTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long DAY = 86_400_000L;

    private static KynthosApi.LibraryEntry game(String id) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = id;
        g.apollo_uuid = id;
        g.title = id;
        g.exe_exists = true;
        return g;
    }

    private static KynthosApi.PlayedGame played(String id, int plays, int avgMinutes, int daysAgo) {
        KynthosApi.PlayedGame p = new KynthosApi.PlayedGame();
        p.app_uuid = id;
        p.plays = plays;
        p.total_seconds = plays * avgMinutes * 60L;
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        p.last_played = f.format(new Date(NOW - daysAgo * DAY));
        return p;
    }

    private static KynthosApi.History history(KynthosApi.PlayedGame... games) {
        KynthosApi.History h = new KynthosApi.History();
        h.games = Arrays.asList(games);
        return h;
    }

    private static PickLogic.Round round(List<KynthosApi.LibraryEntry> games, KynthosApi.History h, PickLogic.Time time) {
        return new PickLogic.Round(games, h, null, null, time, false, NOW, new Random(1));
    }

    @Test
    public void onlyInstalledVisibleGamesAreOffered() {
        KynthosApi.LibraryEntry gone = game("gone");
        gone.exe_exists = false;
        KynthosApi.LibraryEntry unlinked = game("unlinked");
        unlinked.apollo_uuid = "";
        KynthosApi.LibraryEntry desk = game("desk");
        desk.is_desktop = true;
        List<KynthosApi.LibraryEntry> out = PickLogic.playable(
                Arrays.asList(game("a"), gone, unlinked, desk, game("hid")), Collections.singleton("hid"));
        assertEquals(1, out.size());
        assertEquals("a", out.get(0).game_key);
        assertTrue(PickLogic.playable(null, null).isEmpty());
    }

    @Test
    public void noRepeatUntilEveryGameWasShown() {
        List<KynthosApi.LibraryEntry> games = Arrays.asList(game("a"), game("b"), game("c"), game("d"));
        PickLogic.Round r = round(games, null, PickLogic.Time.HOUR);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 4; i++) assertTrue(seen.add(r.next().game.game_key));
        assertNull(r.next());
    }

    @Test
    public void emptyAndOneGame() {
        assertNull(round(new ArrayList<>(), null, PickLogic.Time.HOUR).next());
        PickLogic.Round one = round(Arrays.asList(game("a")), null, PickLogic.Time.HOUR);
        assertNotNull(one.next());
        assertNull(one.next());
    }

    @Test
    public void thirdSkipOffersTheList() {
        PickLogic.Round r = round(Arrays.asList(game("a")), null, PickLogic.Time.HOUR);
        assertEquals(false, r.skip());
        assertEquals(false, r.skip());
        assertEquals(true, r.skip());
    }

    @Test
    public void shortTimePicksTheShortGameAndSaysSoTruthfully() {
        PickLogic.Pick p = round(Arrays.asList(game("long"), game("short")),
                history(played("long", 4, 120, 6), played("short", 4, 30, 6)), PickLogic.Time.HALF_HOUR).next();
        assertEquals("short", p.game.game_key);
        assertEquals("You stopped 6 days ago. Your sessions usually last about 30 minutes.", p.reason);
        assertEquals("2 h played · 6 days ago", p.meta);
    }

    @Test
    public void tooLittleHistorySaysNoSessionLength() {
        PickLogic.Pick p = round(Arrays.asList(game("a")), history(played("a", 2, 60, 1)), PickLogic.Time.HOUR).next();
        assertEquals("You stopped yesterday.", p.reason);
    }

    @Test
    public void unknownHistoryClaimsNothing() {
        assertEquals("Ready to play on your PC.",
                round(Arrays.asList(game("a")), null, PickLogic.Time.HOUR).next().reason);
        assertEquals("You have not played this one on Kynthos yet.",
                round(Arrays.asList(game("a")), history(), PickLogic.Time.HOUR).next().reason);
    }

    @Test
    public void togetherUsesTheCoopCollectionOrSaysItDoesNotKnow() {
        KynthosApi.LibraryCollection c = new KynthosApi.LibraryCollection();
        c.id = "c1";
        c.name = "Co-op";
        KynthosApi.LibraryEntry two = game("two");
        two.collections = Arrays.asList("c1");
        PickLogic.Round r = new PickLogic.Round(Arrays.asList(game("a"), two), history(), Arrays.asList(c), null,
                PickLogic.Time.HOUR, true, NOW, new Random(1));
        assertEquals(1, r.size());
        assertTrue(r.next().reason.startsWith("In your Co-op collection."));
        PickLogic.Round none = new PickLogic.Round(Arrays.asList(game("a")), history(), null, null,
                PickLogic.Time.HOUR, true, NOW, new Random(1));
        assertTrue(none.togetherUnknown);
        assertNotNull(none.next());
    }

    @Test
    public void theRunningGameIsSkippedUnlessItIsTheOnlyOne() {
        PickLogic.Round r = new PickLogic.Round(Arrays.asList(game("a"), game("b")), null, null, "a",
                PickLogic.Time.HOUR, false, NOW, new Random(1));
        assertEquals("b", r.next().game.game_key);
        assertNull(r.next());
        PickLogic.Round only = new PickLogic.Round(Arrays.asList(game("a")), null, null, "a",
                PickLogic.Time.HOUR, false, NOW, new Random(1));
        assertEquals("It is still running on your PC.", only.next().reason);
    }

    @Test
    public void words() {
        assertEquals("about an hour", PickLogic.lengthWords(65));
        assertEquals("about 3 hours", PickLogic.lengthWords(170));
        assertEquals("last week", PickLogic.agoWords(9));
        assertEquals("3 weeks ago", PickLogic.agoWords(24));
    }
}
