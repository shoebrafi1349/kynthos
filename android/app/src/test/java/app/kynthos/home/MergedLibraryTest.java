package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The merged "All PCs" library. */
public class MergedLibraryTest {
    private static KynthosApi.LibraryEntry game(String key, String title) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = key;
        g.title = title;
        return g;
    }

    private static List<MergedLibrary.PcGames> two() {
        List<KynthosApi.LibraryEntry> pc = Arrays.asList(game("crimson", "Crimson Desert"), game("elden", "Elden Ring"));
        List<KynthosApi.LibraryEntry> lap = Arrays.asList(game("crimson-l", "crimson  desert"), game("itt", "It Takes Two"));
        return Arrays.asList(new MergedLibrary.PcGames("pc", pc), new MergedLibrary.PcGames("lap", lap));
    }

    private static final Map<String, String> NAMES = new HashMap<String, String>() {{
        put("pc", "MY-PC");
        put("lap", "MY-LAPTOP");
    }};

    @Test
    public void aGameOnBothPcsIsOneEntryWithBothKeys() {
        List<KynthosApi.LibraryEntry> all = MergedLibrary.merge(two());
        assertEquals(3, all.size());
        KynthosApi.LibraryEntry crimson = all.get(0);
        assertEquals(Arrays.asList("pc", "lap"), crimson.pc_ids);
        assertEquals("crimson", MergedLibrary.keyFor(crimson, "pc"));
        assertEquals("crimson-l", MergedLibrary.keyFor(crimson, "lap"));
        assertEquals("Both PCs", MergedLibrary.badge(crimson, NAMES));
    }

    @Test
    public void aGameOnOnePcIsBadgedWithThatPcsName() {
        List<KynthosApi.LibraryEntry> all = MergedLibrary.merge(two());
        assertEquals("MY-PC", MergedLibrary.badge(all.get(1), NAMES));
        assertEquals("MY-LAPTOP", MergedLibrary.badge(all.get(2), NAMES));
    }

    @Test
    public void tappingAGameOpensOnTheInUsePcWhenItHasTheGameElseTheFirstThatDoes() {
        List<KynthosApi.LibraryEntry> all = MergedLibrary.merge(two());
        assertEquals("lap", MergedLibrary.pcToOpen(all.get(0), "lap"));
        assertEquals("pc", MergedLibrary.pcToOpen(all.get(1), "lap"));
        assertEquals("lap", MergedLibrary.pcToOpen(all.get(2), "pc"));
    }

    @Test
    public void aPlainEntryHasNoBadgeAndAnEmptyListMergesToNothing() {
        assertNull(MergedLibrary.badge(game("a", "A"), NAMES));
        assertEquals(0, MergedLibrary.merge(new ArrayList<MergedLibrary.PcGames>()).size());
    }
}
