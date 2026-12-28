package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Round 67: widgets name their content (refs and ids), and old index layouts are migrated once. */
public class ContentRefsTest {
    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static KynthosLayout.Widget only(KynthosLayout l) {
        assertEquals(1, l.widgets.size());
        return l.widgets.get(0);
    }

    @Test
    public void aPhotoWidgetKeepsItsRefAndASketchWidgetItsId() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"photo\",\"ref\":\"12.jpg\"},{\"type\":\"sketch\",\"sk\":\"99.png\"}]}"));
        assertEquals("12.jpg", l.widgets.get(0).str("ref", ""));
        assertEquals("99.png", l.widgets.get(1).str("sk", ""));
        assertEquals("99.png", KynthosLayout.parse(l.toJson()).widgets.get(1).str("sk", ""));
    }

    @Test
    public void aSketchIndexFromAnOldLayoutIsStillReadAsANumber() {
        KynthosLayout.Widget w = only(KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"sketch\",\"sk\":1}]}")));
        assertEquals(1, w.num("sk", -1));
        assertEquals("", w.str("sk", ""));
    }

    @Test
    public void noteReminderAndGameReferencesAreKept() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":["
                + "{\"type\":\"note\",\"noteId\":4711},"
                + "{\"type\":\"reminder\",\"rem\":\"next\",\"hidePast\":false},"
                + "{\"type\":\"reminder\",\"rem\":7},"
                + "{\"type\":\"spot\",\"game\":\"uuid-1\"}]}"));
        assertEquals(4711, l.widgets.get(0).num("noteId", 0));
        assertEquals("next", l.widgets.get(1).str("rem", ""));
        assertFalse(l.widgets.get(1).extra.get("hidePast").getAsBoolean());
        assertEquals(7, l.widgets.get(2).num("rem", 0));
        assertEquals("uuid-1", l.widgets.get(3).str("game", ""));
    }

    @Test
    public void aSlideshowKeepsItsPickedRefsAndOnlyAllowedIntervals() {
        KynthosLayout.Widget w = only(KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"slides\",\"pick\":[\"1.jpg\",5,\"2.jpg\"],\"every\":60,\"src\":\"album\"}]}")));
        assertEquals(2, w.extra.getAsJsonArray("pick").size());
        assertEquals(60, w.num("every", 0));
        KynthosLayout.Widget bad = only(KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"slides\",\"every\":15}]}")));
        assertFalse(bad.extra.has("every"));
    }

    @Test
    public void theBackgroundKeepsItsPhotoAndGame() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"bg\":\"photo\",\"bgPhoto\":\"3.jpg\",\"bgGame\":\"elden\",\"widgets\":[]}"));
        assertEquals("3.jpg", l.bgPhoto);
        assertEquals("elden", l.bgGame);
        KynthosLayout back = KynthosLayout.parse(l.toJson());
        assertEquals("3.jpg", back.bgPhoto);
        assertEquals("elden", back.bgGame);
        assertEquals("3.jpg", back.withBg("lamp").bgPhoto);
    }

    @Test
    public void aNewTextWidgetStartsEmptyWithNoSampleText() {
        KynthosLayout l = new KynthosLayout("lamp", Collections.emptyList()).addCentered("text");
        assertEquals("", only(l).str("text", ""));
    }

    @Test
    public void slideshowRefsFallBackToTheWholeListAndKeepThePickedOrder() {
        List<String> all = Arrays.asList("1.jpg", "2.jpg", "3.jpg");
        assertSame(all, KynthosLayout.slideRefs(Collections.emptyList(), all));
        assertEquals(Arrays.asList("3.jpg", "1.jpg"), KynthosLayout.slideRefs(Arrays.asList("3.jpg", "gone.jpg", "1.jpg"), all));
        assertSame(all, KynthosLayout.slideRefs(Collections.singletonList("gone.jpg"), all));
    }

    @Test
    public void aSlideshowOwnIntervalWinsOverTheSaversAndNeverGoesUnderFiveSeconds() {
        KynthosLayout withEvery = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"slides\",\"every\":60}]}"));
        assertEquals(60_000L, KynthosLayout.stepMsFor(withEvery, 20_000L));
        KynthosLayout plain = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"slides\"}]}"));
        assertEquals(20_000L, KynthosLayout.stepMsFor(plain, 20_000L));
        assertEquals(5_000L, KynthosLayout.stepMsFor(plain, 1_000L));
    }

    // ------------------------------------------------------------ migration from indexes

    private static LayoutMigrate.Lookups lookups() {
        return new LayoutMigrate.Lookups(Arrays.asList("a.jpg", "b.jpg", "c.jpg"), Arrays.asList(30L, 20L, 10L),
                Arrays.asList("s3.png", "s2.png"), Arrays.asList("g-one", "g-two"));
    }

    @Test
    public void indexesBecomeTheItemAtThatIndexAtMigrationTime() {
        KynthosLayout old = KynthosLayout.parse(obj("{\"widgets\":["
                + "{\"id\":\"p\",\"type\":\"photo\",\"img\":2},"
                + "{\"id\":\"n\",\"type\":\"note\",\"note\":1},"
                + "{\"id\":\"k\",\"type\":\"sketch\",\"sk\":1},"
                + "{\"id\":\"s\",\"type\":\"spot\",\"g\":1}]}"));
        assertTrue(LayoutMigrate.needs(old));
        KynthosLayout next = LayoutMigrate.migrate(old, lookups());
        assertEquals("c.jpg", next.find("p").str("ref", ""));
        assertFalse(next.find("p").extra.has("img"));
        assertEquals(20, next.find("n").num("noteId", 0));
        assertFalse(next.find("n").extra.has("note"));
        assertEquals("s2.png", next.find("k").str("sk", ""));
        assertEquals("g-two", next.find("s").str("game", ""));
        assertFalse(LayoutMigrate.needs(next));
    }

    @Test
    public void migrationIsIdempotentAndKeepsTheSameInstanceWhenNothingChanges() {
        KynthosLayout old = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"photo\",\"img\":0}]}"));
        KynthosLayout once = LayoutMigrate.migrate(old, lookups());
        assertSame(once, LayoutMigrate.migrate(once, lookups()));
    }

    @Test
    public void anIndexPastTheEndWrapsLikeTheOldPainterDid() {
        KynthosLayout old = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"photo\",\"img\":5}]}"));
        assertEquals("c.jpg", only(LayoutMigrate.migrate(old, lookups())).str("ref", ""));
    }

    @Test
    public void anEmptyListLeavesTheOldIndexForALaterRun() {
        LayoutMigrate.Lookups none = new LayoutMigrate.Lookups(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>());
        KynthosLayout old = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"photo\",\"img\":0},{\"type\":\"note\",\"note\":0}]}"));
        assertSame(old, LayoutMigrate.migrate(old, none));
        assertTrue(LayoutMigrate.needs(old));
    }

    @Test
    public void aLayoutThatNamesItsContentAlreadyIsLeftAlone() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"photo\",\"ref\":\"x.jpg\"},{\"type\":\"note\",\"noteId\":3}]}"));
        assertFalse(LayoutMigrate.needs(l));
        assertSame(l, LayoutMigrate.migrate(l, lookups()));
    }

    // ------------------------------------------------------------ "Custom"

    @Test
    public void aTemplateKeepsItsNameWhileItHasThatShapeAndIsCustomOtherwise() {
        KynthosLayout gallery = KynthosLayout.template("gallery");
        assertEquals("gallery", KynthosWall.styleFor(gallery, "gallery"));
        // Content migration alone does not make it custom.
        KynthosLayout migrated = LayoutMigrate.migrate(gallery, lookups());
        assertEquals("gallery", KynthosWall.styleFor(migrated, "gallery"));
        // Moving a widget does.
        KynthosLayout.Widget first = gallery.widgets.get(0);
        KynthosLayout moved = gallery.replace(first.withBox(first.x + 3, first.y, first.w, first.h));
        assertEquals(ScreensaverSettings.CUSTOM, KynthosWall.styleFor(moved, "gallery"));
        // No template named is custom too.
        assertEquals(ScreensaverSettings.CUSTOM, KynthosWall.styleFor(gallery, null));
    }

    @Test
    public void savingAChangedLayoutMakesTheWallSayCustom() {
        KynthosLayout moved = KynthosLayout.template("wall").remove("w1");
        KynthosWall w = KynthosWall.empty().withLayout(moved, "wall");
        assertEquals(ScreensaverSettings.CUSTOM, w.settings.style);
        KynthosWall fresh = KynthosWall.empty().withLayout(KynthosLayout.template("music"), "music");
        assertEquals("music", fresh.settings.style);
    }

    @Test
    public void anOldWallThatKeptANameAfterEditsReadsAsCustom() {
        KynthosLayout moved = KynthosLayout.template("wall").remove("w1");
        JsonObject o = new JsonObject();
        o.add("layout", moved.toJson());
        o.add("settings", obj("{\"style\":\"wall\"}"));
        KynthosWall w = KynthosWall.fromJson(o.toString());
        assertEquals(ScreensaverSettings.CUSTOM, w.settings.style);
        JsonObject untouched = new JsonObject();
        untouched.add("layout", KynthosLayout.template("clock").toJson());
        untouched.add("settings", obj("{\"style\":\"clock\"}"));
        assertEquals("clock", KynthosWall.fromJson(untouched.toString()).settings.style);
    }

    @Test
    public void startFromSaysCustomAndStepsToTheFirstOrLastTemplate() {
        TvSettings.Row tpl = TvSettings.row("tpl");
        assertEquals("Custom", tpl.optionLabel("custom"));
        assertEquals("wall", TvSettings.step(tpl, "custom", 1));
        assertEquals("clock", TvSettings.step(tpl, "custom", -1));
        assertNull(TvSettings.clean("tpl", "custom")); // it is a state, never a thing to send
        assertNotNull(TvSettings.clean("tpl", "gallery"));
    }
}
