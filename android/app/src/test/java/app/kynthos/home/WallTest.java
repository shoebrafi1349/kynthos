package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class WallTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static JsonObject j(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    public void noteRemembersWhichPhoneAddedIt() {
        KynthosWall w = KynthosWall.empty().addNote("Dinner at 8", "Sam's phone", 5L);
        assertEquals(1, w.notes.size());
        assertEquals("Sam's phone", w.notes.get(0).by);
        assertEquals("Dinner at 8", w.notes.get(0).text);
    }

    @Test
    public void missingPhoneNameFallsBackToAPhone() {
        assertEquals("A phone", KynthosWall.empty().addNote("x", null, 1).notes.get(0).by);
    }

    @Test
    public void emptyOrControlOnlyNoteChangesNothing() {
        KynthosWall w = KynthosWall.empty();
        assertSame(w, w.addNote("  ", "p", 1));
        assertSame(w, w.addNote("\n\u0007", "p", 1));
    }

    @Test
    public void changesReturnNewWallAndLeaveTheOldOneAlone() {
        KynthosWall a = KynthosWall.empty();
        KynthosWall b = a.addNote("hi", "p", 1);
        assertEquals(0, a.notes.size());
        assertEquals(1, b.notes.size());
    }

    @Test
    public void notesAreCappedNewestKeptAndIdsNeverReused() {
        KynthosWall w = KynthosWall.empty();
        for (int i = 0; i < KynthosWall.MAX_NOTES + 5; i++) w = w.addNote("n" + i, "p", i);
        assertEquals(KynthosWall.MAX_NOTES, w.notes.size());
        assertEquals("n24", w.notes.get(0).text);
        long id = w.notes.get(0).id;
        w = w.removeNote(id).addNote("again", "p", 99);
        assertTrue(w.notes.get(0).id > id);
    }

    @Test
    public void longNoteIsCut() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 300; i++) s.append('a');
        assertEquals(KynthosWall.NOTE_MAX, KynthosWall.empty().addNote(s.toString(), "p", 1).notes.get(0).text.length());
    }

    @Test
    public void removeUnknownIdIsNoChange() {
        KynthosWall w = KynthosWall.empty().addNote("a", "p", 1);
        assertSame(w, w.removeNote(999));
    }

    @Test
    public void reminderRejectsImpossibleDatesAndSortsSoonestFirst() {
        KynthosWall w = KynthosWall.empty();
        assertSame(w, w.addReminder("x", 2026, 2, 30, "p"));
        assertSame(w, w.addReminder("x", 2026, 13, 1, "p"));
        w = w.addReminder("Later", 2026, 11, 20, "p").addReminder("Sooner", 2026, 11, 12, "q");
        assertEquals("Sooner", w.reminders.get(0).title);
        assertEquals("q", w.reminders.get(0).by);
    }

    @Test
    public void leapDayIsOnlyValidInLeapYears() {
        assertTrue(KynthosWall.validDate(2028, 2, 29));
        assertFalse(KynthosWall.validDate(2027, 2, 29));
        assertFalse(KynthosWall.validDate(2100, 2, 29));
    }

    @Test
    public void countdownWordsAndDaysUntil() {
        KynthosWall w = KynthosWall.empty().addReminder("Birthday", 2026, 11, 12, "p");
        KynthosWall.Reminder r = w.reminders.get(0);
        assertEquals(3, KynthosWall.daysUntil(r, 2026, 11, 9));
        assertEquals("in 3 days", KynthosWall.countdown(3));
        assertEquals("tomorrow", KynthosWall.countdown(1));
        assertEquals("today", KynthosWall.countdown(0));
        assertEquals("2 days ago", KynthosWall.countdown(-2));
        assertEquals(1, KynthosWall.daysUntil(new KynthosWall.Reminder(1, "t", 2027, 1, 1, "p"), 2026, 12, 31));
    }

    @Test
    public void pinRemembersPhoneIgnoresDuplicatesAndBadKinds() {
        KynthosWall w = KynthosWall.empty().pin("sketch", "123.png", "Note", 1);
        assertEquals("Note", w.pins.get(0).by);
        assertSame(w, w.pin("sketch", "123.png", "Other", 2));
        assertSame(w, w.pin("video", "x.png", "p", 2));
    }

    @Test
    public void pathLikeReferencesAreRefused() {
        KynthosWall w = KynthosWall.empty();
        assertSame(w, w.pin("photo", "../secret", "p", 1));
        assertSame(w, w.pin("photo", "a/b.png", "p", 1));
        assertSame(w, w.addPhoto("c:\\x.png", "p"));
    }

    @Test
    public void albumAddsOnceAndRemoves() {
        KynthosWall w = KynthosWall.empty().addPhoto("1.jpg", "p");
        assertSame(w, w.addPhoto("1.jpg", "q"));
        assertTrue(w.hasPhoto("1.jpg"));
        assertFalse(w.removePhoto("1.jpg").hasPhoto("1.jpg"));
    }

    @Test
    public void applyRoutesPhoneMessages() {
        long now = 10L;
        KynthosWall w = KynthosWall.empty()
                .apply("wall.note.add", j("{\"text\":\"Charge the controllers\",\"by\":\"Kreo\"}"), now)
                .apply("wall.reminder.add", j("{\"title\":\"School trip\",\"y\":2026,\"m\":11,\"d\":20,\"by\":\"Kreo\"}"), now)
                .apply("wall.pin", j("{\"kind\":\"photo\",\"ref\":\"4.jpg\",\"by\":\"Kreo\"}"), now)
                .apply("wall.album.add", j("{\"ref\":\"4.jpg\"}"), now);
        assertEquals(1, w.notes.size());
        assertEquals(1, w.reminders.size());
        assertEquals(1, w.pins.size());
        assertEquals(1, w.album.size());
        w = w.apply("wall.note.remove", j("{\"id\":" + w.notes.get(0).id + "}"), now);
        assertEquals(0, w.notes.size());
    }

    @Test
    public void unknownKindsAndNullsChangeNothing() {
        KynthosWall w = KynthosWall.empty();
        assertSame(w, w.apply("wall.nope", j("{}"), 1));
        assertSame(w, w.apply(null, j("{}"), 1));
        assertSame(w, w.apply("wall.note.add", null, 1));
        assertTrue(KynthosWall.isWallKind("wall.pin"));
        assertTrue(KynthosWall.isWallKind("screensaver.set"));
        assertFalse(KynthosWall.isWallKind("board.clear"));
    }

    @Test
    public void settingsMergeKeepsOnlyChoicesTheEditorOffers() {
        KynthosWall w = KynthosWall.empty().apply("screensaver.set",
                j("{\"style\":\"wall\",\"every\":60,\"dim\":500,\"after\":7,\"trans\":\"spin\",\"night\":false}"), 1);
        ScreensaverSettings s = w.settings;
        assertEquals("wall", s.style);
        assertEquals(60, s.everySec);
        assertEquals(ScreensaverSettings.DIM_MAX, s.dim);
        assertEquals(10, s.afterMin); // 7 is not a choice: unchanged
        assertFalse(s.toJson().has("trans")); // the old fixed-style keys are gone (round 67)
        assertFalse(s.night);
    }

    @Test
    public void nightAddsExtraDimBetweenElevenAndSixAndCaps() {
        ScreensaverSettings s = ScreensaverSettings.defaults();
        assertEquals(30, s.dimAtHour(12));
        assertEquals(50, s.dimAtHour(23));
        assertEquals(50, s.dimAtHour(5));
        assertEquals(30, s.dimAtHour(6));
        assertEquals(ScreensaverSettings.DIM_MAX, s.merge(j("{\"dim\":70}")).dimAtHour(0));
    }

    @Test
    public void settingsRoundTripThroughJson() {
        ScreensaverSettings s = ScreensaverSettings.defaults().merge(j("{\"style\":\"clock\",\"h24\":true,\"wallCount\":4}"));
        ScreensaverSettings back = ScreensaverSettings.defaults().merge(s.toJson());
        assertEquals("clock", back.style);
        assertTrue(back.h24);
        assertFalse(back.toJson().has("wallCount"));
    }

    @Test
    public void wallSurvivesSaveAndLoad() throws Exception {
        File f = new File(tmp.getRoot(), "wall.json");
        WallStore.apply(f, "wall.note.add", j("{\"text\":\"Dinner at 8\",\"by\":\"Sam\"}"), 1);
        WallStore.apply(f, "wall.pin", j("{\"kind\":\"sketch\",\"ref\":\"9.png\",\"by\":\"Sam\"}"), 2);
        JsonObject photos = KynthosLayout.template("photos").toJson();
        photos.addProperty("from", "photos");
        WallStore.apply(f, "wall.layout.set", photos, 3);
        KynthosWall w = WallStore.load(f);
        assertEquals("Dinner at 8", w.notes.get(0).text);
        assertEquals("Sam", w.pins.get(0).by);
        assertEquals("photos", w.settings.style);
        assertFalse(new File(f.getPath() + ".new").exists());
    }

    @Test
    public void ids_continue_after_reload() {
        File f = new File(tmp.getRoot(), "wall.json");
        WallStore.apply(f, "wall.note.add", j("{\"text\":\"a\"}"), 1);
        long first = WallStore.load(f).notes.get(0).id;
        WallStore.apply(f, "wall.note.add", j("{\"text\":\"b\"}"), 2);
        assertTrue(WallStore.load(f).notes.get(0).id > first);
    }

    @Test
    public void missingOrBrokenFileGivesAnEmptyWall() throws Exception {
        File f = new File(tmp.getRoot(), "wall.json");
        assertEquals(0, WallStore.load(f).notes.size());
        java.nio.file.Files.write(f.toPath(), "{ not json".getBytes());
        assertEquals(0, WallStore.load(f).notes.size());
        assertEquals("gallery", WallStore.load(f).settings.style);
    }

    @Test
    public void storedItemsAreRecheckedOnLoad() {
        KynthosWall w = KynthosWall.fromJson("{\"pins\":[{\"id\":1,\"kind\":\"sketch\",\"ref\":\"../x\"}],"
                + "\"reminders\":[{\"id\":2,\"title\":\"t\",\"y\":2026,\"m\":2,\"d\":31}],"
                + "\"notes\":[{\"id\":3,\"text\":\"ok\"}]}");
        assertEquals(0, w.pins.size());
        assertEquals(0, w.reminders.size());
        assertEquals(1, w.notes.size());
        assertEquals(3, w.lastId);
    }

    @Test
    public void saverIsOursOnlyWhenKynthosIsFirstInTheList() {
        String flat = "app.kynthos.android/app.kynthos.home.KynthosDreamService";
        assertTrue(ScreensaverSetup.isOurs(flat, flat));
        assertTrue(ScreensaverSetup.isOurs(flat + ",other/x", flat));
        assertFalse(ScreensaverSetup.isOurs("other/x," + flat, flat));
        assertFalse(ScreensaverSetup.isOurs(null, flat));
    }

    @Test
    public void startAfterBecomesTheSystemTimeoutWithinSaneBounds() {
        assertEquals(10 * 60_000L, ScreensaverSetup.timeoutMs(10));
        assertEquals(60_000L, ScreensaverSetup.timeoutMs(0));
        assertEquals(60 * 60_000L, ScreensaverSetup.timeoutMs(500));
        assertEquals(2 * 3_600_000L, ScreensaverSettings.defaults().turnOffAfterMs());
    }

    @Test
    public void phoneMessagesCarryTheirNameAndApplyOnTheTv() {
        KynthosWall w = KynthosWall.empty()
                .apply("wall.note.add", WallEvents.addNote("Dinner at 8", "Sam"), 1)
                .apply("wall.pin", WallEvents.pin("sketch", "5.png", null), 2);
        assertEquals("Sam", w.notes.get(0).by);
        assertEquals("A phone", w.pins.get(0).by);
        w = w.apply("wall.note.remove", WallEvents.remove("id", w.notes.get(0).id), 3);
        assertEquals(0, w.notes.size());
    }
}
