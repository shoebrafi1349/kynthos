package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Pure chip filtering and selection lifecycle logic for CollectionChips. */
public class CollectionChipsTest {
    private static KynthosApi.LibraryCollection coll(String id, String name, String color, boolean showOnPhone) {
        KynthosApi.LibraryCollection c = new KynthosApi.LibraryCollection();
        c.id = id;
        c.name = name;
        c.color = color;
        c.show_on_phone = showOnPhone;
        c.count = 0;
        return c;
    }

    private static KynthosApi.LibraryEntry game(String key, String... collections) {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = key;
        g.title = key;
        g.collections = collections == null ? null : Arrays.asList(collections);
        return g;
    }

    @Test
    public void visibleCollectionsRequiresShowOnPhoneAndAtLeastOneGame() {
        List<KynthosApi.LibraryCollection> all = Arrays.asList(
                coll("coop", "Co-op", "#7dd3fc", true),
                coll("hidden", "Hidden", "#fbbf24", false),
                coll("empty", "Empty", "#4cd6a0", true)
        );
        List<KynthosApi.LibraryEntry> games = Arrays.asList(
                game("g1", "coop", "hidden"),
                game("g2", "coop"),
                game("g3")
        );

        List<CollectionChips.Chip> visible = CollectionChips.visibleCollections(all, games);
        assertEquals(1, visible.size());
        assertEquals("coop", visible.get(0).id);
        assertEquals("Co-op", visible.get(0).name);
        assertEquals("#7dd3fc", visible.get(0).color);
        assertEquals(2, visible.get(0).count);
    }

    @Test
    public void filterGamesPreservesOrderAndHandlesNullAll() {
        KynthosApi.LibraryEntry g1 = game("g1", "coop");
        KynthosApi.LibraryEntry g2 = game("g2", "backlog");
        KynthosApi.LibraryEntry g3 = game("g3", "coop", "backlog");
        KynthosApi.LibraryEntry g4 = game("g4");
        g4.collections = null;
        List<KynthosApi.LibraryEntry> sorted = Arrays.asList(g2, g3, g1, g4);

        assertEquals(sorted, CollectionChips.filterGames(sorted, null));
        assertEquals(Arrays.asList(g3, g1), CollectionChips.filterGames(sorted, "coop"));
        assertEquals(Arrays.asList(g2, g3), CollectionChips.filterGames(sorted, "backlog"));
        assertEquals(Collections.emptyList(), CollectionChips.filterGames(sorted, "missing"));
    }

    @Test
    public void selectionIsKeptWhileVisibleAndResetsWhenCollectionDisappears() {
        List<CollectionChips.Chip> visible = Arrays.asList(
                new CollectionChips.Chip("coop", "Co-op", "#7dd3fc", 2),
                new CollectionChips.Chip("backlog", "Backlog", "#fbbf24", 1)
        );
        assertNull(CollectionChips.resolveSelection(null, visible));
        assertEquals("coop", CollectionChips.resolveSelection("coop", visible));
        assertNull(CollectionChips.resolveSelection("deleted", visible));
        assertNull(CollectionChips.resolveSelection("coop", Collections.emptyList()));
    }

    @Test
    public void parsesValidHexColorsAndFallsBackSafely() {
        int fallback = 0xFFFF2D55;
        assertEquals(0xFF7DD3FC, CollectionChips.parseColor("#7dd3fc", fallback));
        assertEquals(0x80112233, CollectionChips.parseColor("#80112233", fallback));
        assertEquals(fallback, CollectionChips.parseColor("not-a-color", fallback));
        assertEquals(fallback, CollectionChips.parseColor(null, fallback));
    }
}
