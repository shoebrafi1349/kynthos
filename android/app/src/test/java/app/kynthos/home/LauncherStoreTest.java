package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

import androidx.test.core.app.ApplicationProvider;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The TV launcher's layout: rows, placed apps, hidden and renamed apps, and the JSON backup. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class LauncherStoreTest {
    private Context c;
    private LauncherStore store;

    @Before
    public void setUp() {
        c = ApplicationProvider.getApplicationContext();
        store = LauncherStore.load(c);
    }

    private void install(String pkg, String label, boolean tvApp) {
        store.apps.put(pkg, new LauncherStore.App(pkg, new ComponentName(pkg, pkg + ".Main"), label, tvApp));
    }

    /** Puts the installed apps into rows, the way a fresh load does. */
    private void placeInstalled() throws JSONException {
        store.restore(store.toJson());
    }

    private List<String> rowIds() {
        List<String> out = new ArrayList<>();
        for (LauncherStore.Row r : store.rows) out.add(r.id);
        return out;
    }

    private LauncherStore.Row row(String id) {
        for (LauncherStore.Row r : store.rows) if (r.id.equals(id)) return r;
        return null;
    }

    // ------------------------------------------------------------ the default layout

    @Test
    public void aFreshTvStartsWithTheSixDefaultRowsInOrder() {
        assertEquals(Arrays.asList("hero", "favorites", "continue", "video", "tv", "other"), rowIds());
    }

    @Test
    public void everyDefaultRowIsVisibleAndNoneIsUserMade() {
        for (LauncherStore.Row r : store.rows) {
            assertTrue(r.id, r.visible);
            assertFalse(r.id, r.userMade());
        }
    }

    @Test
    public void favoritesStartsWithJustTheKynthosTile() {
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE), store.placed.get("favorites"));
        assertEquals(0, store.countIn("favorites"));
    }

    @Test
    public void aDamagedSavedLayoutFallsBackToTheDefaults() {
        c.getSharedPreferences("kynthos_launcher", Context.MODE_PRIVATE).edit().putString("layout", "{not json").commit();
        LauncherStore again = LauncherStore.load(c, false);
        assertEquals("hero", again.rows.get(0).id);
        assertEquals(6, again.rows.size());
    }

    @Test
    public void aSavedLayoutIsReadBackOnTheNextStart() {
        store.rename("some.app", "Mine");
        store.addAppRow("Kids");
        LauncherStore again = LauncherStore.load(c, false);
        assertEquals("Mine", again.labels.get("some.app"));
        assertEquals(7, again.rows.size());
    }

    // ------------------------------------------------------------ apps placed on a fresh install

    @Test
    public void aStreamingAppLandsInVideoByItsName() throws Exception {
        install("com.netflix.mediaclient", "Netflix", true);
        placeInstalled();
        assertEquals("video", store.rowOf("com.netflix.mediaclient"));
    }

    @Test
    public void anotherTvAppLandsInTvApps() throws Exception {
        install("com.acme.launcherthing", "Acme", true);
        placeInstalled();
        assertEquals("tv", store.rowOf("com.acme.launcherthing"));
    }

    @Test
    public void aPhoneOnlyAppLandsInOtherApps() throws Exception {
        install("com.acme.calc", "Calc", false);
        placeInstalled();
        assertEquals("other", store.rowOf("com.acme.calc"));
    }

    @Test
    public void aHiddenAppIsNotPlacedAgain() throws Exception {
        install("com.acme.calc", "Calc", false);
        placeInstalled();
        store.hide("com.acme.calc");
        placeInstalled();
        assertNull(store.rowOf("com.acme.calc"));
        assertTrue(store.hidden.contains("com.acme.calc"));
    }

    @Test
    public void anUninstalledAppDropsOutOfItsRowButGameAndKynthosTilesStay() throws Exception {
        install("com.acme.calc", "Calc", false);
        placeInstalled();
        store.setGameFavorite("elden", true);
        store.apps.remove("com.acme.calc");
        placeInstalled();
        assertNull(store.rowOf("com.acme.calc"));
        assertTrue(store.isGameFavorite("elden"));
        assertTrue(store.placed.get("favorites").contains(LauncherStore.KYNTHOS_TILE));
    }

    @Test
    public void theLabelIsTheRenameThenTheSystemNameThenThePackage() {
        install("com.acme.calc", "Calc", false);
        assertEquals("Calc", store.label("com.acme.calc"));
        store.rename("com.acme.calc", "Maths");
        assertEquals("Maths", store.label("com.acme.calc"));
        assertEquals("not.installed", store.label("not.installed"));
    }

    @Test
    public void aBlankRenameRestoresTheSystemName() {
        install("com.acme.calc", "Calc", false);
        store.rename("com.acme.calc", "Maths");
        store.rename("com.acme.calc", "   ");
        assertEquals("Calc", store.label("com.acme.calc"));
        store.rename("com.acme.calc", "  Maths  ");
        assertEquals("Maths", store.label("com.acme.calc"));
        store.rename("com.acme.calc", null);
        assertEquals("Calc", store.label("com.acme.calc"));
    }

    @Test
    public void aLaunchIntentUsesTheTvCategoryOnlyForTvApps() {
        install("com.acme.tv", "Tv", true);
        install("com.acme.phone", "Phone", false);
        assertTrue(store.launchIntent("com.acme.tv").getCategories().contains(Intent.CATEGORY_LEANBACK_LAUNCHER));
        assertTrue(store.launchIntent("com.acme.phone").getCategories().contains(Intent.CATEGORY_LAUNCHER));
        assertNull(store.launchIntent("missing"));
    }

    // ------------------------------------------------------------ moving, hiding, rows

    @Test
    public void moveShiftsAnAppWithinItsRowAndStopsAtTheEnds() throws Exception {
        store.placed.get("other").addAll(Arrays.asList("a", "b", "c"));
        store.move("b", 1);
        assertEquals(Arrays.asList("a", "c", "b"), store.placed.get("other"));
        store.move("b", 1);
        assertEquals(Arrays.asList("a", "c", "b"), store.placed.get("other"));
        store.move("a", -1);
        assertEquals(Arrays.asList("a", "c", "b"), store.placed.get("other"));
        store.move("b", -2);
        assertEquals(Arrays.asList("b", "a", "c"), store.placed.get("other"));
    }

    @Test
    public void movingAnAppThatIsInNoRowDoesNothing() {
        store.move("ghost", 1);
        assertNull(store.rowOf("ghost"));
    }

    @Test
    public void moveToRowPutsTheAppFirstAndUnhidesIt() {
        store.placed.get("other").addAll(Arrays.asList("a", "b"));
        store.hide("b");
        store.moveToRow("b", "video");
        assertEquals("video", store.rowOf("b"));
        assertFalse(store.hidden.contains("b"));
        store.moveToRow("a", "video");
        assertEquals(Arrays.asList("a", "b"), store.placed.get("video"));
        assertEquals(0, store.placed.get("other").size());
    }

    @Test
    public void moveToAnUnknownRowCreatesIt() {
        store.moveToRow("a", "brand-new");
        assertEquals("brand-new", store.rowOf("a"));
    }

    @Test
    public void theKynthosTileCanNeitherBeMovedNorHidden() {
        store.moveToRow(LauncherStore.KYNTHOS_TILE, "video");
        store.hide(LauncherStore.KYNTHOS_TILE);
        store.toggleInRow(LauncherStore.KYNTHOS_TILE, "video");
        assertEquals("favorites", store.rowOf(LauncherStore.KYNTHOS_TILE));
        assertFalse(store.hidden.contains(LauncherStore.KYNTHOS_TILE));
    }

    @Test
    public void hidingTakesAnAppOutOfItsRow() {
        store.placed.get("tv").add("a");
        store.hide("a");
        assertNull(store.rowOf("a"));
        assertTrue(store.hidden.contains("a"));
    }

    @Test
    public void ticksMoveAnAppHereAtTheEnd() {
        store.placed.get("tv").add("a");
        store.placed.get("video").add("x");
        store.toggleInRow("a", "video");
        assertEquals(Arrays.asList("x", "a"), store.placed.get("video"));
        assertFalse(store.placed.get("tv").contains("a"));
    }

    @Test
    public void unticksSendAnAppToOtherAppsOrHideItWhenItWasThere() {
        store.placed.get("video").add("a");
        store.toggleInRow("a", "video");
        assertEquals("other", store.rowOf("a"));
        store.toggleInRow("a", "other");
        assertNull(store.rowOf("a"));
        assertTrue(store.hidden.contains("a"));
        store.toggleInRow("a", "tv");
        assertEquals("tv", store.rowOf("a"));
        assertFalse(store.hidden.contains("a"));
    }

    @Test
    public void countInIgnoresTheKynthosTileAndUnknownRows() {
        store.placed.get("favorites").add("x");
        assertEquals(1, store.countIn("favorites"));
        assertEquals(0, store.countIn("nope"));
    }

    @Test
    public void aNewRowSitsAtTheEndAndStartsEmpty() {
        LauncherStore.Row r = store.addAppRow("Kids");
        assertTrue(r.userMade());
        assertEquals(store.rows.size() - 1, store.rows.indexOf(r));
        assertTrue(store.placed.get(r.id).isEmpty());
    }

    @Test
    public void deletingAUserRowSendsItsAppsToOtherApps() {
        LauncherStore.Row r = store.addAppRow("Kids");
        store.placed.get(r.id).addAll(Arrays.asList("a", "b"));
        store.deleteRow(r);
        assertFalse(store.rows.contains(r));
        assertEquals(Arrays.asList("a", "b"), store.placed.get("other"));
        assertFalse(store.placed.containsKey(r.id));
    }

    @Test
    public void aBuiltInRowCannotBeDeleted() {
        LauncherStore.Row video = row("video");
        store.deleteRow(video);
        assertNotNull(row("video"));
    }

    @Test
    public void moveRowShiftsAndStopsAtTheEnds() {
        LauncherStore.Row video = row("video");
        store.moveRow(video, -1);
        assertEquals(Arrays.asList("hero", "favorites", "video", "continue", "tv", "other"), rowIds());
        store.moveRow(row("hero"), -1);
        store.moveRow(row("other"), 1);
        assertEquals("hero", rowIds().get(0));
        assertEquals("other", rowIds().get(rowIds().size() - 1));
    }

    @Test
    public void renamingARowTrimsAndIgnoresBlankTitles() {
        LauncherStore.Row video = row("video");
        store.renameRow(video, "  Streaming ");
        assertEquals("Streaming", video.title);
        store.renameRow(video, "  ");
        store.renameRow(video, null);
        assertEquals("Streaming", video.title);
    }

    // ------------------------------------------------------------ game favorites

    @Test
    public void aFavoriteGameSitsRightAfterTheKynthosTile() {
        store.setGameFavorite("elden", true);
        store.setGameFavorite("sekiro", true);
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE, "game:sekiro", "game:elden"), store.placed.get("favorites"));
    }

    @Test
    public void favoritingTwiceKeepsOneCopyAndUnfavoritingRemovesIt() {
        store.setGameFavorite("elden", true);
        store.setGameFavorite("elden", true);
        assertEquals(2, store.placed.get("favorites").size());
        assertTrue(store.isGameFavorite("elden"));
        store.setGameFavorite("elden", false);
        assertFalse(store.isGameFavorite("elden"));
        assertEquals(1, store.placed.get("favorites").size());
    }

    @Test
    public void aGameTileDoesNotCountAsAnApp() {
        store.setGameFavorite("elden", true);
        assertEquals(1, store.countIn("favorites"));
        assertTrue(LauncherStore.isGameTile("game:elden"));
        assertFalse(LauncherStore.isGameTile("com.acme"));
        assertFalse(LauncherStore.isGameTile(null));
    }

    // ------------------------------------------------------------ the JSON backup

    @Test
    public void aRowKeepsItsLookSettingsThroughTheBackup() throws Exception {
        LauncherStore.Row video = row("video");
        video.cards = "icon";
        video.size = "L";
        video.showTitle = false;
        video.visible = false;
        store.rename("a", "Alpha");
        store.hidden.add("h");
        JSONObject json = store.toJson();

        LauncherStore other = LauncherStore.load(c, false);
        other.restore(json);
        LauncherStore.Row back = null;
        for (LauncherStore.Row r : other.rows) if (r.id.equals("video")) back = r;
        assertEquals("icon", back.cards);
        assertEquals("L", back.size);
        assertFalse(back.showTitle);
        assertFalse(back.visible);
        assertEquals("Alpha", other.labels.get("a"));
        assertTrue(other.hidden.contains("h"));
    }

    @Test
    public void anOldBackupWithoutLookSettingsGetsTheDefaults() throws Exception {
        JSONObject json = store.toJson();
        for (int i = 0; i < json.getJSONArray("rows").length(); i++) {
            JSONObject r = json.getJSONArray("rows").getJSONObject(i);
            r.remove("cards");
            r.remove("size");
            r.remove("showTitle");
            r.remove("visible");
        }
        store.fromJson(json);
        for (LauncherStore.Row r : store.rows) {
            assertEquals("banner", r.cards);
            assertEquals("M", r.size);
            assertTrue(r.showTitle);
            assertTrue(r.visible);
        }
    }

    @Test
    public void aBackupFromBeforeContinueWatchingGetsThatRowAfterTheGames() throws Exception {
        JSONObject json = store.toJson();
        org.json.JSONArray kept = new org.json.JSONArray();
        for (int i = 0; i < json.getJSONArray("rows").length(); i++) {
            JSONObject r = json.getJSONArray("rows").getJSONObject(i);
            if (!"continue".equals(r.getString("kind"))) kept.put(r);
        }
        json.put("rows", kept);
        store.fromJson(json);
        assertEquals(Arrays.asList("hero", "continue", "favorites", "video", "tv", "other"), rowIds());
    }

    @Test
    public void aBackupWithoutRowsIsRejected() {
        try {
            store.fromJson(new JSONObject());
            fail("expected a JSONException");
        } catch (JSONException expected) {
            // The caller keeps the layout it had.
        }
    }

    @Test
    public void theSignatureChangesWhenAnAppIsRenamedOrAppears() {
        String before = store.signature();
        install("com.acme.calc", "Calc", false);
        String withApp = store.signature();
        assertFalse(before.equals(withApp));
        store.rename("com.acme.calc", "Maths");
        assertFalse(withApp.equals(store.signature()));
    }

    // ------------------------------------------------------------ restoring

    @Test
    public void restoringABackupReplacesTheLayoutAndSavesIt() throws Exception {
        JSONObject json = store.toJson();
        json.getJSONObject("labels").put("z", "Zed");
        store.restore(json);
        assertEquals("Zed", LauncherStore.load(c, false).labels.get("z"));
    }

    @Test
    public void aHiddenAppComesBackWhereItWas() throws JSONException {
        store.placed.put("favorites", new ArrayList<>(Arrays.asList(LauncherStore.KYNTHOS_TILE, "a", "b", "c")));
        store.hide("b");
        store.fromJson(store.toJson()); // survives a restart
        store.showAgain("b");
        assertEquals(Arrays.asList(LauncherStore.KYNTHOS_TILE, "a", "b", "c"), store.placed.get("favorites"));
        assertFalse(store.hidden.contains("b"));
    }

    @Test
    public void aHiddenAppWithoutAKnownPlaceGoesToTvApps() {
        store.hidden.add("x");
        store.showAgain("x");
        assertEquals("tv", store.rowOf("x"));
    }
}
