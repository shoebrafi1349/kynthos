package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The pure parts of the launcher's rows: size scale, who may be deleted, and ensureFavorites edge cases. */
public class LauncherRowTest {
    private static LauncherStore.Row row(String id, String kind) {
        return new LauncherStore.Row(id, id, kind, true);
    }

    private static List<String> ids(List<LauncherStore.Row> rows) {
        List<String> out = new ArrayList<>();
        for (LauncherStore.Row r : rows) out.add(r.id);
        return out;
    }

    @Test
    public void theThreeSizesScaleSmallerNormalAndLarger() {
        LauncherStore.Row r = row("video", "apps");
        r.size = "S";
        assertEquals(0.8f, r.scale(), 1e-6);
        r.size = "M";
        assertEquals(1f, r.scale(), 1e-6);
        r.size = "L";
        assertEquals(1.25f, r.scale(), 1e-6);
    }

    @Test
    public void aNewRowIsMediumBannerWithItsTitleShown() {
        LauncherStore.Row r = row("video", "apps");
        assertEquals("M", r.size);
        assertEquals("banner", r.cards);
        assertTrue(r.showTitle);
        assertEquals(1f, r.scale(), 1e-6);
    }

    @Test
    public void anUnknownSizeScalesAsMedium() {
        LauncherStore.Row r = row("video", "apps");
        r.size = "XL";
        assertEquals(1f, r.scale(), 1e-6);
        r.size = null;
        assertEquals(1f, r.scale(), 1e-6);
    }

    @Test
    public void onlyRowsWithTheRowPrefixAreUserMade() {
        assertTrue(row("row-1730000000000", "apps").userMade());
        assertFalse(row("video", "apps").userMade());
        assertFalse(row("favorites", "apps").userMade());
        assertFalse(row("myrow-1", "apps").userMade());
    }

    @Test
    public void everySizeHasALetterAndEveryCardKindAName() {
        assertEquals(LauncherStore.Row.SIZES.length, 3);
        assertEquals(LauncherStore.Row.CARDS.length, LauncherStore.Row.CARD_NAMES.length);
    }

    @Test
    public void favoritesGoesFirstWhenThereIsNoHeroRow() {
        List<LauncherStore.Row> rows = new ArrayList<>(Arrays.asList(row("video", "apps"), row("tv", "apps")));
        LauncherStore.ensureFavorites(rows, new LinkedHashMap<>());
        assertEquals(Arrays.asList("favorites", "video", "tv"), ids(rows));
    }

    @Test
    public void favoritesIsAddedToAnEmptyRowList() {
        List<LauncherStore.Row> rows = new ArrayList<>();
        Map<String, List<String>> placed = new LinkedHashMap<>();
        LauncherStore.ensureFavorites(rows, placed);
        assertEquals(Arrays.asList("favorites"), ids(rows));
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE), placed.get("favorites"));
    }

    @Test
    public void theKynthosTileIsNotAddedTwiceAndKeepsItsPlace() {
        List<LauncherStore.Row> rows = new ArrayList<>(Arrays.asList(row("hero", "hero"), row("favorites", "apps")));
        Map<String, List<String>> placed = new LinkedHashMap<>();
        placed.put("favorites", new ArrayList<>(Arrays.asList("x", LauncherStore.KYNTHOS_TILE)));
        LauncherStore.ensureFavorites(rows, placed);
        assertEquals(Arrays.asList("x", LauncherStore.KYNTHOS_TILE), placed.get("favorites"));
    }

    @Test
    public void aFavoritesRowWithNoPlacedListGetsOneWithTheTile() {
        List<LauncherStore.Row> rows = new ArrayList<>(Arrays.asList(row("hero", "hero"), row("favorites", "apps")));
        Map<String, List<String>> placed = new LinkedHashMap<>();
        LauncherStore.ensureFavorites(rows, placed);
        assertEquals(2, rows.size());
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE), placed.get("favorites"));
    }

    @Test
    public void aHiddenFavoritesRowStaysHidden() {
        LauncherStore.Row fav = row("favorites", "apps");
        fav.visible = false;
        List<LauncherStore.Row> rows = new ArrayList<>(Arrays.asList(row("hero", "hero"), fav));
        LauncherStore.ensureFavorites(rows, new LinkedHashMap<>());
        assertFalse(rows.get(1).visible);
    }

    @Test
    public void favoritesFollowsTheHeroRowEvenWhenItIsNotFirst() {
        List<LauncherStore.Row> rows = new ArrayList<>(Arrays.asList(row("a", "apps"), row("hero", "hero"), row("b", "apps")));
        LauncherStore.ensureFavorites(rows, new LinkedHashMap<>());
        assertEquals(Arrays.asList("a", "hero", "favorites", "b"), ids(rows));
    }
}
