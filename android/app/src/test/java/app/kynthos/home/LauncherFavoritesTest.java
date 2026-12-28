package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

public class LauncherFavoritesTest {
    private static List<LauncherStore.Row> oldRows() {
        List<LauncherStore.Row> rows = new ArrayList<>();
        rows.add(new LauncherStore.Row("hero", "Games", "hero", true));
        rows.add(new LauncherStore.Row("continue", "Continue Watching", "continue", true));
        rows.add(new LauncherStore.Row("video", "Video apps", "apps", true));
        rows.add(new LauncherStore.Row("row-1", "Mine", "apps", true));
        return rows;
    }

    private static List<String> ids(List<LauncherStore.Row> rows) {
        List<String> out = new ArrayList<>();
        for (LauncherStore.Row r : rows) out.add(r.id);
        return out;
    }

    private static Map<String, List<String>> oldPlaced() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("video", new ArrayList<>(Arrays.asList("a.b", "c.d")));
        m.put("row-1", new ArrayList<>(Arrays.asList("e.f")));
        return m;
    }

    @Test
    public void favoritesIsInsertedRightAfterTheHeroRow() {
        List<LauncherStore.Row> rows = oldRows();
        LauncherStore.ensureFavorites(rows, oldPlaced());
        assertEquals(Arrays.asList("hero", "favorites", "continue", "video", "row-1"), ids(rows));
    }

    @Test
    public void otherRowsAndPlacedAppsAreUntouched() {
        List<LauncherStore.Row> rows = oldRows();
        Map<String, List<String>> placed = oldPlaced();
        LauncherStore.ensureFavorites(rows, placed);
        assertEquals(Arrays.asList("a.b", "c.d"), placed.get("video"));
        assertEquals(Arrays.asList("e.f"), placed.get("row-1"));
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE), placed.get("favorites"));
    }

    @Test
    public void runningTwiceChangesNothingMore() {
        List<LauncherStore.Row> rows = oldRows();
        Map<String, List<String>> placed = oldPlaced();
        LauncherStore.ensureFavorites(rows, placed);
        LauncherStore.ensureFavorites(rows, placed);
        assertEquals(Arrays.asList("hero", "favorites", "continue", "video", "row-1"), ids(rows));
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE), placed.get("favorites"));
    }

    @Test
    public void anExistingFavoritesRowKeepsItsPlaceAndAppsAndGainsTheTile() {
        List<LauncherStore.Row> rows = oldRows();
        rows.add(3, new LauncherStore.Row("favorites", "Favorites", "apps", true));
        Map<String, List<String>> placed = oldPlaced();
        placed.put("favorites", new ArrayList<>(Arrays.asList("x.y")));
        LauncherStore.ensureFavorites(rows, placed);
        assertEquals(Arrays.asList("hero", "continue", "video", "favorites", "row-1"), ids(rows));
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE, "x.y"), placed.get("favorites"));
    }

    @Test
    public void aRemovedKynthosTileIsNotAddedAgain() {
        List<LauncherStore.Row> rows = oldRows();
        Map<String, List<String>> placed = oldPlaced();
        placed.put("favorites", new ArrayList<>(Arrays.asList("x.y")));
        LauncherStore.ensureFavorites(rows, placed, true);
        LauncherStore.ensureFavorites(rows, placed, true);
        assertEquals(Arrays.asList("x.y"), placed.get("favorites"));
    }

    @Test
    public void addingKynthosBackPutsItFirstAgain() {
        List<LauncherStore.Row> rows = oldRows();
        Map<String, List<String>> placed = oldPlaced();
        placed.put("favorites", new ArrayList<>(Arrays.asList("x.y")));
        LauncherStore.ensureFavorites(rows, placed, false);
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE, "x.y"), placed.get("favorites"));
    }

    @Test
    public void clockReadsTwelveHoursWithAmPm() {
        TimeZone ist = TimeZone.getTimeZone("Asia/Kolkata");
        // 15:21 UTC is 8:51 PM in India.
        Date evening = new Date(1_760_109_660_000L);
        assertEquals("8:51 PM", ClockFormat.time(evening, ist));
        assertEquals("12:05 AM", ClockFormat.time(new Date(1_760_034_900_000L), ist));
    }
}
