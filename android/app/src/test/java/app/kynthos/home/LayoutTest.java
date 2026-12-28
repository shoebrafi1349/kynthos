package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

public class LayoutTest {
    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void parseKeepsAKnownWidgetAndClampsItsBox() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"v\":1,\"bg\":\"wash\",\"widgets\":[" +
                "{\"id\":\"a\",\"type\":\"clock\",\"x\":-500,\"y\":900,\"w\":1000,\"h\":0,\"op\":5,\"tilt\":99}]}"));
        assertEquals("wash", l.bg);
        assertEquals(1, l.widgets.size());
        KynthosLayout.Widget w = l.widgets.get(0);
        assertEquals(100.0, w.w, 0.001);
        assertEquals(KynthosLayout.MIN_H, w.h, 0.001);
        assertEquals(-50.0, w.x, 0.001);
        assertEquals(100 - w.h * 0.5, w.y, 0.001);
        assertEquals(KynthosLayout.MIN_OP, w.op);
        assertEquals(KynthosLayout.MAX_TILT, w.tilt);
    }

    @Test
    public void parseDropsUnknownTypesAndNonObjects() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"nope\"},5,{\"type\":\"date\"}]}"));
        assertEquals(1, l.widgets.size());
        assertEquals("date", l.widgets.get(0).type);
        assertEquals("lamp", l.bg);
    }

    @Test
    public void parseKeepsOnlyFortyWidgetsAndUniqueIds() {
        JsonArray arr = new JsonArray();
        for (int i = 0; i < 55; i++) arr.add(obj("{\"id\":\"w" + (i % 45) + "\",\"type\":\"clock\"}"));
        JsonObject o = new JsonObject();
        o.add("widgets", arr);
        KynthosLayout l = KynthosLayout.parse(o);
        assertTrue(l.widgets.size() <= KynthosLayout.MAX_WIDGETS);
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (KynthosLayout.Widget w : l.widgets) assertTrue(ids.add(w.id));
    }

    @Test
    public void parseReplacesBadFontColorAndKeepsOnlyKnownExtras() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"note\",\"font\":\"Comic Sans\",\"color\":\"red\"," +
                "\"tint\":\"#ffb3c7\",\"note\":1,\"evil\":\"x\",\"text\":\"hi\"}]}"));
        KynthosLayout.Widget w = l.widgets.get(0);
        assertEquals("note", w.font);
        assertEquals("#ffffff", w.color);
        assertEquals("#ffb3c7", w.str("tint", ""));
        assertEquals(1, w.num("note", 0));
        assertFalse(w.extra.has("evil"));
    }

    @Test
    public void aWidgetCanNameABundledFamilyOrARole() {
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"clock\",\"font\":\"Fraunces\"},{\"type\":\"date\",\"font\":\"title\"}]}"));
        assertEquals("Fraunces", l.widgets.get(0).font);
        assertEquals("title", l.widgets.get(1).font);
    }

    @Test
    public void aTextWidgetIsCappedAndStripped() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 200; i++) b.append('a');
        KynthosLayout l = KynthosLayout.parse(obj("{\"widgets\":[{\"type\":\"text\",\"text\":\"x\\ny" + b + "\"}]}"));
        String t = l.widgets.get(0).str("text", "");
        assertTrue(t.length() <= KynthosLayout.TEXT_MAX);
        assertFalse(t.contains("\n"));
    }

    @Test
    public void parseOfNonObjectsGivesNull() {
        assertNull(KynthosLayout.parse((String) null));
        assertNull(KynthosLayout.parse("not json"));
        assertNull(KynthosLayout.parse("[1,2]"));
        assertNull(KynthosLayout.parse((JsonObject) null));
        StringBuilder big = new StringBuilder("{\"bg\":\"");
        for (int i = 0; i < KynthosLayout.MAX_BYTES; i++) big.append('a');
        assertNull(KynthosLayout.parse(big + "\"}"));
    }

    @Test
    public void jsonRoundTripKeepsEverything() {
        for (String name : KynthosLayout.TEMPLATES) {
            KynthosLayout a = KynthosLayout.template(name);
            KynthosLayout b = KynthosLayout.parse(a.toJson());
            assertEquals(name, a.bg, b.bg);
            assertEquals(name, a.widgets.size(), b.widgets.size());
            for (int i = 0; i < a.widgets.size(); i++) {
                assertEquals(a.widgets.get(i).type, b.widgets.get(i).type);
                assertEquals(a.widgets.get(i).x, b.widgets.get(i).x, 0.06);
                assertEquals(a.widgets.get(i).tilt, b.widgets.get(i).tilt);
                assertEquals(a.widgets.get(i).extra, b.widgets.get(i).extra);
            }
        }
    }

    @Test
    public void everyTemplateFitsTheSizeLimit() {
        for (String name : KynthosLayout.TEMPLATES) {
            assertTrue(name, KynthosLayout.template(name).toJson().toString().length() < KynthosLayout.MAX_BYTES);
        }
    }

    @Test
    public void theWallTemplateHasTheNineStartingWidgets() {
        KynthosLayout l = KynthosLayout.template("wall");
        assertEquals("lamp", l.bg);
        assertEquals(9, l.widgets.size());
        assertTrue(l.has("clock") && l.has("sketch") && l.has("reminder") && l.has("note") && l.has("photo"));
    }

    @Test
    public void migrationPicksTheTemplateOfTheOldStyle() {
        assertTrue(KynthosLayout.migrate("spotlight").has("spot"));
        assertTrue(KynthosLayout.migrate("photos").has("slides"));
        assertTrue(KynthosLayout.migrate("music").has("np"));
        assertEquals("black", KynthosLayout.migrate("clock").bg);
        assertEquals(9, KynthosLayout.migrate("wall").widgets.size());
        assertEquals(9, KynthosLayout.migrate("something old").widgets.size());
        assertEquals(9, KynthosLayout.migrate(null).widgets.size());
    }

    @Test
    public void addingStopsAtFortyAndIdsStayUnique() {
        KynthosLayout l = KynthosLayout.template("clock");
        for (int i = 0; i < 60; i++) l = l.addCentered("note");
        assertEquals(KynthosLayout.MAX_WIDGETS, l.widgets.size());
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (KynthosLayout.Widget w : l.widgets) assertTrue(ids.add(w.id));
    }

    @Test
    public void editsReturnNewLayoutsAndLeaveTheOldOneAlone() {
        KynthosLayout a = KynthosLayout.template("clock");
        KynthosLayout.Widget w = a.widgets.get(0);
        KynthosLayout b = a.replace(w.withBox(1, 2, 3, 40));
        assertEquals(40.0, b.find(w.id).h, 0.001);
        assertEquals(w.h, a.find(w.id).h, 0.001);
        assertEquals(KynthosLayout.MIN_W, b.find(w.id).w, 0.001);
        assertEquals(a.widgets.size() - 1, a.remove(w.id).widgets.size());
        assertSame(w.id, a.reorder(w.id, true).widgets.get(a.widgets.size() - 1).id);
        assertEquals(w.id, a.reorder(w.id, false).widgets.get(0).id);
    }

    @Test
    public void aNewNoteStartsYellowAndCentred() {
        KynthosLayout l = KynthosLayout.parse(new JsonObject()).addCentered("note");
        KynthosLayout.Widget n = l.widgets.get(0);
        assertEquals("#ffe58a", n.str("tint", ""));
        assertEquals(50 - n.w / 2, n.x, 0.001);
        assertNotNull(n.font);
        assertEquals("note", n.font);
    }

    @Test
    public void theMusicRuleSwitchesKeepsOrAddsThePlayerOnlyWhileASongPlays() {
        KynthosLayout wall = KynthosLayout.template("wall");
        assertSame(wall, KynthosLayout.forMusic(wall, "switch", false));
        assertSame(wall, KynthosLayout.forMusic(wall, "keep", true));
        assertEquals("cover", KynthosLayout.forMusic(wall, "switch", true).bg);
        KynthosLayout added = KynthosLayout.forMusic(wall, "add", true);
        assertEquals(wall.widgets.size() + 1, added.widgets.size());
        assertTrue(added.has("np"));
        KynthosLayout withPlayer = wall.addCentered("np");
        assertSame(withPlayer, KynthosLayout.forMusic(withPlayer, "add", true));
    }

    @Test
    public void unknownBackgroundFallsBackToLamp() {
        assertEquals("lamp", new KynthosLayout("paisley", new java.util.ArrayList<>()).bg);
    }
}
