package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Test;

public class WallLayoutStoreTest {
    @After
    public void clearPreview() {
        LayoutPreview.clear();
    }

    @Test
    public void anOldWallWithNoLayoutGetsTheTemplateOfItsStyle() {
        KynthosWall w = KynthosWall.fromJson("{\"lastId\":0,\"settings\":{\"style\":\"spotlight\"}}");
        assertTrue(w.layout.has("spot"));
        assertEquals("spotlight", w.settings.style);
        KynthosWall photos = KynthosWall.fromJson("{\"settings\":{\"style\":\"photos\"}}");
        assertTrue(photos.layout.has("slides"));
    }

    @Test
    public void anOldWallKeepsItsOldKeysReadable() {
        KynthosWall w = KynthosWall.fromJson("{\"notes\":[{\"id\":2,\"text\":\"hi\",\"by\":\"Sam\",\"at\":1}],"
                + "\"settings\":{\"style\":\"clock\",\"h24\":true,\"after\":20,\"musicAuto\":true}}");
        assertEquals(1, w.notes.size());
        assertEquals(20, w.settings.afterMin);
        assertTrue(w.settings.h24);
        assertEquals("switch", w.settings.music);
    }

    @Test
    public void anOldMusicOffBecomesKeepMyWall() {
        KynthosWall w = KynthosWall.fromJson("{\"settings\":{\"musicAuto\":false}}");
        assertEquals("keep", w.settings.music);
        KynthosWall fresh = KynthosWall.fromJson("{}");
        assertEquals("add", fresh.settings.music);
    }

    @Test
    public void aStoredLayoutWinsOverTheStyle() {
        JsonObject o = JsonParser.parseString("{\"settings\":{\"style\":\"spotlight\"},"
                + "\"layout\":{\"v\":1,\"bg\":\"wash\",\"widgets\":[{\"id\":\"a\",\"type\":\"clock\"}]}}").getAsJsonObject();
        KynthosWall w = KynthosWall.fromJson(o.toString());
        assertEquals("wash", w.layout.bg);
        assertEquals(1, w.layout.widgets.size());
        assertFalse(w.layout.has("spot"));
    }

    @Test
    public void layoutSetSavesAndRoundTripsThroughTheFile() {
        KynthosLayout l = KynthosLayout.template("gallery");
        JsonObject d = l.toJson();
        d.addProperty("from", "gallery");
        KynthosWall w = KynthosWall.empty().apply("wall.layout.set", d, 0);
        assertEquals("game", w.layout.bg);
        assertEquals("gallery", w.settings.style);
        KynthosWall back = KynthosWall.fromJson(w.toJson().toString());
        assertEquals(l.widgets.size(), back.layout.widgets.size());
        assertEquals("game", back.layout.bg);
    }

    @Test
    public void aLayoutSetWithoutATemplateSaysCustom() {
        KynthosWall base = KynthosWall.empty();
        JsonObject d = KynthosLayout.template("clock").toJson();
        KynthosWall w = base.apply("wall.layout.set", d, 0);
        assertEquals("custom", w.settings.style); // round 67: Start from says Custom once a layout was saved
        assertEquals("black", w.layout.bg);
    }

    @Test
    public void aLayoutSetThatIsNotALayoutChangesNothing() {
        KynthosWall base = KynthosWall.empty();
        assertSame(base, base.apply("wall.layout.set", null, 0));
    }

    @Test
    public void aPreviewNeverChangesTheWall() {
        KynthosWall base = KynthosWall.empty();
        KynthosWall w = base.apply("wall.layout.preview", KynthosLayout.template("clock").toJson(), 0);
        assertSame(base, w);
    }

    @Test
    public void aPreviewShowsUntilTwoMinutesPassThenTheSavedWallReturns() {
        KynthosWall saved = KynthosWall.empty();
        LayoutPreview.set(KynthosLayout.template("clock"), 1_000);
        assertEquals("black", LayoutPreview.effective(saved, 1_000 + LayoutPreview.LIFE_MS).bg);
        assertSame(saved.layout, LayoutPreview.effective(saved, 1_001 + LayoutPreview.LIFE_MS));
        assertNull(LayoutPreview.current(2_000 + LayoutPreview.LIFE_MS));
    }

    @Test
    public void savingEndsAPreview() {
        LayoutPreview.set(KynthosLayout.template("clock"), 0);
        LayoutPreview.clear();
        assertNull(LayoutPreview.current(1));
    }

    @Test
    public void theNewKindsAreWallKinds() {
        assertTrue(KynthosWall.isWallKind("wall.layout.set"));
        assertTrue(KynthosWall.isWallKind("wall.layout.preview"));
        assertTrue(KynthosWall.isWallKind("tv.settings.set"));
        assertFalse(KynthosWall.isWallKind("tv.settings"));
    }

    @Test
    public void musicRuleIsCheckedLikeTheOtherSettings() {
        KynthosWall w = KynthosWall.empty().apply("screensaver.set", JsonParser.parseString("{\"music\":\"keep\"}").getAsJsonObject(), 0);
        assertEquals("keep", w.settings.music);
        KynthosWall bad = w.apply("screensaver.set", JsonParser.parseString("{\"music\":\"blast\"}").getAsJsonObject(), 0);
        assertEquals("keep", bad.settings.music);
    }
}
