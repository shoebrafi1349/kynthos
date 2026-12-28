package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class PlaySortTest {
    private static KynthosApi.LibraryEntry game(String uuid, String title) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.apollo_uuid = uuid;
        g.game_key = uuid;
        g.title = title;
        return g;
    }

    private static KynthosApi.PlayedGame played(String uuid, long seconds, String last) {
        KynthosApi.PlayedGame p = new KynthosApi.PlayedGame();
        p.app_uuid = uuid;
        p.total_seconds = seconds;
        p.last_played = last;
        return p;
    }

    private static KynthosApi.History history(KynthosApi.PlayedGame... games) {
        KynthosApi.History h = new KynthosApi.History();
        h.games = Arrays.asList(games);
        return h;
    }

    private static String keys(List<KynthosApi.LibraryEntry> list) {
        StringBuilder s = new StringBuilder();
        for (KynthosApi.LibraryEntry g : list) s.append(g.apollo_uuid);
        return s.toString();
    }

    private final List<KynthosApi.LibraryEntry> games = Arrays.asList(game("c", "Cyber"), game("a", "alpha"), game("b", "Bravo"));

    @Test
    public void recentPutsTheNewestFirstAndNeverPlayedLast() {
        KynthosApi.History h = history(played("b", 10, "2026-11-10 20:00:00"), played("c", 99, "2026-11-01 20:00:00"));
        assertEquals("bca", keys(PlaySort.sorted(games, h, PlaySort.Mode.RECENT)));
    }

    @Test
    public void aToZIgnoresCase() {
        assertEquals("abc", keys(PlaySort.sorted(games, null, PlaySort.Mode.A_TO_Z)));
    }

    @Test
    public void mostPlayedPutsTheLongestFirst() {
        KynthosApi.History h = history(played("a", 5, null), played("b", 500, null));
        assertEquals("bac", keys(PlaySort.sorted(games, h, PlaySort.Mode.MOST_PLAYED)));
    }

    @Test
    public void theInputListIsNotChanged() {
        List<KynthosApi.LibraryEntry> input = new ArrayList<>(games);
        PlaySort.sorted(input, null, PlaySort.Mode.A_TO_Z);
        assertEquals("cab", keys(input));
    }

    @Test
    public void modesCycleAndUnknownNamesAreRecent() {
        assertEquals(PlaySort.Mode.A_TO_Z, PlaySort.Mode.RECENT.next());
        assertEquals(PlaySort.Mode.RECENT, PlaySort.Mode.MOST_PLAYED.next());
        assertEquals(PlaySort.Mode.RECENT, PlaySort.Mode.of("nonsense"));
        assertEquals(PlaySort.Mode.MOST_PLAYED, PlaySort.Mode.of("MOST_PLAYED"));
    }
}
