package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TvOpsTest {
    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static List<LauncherStore.Row> rows() {
        return new ArrayList<>(Arrays.asList(
                new LauncherStore.Row("hero", "Hero", "hero", true),
                new LauncherStore.Row("favorites", "Favorites", "apps", true),
                new LauncherStore.Row("continue", "Continue", "continue", true),
                new LauncherStore.Row("tv", "TV apps", "apps", true),
                new LauncherStore.Row("other", "Other apps", "apps", false)));
    }

    private static String ids(List<LauncherStore.Row> r) {
        StringBuilder b = new StringBuilder();
        for (LauncherStore.Row x : r) b.append(x.id).append(x.visible ? "+" : "-").append(' ');
        return b.toString().trim();
    }

    @Test
    public void appRowsTakeTheOrderAndVisibilityTheyAreSent() {
        List<LauncherStore.Row> r = rows();
        TvOps.orderRows(r, TvOps.parseRows(obj("{\"rows\":[{\"id\":\"other\",\"visible\":true},"
                + "{\"id\":\"favorites\",\"visible\":false},{\"id\":\"tv\",\"visible\":true}]}")));
        // Rows of other kinds keep their slots; the three app slots are refilled in the sent order.
        assertEquals("hero+ other+ continue+ favorites- tv+", ids(r));
    }

    @Test
    public void anUnmentionedAppRowFollowsTheMentionedOnes() {
        List<LauncherStore.Row> r = rows();
        TvOps.orderRows(r, TvOps.parseRows(obj("{\"rows\":[{\"id\":\"other\",\"visible\":true}]}")));
        assertEquals("hero+ other+ continue+ favorites+ tv+", ids(r));
    }

    @Test
    public void unknownIdsRepeatsAndBadEntriesAreIgnored() {
        List<LauncherStore.Row> r = rows();
        List<TvOps.RowSpec> spec = TvOps.parseRows(obj("{\"rows\":[{\"id\":\"ghost\",\"visible\":true},"
                + "{\"id\":\"tv\",\"visible\":false},{\"id\":\"tv\",\"visible\":true},{\"id\":\"favorites\"},5,"
                + "{\"id\":\"\",\"visible\":true}]}"));
        assertEquals(2, spec.size());
        TvOps.orderRows(r, spec);
        assertEquals("hero+ tv- continue+ favorites+ other-", ids(r));
    }

    @Test
    public void nothingToDoWhenThereAreNoRows() {
        assertTrue(TvOps.parseRows(obj("{}")).isEmpty());
        assertTrue(TvOps.parseRows(null).isEmpty());
        assertTrue(TvOps.parseRows(obj("{\"rows\":3}")).isEmpty());
    }

    @Test
    public void atMostTwentyRowsAreRead() {
        StringBuilder b = new StringBuilder("{\"rows\":[");
        for (int i = 0; i < 30; i++) b.append(i == 0 ? "" : ",").append("{\"id\":\"r").append(i).append("\",\"visible\":true}");
        assertEquals(TvOps.MAX_ROWS, TvOps.parseRows(obj(b + "]}")).size());
    }

    @Test
    public void onlyOurSixOpsAreKnown() {
        for (String op : new String[]{"rows", "unhide", "backup", "restore", "update", "quality"}) {
            assertEquals(op, TvOps.opOf(obj("{\"op\":\"" + op + "\"}")));
        }
        assertNull(TvOps.opOf(obj("{\"op\":\"reboot\"}")));
        assertNull(TvOps.opOf(obj("{}")));
        assertNull(TvOps.opOf(null));
    }

    @Test
    public void textFieldsMustBePlainAndShort() {
        assertEquals("elden-ring", TvOps.text(obj("{\"ref\":\"elden-ring\"}"), "ref", 120));
        assertNull(TvOps.text(obj("{\"ref\":\"a\\nb\"}"), "ref", 120));
        assertNull(TvOps.text(obj("{\"ref\":\"\"}"), "ref", 120));
        assertNull(TvOps.text(obj("{\"ref\":\"abcdef\"}"), "ref", 5));
        assertNull(TvOps.text(obj("{\"ref\":5}"), "ref", 120));
    }

    @Test
    public void onlyTheThreeQualitiesOrTheDefaultAreValid() {
        assertTrue(TvOps.validKbps(0));
        assertTrue(TvOps.validKbps(StreamQuality.SMOOTH_KBPS));
        assertTrue(TvOps.validKbps(StreamQuality.BALANCED_KBPS));
        assertTrue(TvOps.validKbps(GameQuality.SHARP_KBPS));
        assertFalse(TvOps.validKbps(12_345));
        assertFalse(TvOps.validKbps(-1));
    }

    @Test
    public void gameQualityStepsAlongSmoothBalancedSharpAndStopsAtTheEnds() {
        assertEquals(StreamQuality.BALANCED_KBPS, GameQuality.step(StreamQuality.SMOOTH_KBPS, 1));
        assertEquals(GameQuality.SHARP_KBPS, GameQuality.step(StreamQuality.BALANCED_KBPS, 1));
        assertEquals(GameQuality.SHARP_KBPS, GameQuality.step(GameQuality.SHARP_KBPS, 1));
        assertEquals(StreamQuality.SMOOTH_KBPS, GameQuality.step(StreamQuality.SMOOTH_KBPS, -1));
        assertEquals(StreamQuality.SMOOTH_KBPS, GameQuality.step(StreamQuality.BALANCED_KBPS, -1));
    }
}
