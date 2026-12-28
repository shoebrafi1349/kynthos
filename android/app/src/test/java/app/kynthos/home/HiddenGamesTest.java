package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class HiddenGamesTest {
    private static KynthosApi.LibraryEntry game(String key) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = key;
        g.title = key;
        return g;
    }

    @Test
    public void hiddenGamesAreLeftOutInOrder() {
        List<KynthosApi.LibraryEntry> all = Arrays.asList(game("a"), game("b"), game("c"));
        List<KynthosApi.LibraryEntry> shown = HiddenGames.without(all, new HashSet<>(Collections.singleton("b")));
        assertEquals(2, shown.size());
        assertEquals("a", shown.get(0).game_key);
        assertEquals("c", shown.get(1).game_key);
    }

    private static KynthosApi.HiddenList pcAnswer(String json) {
        return new com.google.gson.Gson().fromJson(json, KynthosApi.HiddenList.class);
    }

    @Test
    public void thePcAnswerIsParsedToKeyAndTitle() {
        Map<String, String> pc = HiddenGames.fromPc(pcAnswer(
                "{\"games\":[{\"gameKey\":\"k1\",\"title\":\"Sekiro\"},{\"gameKey\":\"k2\",\"title\":\"Hades\"}]}"));
        assertEquals(2, pc.size());
        assertEquals("Sekiro", pc.get("k1"));
        assertEquals("Hades", pc.get("k2"));
        assertEquals(Arrays.asList("k1", "k2"), new java.util.ArrayList<>(pc.keySet()));
    }

    @Test
    public void damagedOrEmptyPcAnswersGiveNothingAndNeverThrow() {
        assertEquals(0, HiddenGames.fromPc(null).size());
        assertEquals(0, HiddenGames.fromPc(pcAnswer("{}")).size());
        assertEquals(0, HiddenGames.fromPc(pcAnswer("{\"games\":[]}")).size());
        Map<String, String> pc = HiddenGames.fromPc(pcAnswer(
                "{\"games\":[{\"title\":\"no key\"},{\"gameKey\":\" \"},{\"gameKey\":\"k\"},{\"gameKey\":\"k\",\"title\":\"again\"}]}"));
        assertEquals(1, pc.size());
        assertEquals("k", pc.get("k")); // no title: the key stands in; the repeat is dropped
    }

    @Test
    public void theMergeListsTvGamesFirstThenPcOnlyGamesAndJoinsDuplicates() {
        Map<String, String> tv = new LinkedHashMap<>();
        tv.put("a", "Alpha");
        tv.put("b", "Beta");
        Map<String, String> pc = new LinkedHashMap<>();
        pc.put("c", "Gamma");
        pc.put("b", "Beta on PC");
        List<HiddenGames.Row> rows = HiddenGames.merge(tv, pc);
        assertEquals(3, rows.size());
        assertEquals("a", rows.get(0).key);
        assertEquals(true, rows.get(0).onTv);
        assertEquals(false, rows.get(0).onPc);
        assertEquals("b", rows.get(1).key);
        assertEquals("Beta", rows.get(1).title); // the TV's title wins
        assertEquals(true, rows.get(1).onTv);
        assertEquals(true, rows.get(1).onPc);
        assertEquals("c", rows.get(2).key);
        assertEquals(false, rows.get(2).onTv);
        assertEquals(true, rows.get(2).onPc);
    }

    @Test
    public void theMergeToleratesAMissingSide() {
        Map<String, String> one = new LinkedHashMap<>();
        one.put("a", "Alpha");
        assertEquals(1, HiddenGames.merge(one, null).size());
        assertEquals(1, HiddenGames.merge(null, one).size());
        assertEquals(0, HiddenGames.merge(null, null).size());
        assertEquals(false, HiddenGames.merge(one, null).get(0).onPc);
    }

    @Test
    public void onlyANotFoundAnswerMeansAnOlderPc() {
        assertEquals(true, HiddenGames.isUnsupported(new KynthosApi.ApiException(404, "HTTP 404")));
        assertEquals(false, HiddenGames.isUnsupported(new KynthosApi.ApiException(500, "HTTP 500")));
        assertEquals(false, HiddenGames.isUnsupported(new java.io.IOException("timeout")));
        assertEquals(false, HiddenGames.isUnsupported(null));
    }

    @Test
    public void nothingHiddenKeepsEveryGame() {
        List<KynthosApi.LibraryEntry> all = Arrays.asList(game("a"), game("b"));
        assertEquals(2, HiddenGames.without(all, null).size());
        assertEquals(2, HiddenGames.without(all, new HashSet<>()).size());
        assertEquals(0, HiddenGames.without(null, new HashSet<>()).size());
    }

    @Test
    public void settingsRowCountsWhatIsHidden() {
        assertEquals("none hidden", HiddenGames.countLine(0));
        assertEquals("1 hidden", HiddenGames.countLine(1));
        assertEquals("4 hidden", HiddenGames.countLine(4));
    }
}
