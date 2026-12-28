package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class StudioLogicTest {
    private static KynthosWall.Reminder rem(long id, String title, int y, int m, int d) {
        return new KynthosWall.Reminder(id, title, y, m, d, "t");
    }

    private static List<KynthosWall.Reminder> dates() {
        return Arrays.asList(rem(1, "Old", 2026, 10, 1), rem(2, "Soon", 2026, 12, 25), rem(3, "Later", 2027, 3, 1));
    }

    @Test
    public void nextReminderIsTheSoonestAheadAndPastOnesNeverBlockIt() {
        KynthosWall.Reminder r = StudioLogic.pickReminder(dates(), new JsonPrimitive("next"), true, 2026, 11, 14);
        assertEquals("Soon", r.title);
    }

    @Test
    public void aPastReminderPickedByIdFallsBackToTheNextWhenPastDatesAreHidden() {
        KynthosWall.Reminder r = StudioLogic.pickReminder(dates(), new JsonPrimitive(1), true, 2026, 11, 14);
        assertEquals("Soon", r.title);
        KynthosWall.Reminder shown = StudioLogic.pickReminder(dates(), new JsonPrimitive(1), false, 2026, 11, 14);
        assertEquals("Old", shown.title);
    }

    @Test
    public void noUpcomingDateGivesNothingWhenPastOnesAreHidden() {
        List<KynthosWall.Reminder> past = Arrays.asList(rem(1, "Old", 2026, 10, 1));
        assertNull(StudioLogic.pickReminder(past, null, true, 2026, 11, 14));
        assertEquals("Old", StudioLogic.pickReminder(past, null, false, 2026, 11, 14).title);
        assertEquals("No upcoming dates", StudioLogic.reminderWords(null, 2026, 11, 14)[2]);
    }

    @Test
    public void reminderWordsCountDown() {
        String[] w = StudioLogic.reminderWords(rem(2, "Soon", 2026, 12, 25), 2026, 12, 24);
        assertEquals("25", w[0]);
        assertEquals("Dec", w[1]);
        assertEquals("tomorrow", w[3]);
        assertEquals("25 Dec · in 41 d", StudioLogic.reminderSub(rem(2, "Soon", 2026, 12, 25), 2026, 11, 14));
    }

    @Test
    public void slideshowPlaysItsChoiceOrTheWholeAlbum() {
        List<String> album = Arrays.asList("1.jpg", "2.jpg", "3.jpg");
        JsonArray pick = new JsonArray();
        pick.add("3.jpg");
        pick.add("gone.jpg");
        assertEquals(Arrays.asList("3.jpg"), StudioLogic.slideRefs(pick, album));
        assertEquals(album, StudioLogic.slideRefs(new JsonArray(), album));
        assertEquals(album, StudioLogic.slideRefs(null, album));
    }

    @Test
    public void togglingAPhotoAddsThenRemovesIt() {
        JsonArray one = StudioLogic.togglePick(null, "1.jpg");
        assertEquals(1, one.size());
        JsonArray two = StudioLogic.togglePick(one, "2.jpg");
        assertEquals(2, two.size());
        assertEquals(1, StudioLogic.togglePick(two, "1.jpg").size());
    }

    @Test
    public void everyIntervalFindsTheNearestChoice() {
        assertEquals(0, StudioLogic.everyIndex(10));
        assertEquals(2, StudioLogic.everyIndex(60));
        assertEquals(3, StudioLogic.everyIndex(400));
    }

    @Test
    public void photoRefReadsTheRefAndFallsBackToTheOldIndex() {
        List<String> album = Arrays.asList("1.jpg", "2.jpg");
        KynthosLayout.Widget byRef = KynthosLayout.create("a", "photo", 0, 0, 20, 30, null).with("ref", new JsonPrimitive("2.jpg"));
        assertEquals("2.jpg", StudioLogic.photoRef(byRef, album));
        KynthosLayout.Widget byIndex = KynthosLayout.create("a", "photo", 0, 0, 20, 30, null).with("img", new JsonPrimitive(1));
        assertEquals("2.jpg", StudioLogic.photoRef(byIndex, album));
        KynthosLayout.Widget gone = byRef.with("ref", new JsonPrimitive("9.jpg"));
        assertNull(StudioLogic.photoRef(gone, album));
    }

    @Test
    public void aTemplateIsNotCustomUntilItIsEdited() {
        KynthosLayout t = KynthosLayout.template("wall");
        assertFalse(StudioLogic.isCustom(t, "wall"));
        assertTrue(StudioLogic.isCustom(t.addCentered("clock"), "wall"));
        assertTrue(StudioLogic.sameLayout(t, KynthosLayout.template("wall")));
    }

    @Test
    public void ageWordsSayHowOldTheTvStateIs() {
        long now = 1_000_000_000_000L;
        assertEquals("", StudioLogic.ageWords(now, 0));
        assertEquals("just now", StudioLogic.ageWords(now, now - 10_000));
        assertEquals("3 min ago", StudioLogic.ageWords(now, now - 180_000));
        assertEquals("2 h ago", StudioLogic.ageWords(now, now - 2 * 3_600_000L));
        assertEquals("3 days ago", StudioLogic.ageWords(now, now - 72 * 3_600_000L));
    }

    private static StudioSnapshot snap(String json) {
        return StudioSnapshot.parse(JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    public void inputButtonsShowKynthosHdmi1AndASecondHdmi() {
        StudioSnapshot s = snap("{\"tv\":{\"hdmi1Name\":\"Set-top box\",\"input\":{\"id\":\"hdmi2\",\"label\":\"HDMI 2\"},"
                + "\"inputs\":[{\"id\":\"hdmi1\",\"label\":\"HDMI 1\",\"type\":\"hdmi\"},"
                + "{\"id\":\"hdmi2\",\"label\":\"HDMI 2\",\"type\":\"hdmi\"},{\"id\":\"av\",\"label\":\"AV\",\"type\":\"composite\"}]}}");
        List<StudioLogic.InputButton> b = StudioLogic.inputButtons(s);
        assertEquals(3, b.size());
        assertEquals("Kynthos", b.get(0).label);
        assertEquals("HDMI 1", b.get(1).label);
        assertEquals("Set-top box", b.get(1).sub);
        assertEquals("", b.get(0).sub);
        assertEquals("", b.get(2).sub);
        assertEquals("HDMI 2", b.get(2).label);
        assertFalse(b.get(0).on);
        assertFalse(b.get(1).on);
        assertTrue(b.get(2).on);
        assertEquals("HDMI 2", StudioLogic.screenName(s));
    }

    @Test
    public void noHdmiInputGreysTheButtonsAndAnOlderTvKeepsTwo() {
        StudioSnapshot none = snap("{\"tv\":{\"inputs\":[{\"id\":\"av\",\"label\":\"AV\",\"type\":\"composite\"}]}}");
        assertTrue(StudioLogic.noHdmi(none));
        assertEquals(1, StudioLogic.inputButtons(none).size());
        StudioSnapshot old = snap("{}");
        assertFalse(StudioLogic.noHdmi(old));
        assertEquals(2, StudioLogic.inputButtons(old).size());
        assertTrue(StudioLogic.inputButtons(old).get(0).on);
        assertEquals("Family home", StudioLogic.screenName(old));
    }

    @Test
    public void snapshotReadsAlbumSketchesGamesAndTheScreen() {
        StudioSnapshot s = snap("{\"album\":[{\"ref\":\"1.jpg\",\"by\":\"S24\",\"at\":5}],"
                + "\"sketches\":[{\"id\":\"s1.png\",\"name\":\"Girl\",\"at\":9}],"
                + "\"games\":[{\"key\":\"elden\",\"title\":\"Elden Ring\",\"line\":\"112h played\"}],"
                + "\"layout\":{\"widgets\":[]},\"tv\":{\"screen\":\"Netflix\",\"weather\":[\"34°/22°\",\"UV 6\"]}}");
        assertEquals(1, s.album.size());
        assertEquals(5, s.album.get(0).at);
        assertEquals("Girl", s.sketch("s1.png").name);
        assertEquals("Elden Ring", s.game("elden").title);
        assertEquals("112h played", s.game("elden").line);
        assertEquals("Netflix", s.screen);
        assertEquals(2, s.weather.size());
        assertTrue(s.layoutKnown);
        assertFalse(StudioSnapshot.empty().layoutKnown);
        assertFalse(snap("{\"notes\":[]}").layoutKnown);
    }

    @Test
    public void unsafeRefsAreDropped() {
        StudioSnapshot s = snap("{\"album\":[{\"ref\":\"../x.jpg\"},{\"ref\":\"ok.jpg\"}]}");
        assertEquals(1, s.album.size());
        assertSame(s.album.get(0), s.photo("ok.jpg"));
        assertEquals(-1, s.photoIndex("../x.jpg"));
    }

    @Test
    public void notesComeWithTheirIds() {
        StudioSnapshot s = snap("{\"notes\":[{\"id\":4,\"text\":\"I love you\",\"by\":\"S24\"}]}");
        assertEquals("I love you", s.note(4).text);
        assertNull(s.note(5));
        List<Long> ids = new ArrayList<>();
        for (KynthosWall.Note n : s.notes) ids.add(n.id);
        assertEquals(Arrays.asList(4L), ids);
    }

    @Test
    public void theOlderStateFillsWhatTheWallLacks() {
        String at = "2026-11-15T10:00:00+00:00";
        long now = TvState.parseAt(at) + 5_000;
        JsonObject state = JsonParser.parseString("{\"at\":\"" + at + "\",\"state\":{\"screen\":\"Netflix\","
                + "\"input\":\"hdmi1\",\"hdmi1Name\":\"Box\"}}").getAsJsonObject();
        JsonObject wall = JsonParser.parseString("{\"wall\":{\"tv\":{\"hdmi1Name\":\"Mine\"}},\"at\":\"" + at + "\"}").getAsJsonObject();
        StudioSnapshot s = StudioLogic.mergeTv(wall, state, now);
        assertEquals("Netflix", s.screen);
        assertEquals("hdmi1", s.inputId);
        assertTrue(s.inputIsHdmi1);
        assertEquals("Mine", s.hdmi1Name);
        StudioSnapshot stale = StudioLogic.mergeTv(null, state, now + 10 * 60_000);
        assertEquals("", stale.screen);
        assertEquals("", stale.inputId);
    }

    @Test
    public void theLayoutKeepsItsBackgroundPhotoAndGameThroughAParseAndASave() {
        KynthosLayout l = KynthosLayout.parse("{\"bg\":\"photo\",\"bgPhoto\":\"2.jpg\",\"bgGame\":\"elden\",\"widgets\":[]}");
        assertEquals("2.jpg", l.bgPhoto);
        assertEquals("elden", l.bgGame);
        KynthosLayout again = KynthosLayout.parse(l.toJson().toString());
        assertEquals("2.jpg", again.bgPhoto);
        assertEquals("elden", again.bgGame);
    }

    @Test
    public void tvFlagsPreviewUndoAndHdmiAreRead() {
        StudioSnapshot s = snap("{\"tv\":{\"preview\":true,\"undoUntil\":99,\"hasHdmi\":false,"
                + "\"inputs\":[{\"id\":\"hdmi-long-id\",\"label\":\"HDMI 1\",\"type\":\"hdmi\"}]}}");
        assertTrue(s.previewActive);
        assertEquals(99L, s.undoUntilMs);
        assertTrue(StudioLogic.noHdmi(s));
        assertFalse(snap("{}").previewActive);
        assertEquals(-1, snap("{}").hasHdmi);
    }

    @Test
    public void widgetRefsRoundTripThroughTheLayout() {
        String json = "{\"bg\":\"lamp\",\"widgets\":[{\"id\":\"w1\",\"type\":\"slides\",\"pick\":[\"1.jpg\",\"2.jpg\"],\"every\":60},"
                + "{\"id\":\"w2\",\"type\":\"note\",\"noteId\":4},{\"id\":\"w3\",\"type\":\"reminder\",\"rem\":7,\"hidePast\":false},"
                + "{\"id\":\"w4\",\"type\":\"sketch\",\"sk\":\"1699999.png\"},{\"id\":\"w5\",\"type\":\"spot\",\"game\":\"elden\"}]}";
        KynthosLayout l = KynthosLayout.parse(KynthosLayout.parse(json).toJson().toString());
        assertEquals(2, l.find("w1").extra.get("pick").getAsJsonArray().size());
        assertEquals(60, l.find("w1").num("every", 0));
        assertEquals(4, l.find("w2").num("noteId", 0));
        assertEquals(7, l.find("w3").num("rem", 0));
        assertEquals("1699999.png", l.find("w4").str("sk", ""));
        assertEquals("elden", l.find("w5").str("game", ""));
    }

    @Test
    public void weatherAsOneStringSplitsIntoItems() {
        StudioSnapshot s = snap("{\"tv\":{\"weather\":\"34°/21°   UV 6   AQI 151\"}}");
        assertEquals(Arrays.asList("34°/21°", "UV 6", "AQI 151"), s.weather);
        assertTrue(snap("{}").weather.isEmpty());
    }

    @Test
    public void nudgeMovesAndResizesWithinTheScreen() {
        KynthosLayout.Widget w = KynthosLayout.create("a", "photo", 10, 10, 20, 30, null);
        KynthosLayout.Widget moved = StudioLogic.nudged(w, 1, 0, 0, 0);
        assertEquals(11.0, moved.x, 0.001);
        KynthosLayout.Widget wider = StudioLogic.nudged(w, 0, 0, 2, 0);
        assertEquals(22.0, wider.w, 0.001);
        KynthosLayout.Widget gone = StudioLogic.nudged(w, -200, 0, 0, 0);
        assertTrue(gone.x >= -gone.w * 0.5 - 0.001);
    }

    @Test
    public void undoOnTheRemovedNoticeBringsTheWidgetBack() {
        KynthosLayout.Widget note = KynthosLayout.create("n1", "note", 5, 5, 20, 20, null);
        KynthosLayout before = new KynthosLayout("black", new ArrayList<>()).add(note);
        KynthosLayout after = before.remove("n1");
        // Nothing changed since: the layout from before comes straight back.
        assertSame(before, StudioLogic.restoreRemoved(after, before, after, note));
        // Something else changed: the widget goes back on top of today's wall.
        KynthosLayout later = after.add(KynthosLayout.create("c1", "clock", 0, 0, 30, 18, null));
        KynthosLayout back = StudioLogic.restoreRemoved(later, before, after, note);
        assertTrue(back.find("n1") != null && back.find("c1") != null);
        // Already back (a second tap): unchanged.
        assertSame(back, StudioLogic.restoreRemoved(back, before, after, note));
    }

    @Test
    public void aRenamedHdmi1ShowsItsNewNameBeforeTheTvConfirms() {
        StudioSnapshot s = StudioSnapshot.empty();
        List<StudioLogic.InputButton> now = StudioLogic.inputButtons(s, "Console");
        boolean found = false;
        for (StudioLogic.InputButton b : now) found |= b.sub.equals("Console");
        assertTrue(found);
        assertEquals("HDMI 1", now.get(1).label);
        assertEquals("Console", now.get(1).sub);
        assertEquals("", StudioLogic.inputButtons(s, "HDMI 1").get(1).sub);
        assertEquals("", StudioLogic.inputButtons(s, "").get(1).sub);
    }

    @Test
    public void theSwitchNoticeNamesTheInputWithAFullStop() {
        assertEquals("TV switched to HDMI 1.", StudioLogic.switchedWords("HDMI 1"));
    }

    @Test
    public void aNamedHdmi1ScreenIsStillCalledHdmi1() {
        StudioSnapshot s = snap("{\"tv\":{\"hdmi1Name\":\"Laptop\",\"screen\":\"Laptop\",\"input\":{\"id\":\"hdmi1\",\"isHdmi1\":true}}}");
        assertEquals("HDMI 1", StudioLogic.screenName(s));
        StudioSnapshot noScreen = snap("{\"tv\":{\"hdmi1Name\":\"Laptop\",\"input\":{\"id\":\"hdmi1\",\"isHdmi1\":true}}}");
        assertEquals("HDMI 1", StudioLogic.screenName(noScreen));
    }

    @Test
    public void snapshotReadsThePackageOfTheScreenAndRefusesAnOddOne() {
        assertEquals("com.netflix.ninja", snap("{\"tv\":{\"screen\":\"Netflix\",\"screenPkg\":\"com.netflix.ninja\"}}").screenPkg);
        assertEquals("", snap("{\"tv\":{\"screen\":\"Netflix\"}}").screenPkg);
        assertEquals("", snap("{\"tv\":{\"screenPkg\":\"../etc\"}}").screenPkg);
        assertEquals("", StudioSnapshot.empty().screenPkg);
    }
}
