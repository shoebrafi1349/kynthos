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

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** Round 67: note edits, the next reminder, the album, tidy settings, thumbnails and the GameList. */
public class WallRound67Test {
    private static JsonObject j(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    // ------------------------------------------------------------ notes

    @Test
    public void editingANoteKeepsItsPlaceAuthorAndTime() {
        KynthosWall w = KynthosWall.empty().addNote("one", "Sam", 100).addNote("two", "Sam", 200);
        long id = w.notes.get(1).id; // "one"
        KynthosWall edited = w.apply("wall.note.edit", j("{\"id\":" + id + ",\"text\":\"Milk and eggs\"}"), 300);
        assertEquals("Milk and eggs", edited.notes.get(1).text);
        assertEquals("Sam", edited.notes.get(1).by);
        assertEquals(100, edited.notes.get(1).at);
        assertEquals("two", edited.notes.get(0).text);
        assertEquals(w.lastId, edited.lastId);
    }

    @Test
    public void editingWithAnUnknownIdAnEmptyTextOrTheSameTextChangesNothing() {
        KynthosWall w = KynthosWall.empty().addNote("one", "Sam", 100);
        long id = w.notes.get(0).id;
        assertSame(w, w.editNote(id + 50, "x"));
        assertSame(w, w.editNote(id, "   "));
        assertSame(w, w.editNote(id, "one"));
        assertTrue(KynthosWall.isWallKind("wall.note.edit"));
    }

    @Test
    public void aNoteIsFoundByIdWhateverItsPosition() {
        KynthosWall w = KynthosWall.empty().addNote("first", "a", 1);
        long firstId = w.notes.get(0).id;
        KynthosWall more = w.addNote("second", "a", 2).addNote("third", "a", 3);
        assertEquals("first", more.noteById(firstId).text);
        assertNull(more.noteById(9999));
    }

    // ------------------------------------------------------------ reminders

    private KynthosWall withDates() {
        return KynthosWall.empty()
                .addReminder("Old", 2026, 11, 1, "a")
                .addReminder("Soon", 2026, 11, 20, "a")
                .addReminder("Later", 2026, 12, 25, "a");
    }

    @Test
    public void nextMeansTheNextUpcomingDateAndPastOnesDoNotBlockIt() {
        KynthosWall w = withDates();
        assertEquals("Soon", w.pickReminder("next", true, 2026, 11, 14).title);
        assertEquals("Later", w.pickReminder("next", true, 2026, 11, 21).title);
        assertEquals("Soon", w.pickReminder(null, true, 2026, 11, 20).title); // today counts
    }

    @Test
    public void withEveryDatePastTheDefaultShowsNothingUnlessPastDatesAreAllowed() {
        KynthosWall w = withDates();
        assertNull(w.pickReminder("next", true, 2027, 1, 1));
        assertEquals("Later", w.pickReminder("next", false, 2027, 1, 1).title);
    }

    @Test
    public void aReminderIdPicksThatOneEvenWhenItIsPastAndAGoneIdActsLikeNext() {
        KynthosWall w = withDates();
        long oldId = w.reminders.get(0).id;
        assertEquals("Old", w.pickReminder(Long.toString(oldId), true, 2026, 11, 14).title);
        assertEquals("Soon", w.pickReminder("999", true, 2026, 11, 14).title);
        assertEquals("Soon", w.pickReminder("junk", true, 2026, 11, 14).title);
    }

    // ------------------------------------------------------------ album

    @Test
    public void aFullAlbumDropsItsOldestPhotoNeverTheNewOne() {
        KynthosWall w = KynthosWall.empty();
        for (int i = 0; i < KynthosWall.MAX_ALBUM + 3; i++) w = w.addPhoto(i + ".jpg", "a", 1000 + i);
        assertEquals(KynthosWall.MAX_ALBUM, w.album.size());
        assertEquals("3.jpg", w.album.get(0).ref);
        assertEquals((KynthosWall.MAX_ALBUM + 2) + ".jpg", w.album.get(w.album.size() - 1).ref);
    }

    @Test
    public void anAlbumPhotoRemembersWhenItWasAddedAndTheTimeSurvivesTheFile() {
        KynthosWall w = KynthosWall.empty().apply("wall.album.add", j("{\"ref\":\"7.jpg\",\"by\":\"S24\"}"), 5555);
        assertEquals(5555, w.album.get(0).at);
        assertEquals(5555, KynthosWall.fromJson(w.toJson().toString()).album.get(0).at);
        assertEquals(5555, w.toJson().getAsJsonArray("album").get(0).getAsJsonObject().get("at").getAsLong());
    }

    // ------------------------------------------------------------ saver settings

    @Test
    public void dimSnapsToTenPercentSteps() {
        assertEquals(20, ScreensaverSettings.snapDim(15));
        assertEquals(10, ScreensaverSettings.snapDim(11));
        assertEquals(80, ScreensaverSettings.snapDim(500));
        assertEquals(0, ScreensaverSettings.snapDim(-5));
        assertEquals(20, ScreensaverSettings.defaults().merge(j("{\"dim\":15}")).dim);
    }

    @Test
    public void theOldMusicOnOffKeyBecomesTheRuleInEveryPathAndAnExplicitRuleWins() {
        ScreensaverSettings base = ScreensaverSettings.defaults();
        assertEquals("keep", base.merge(j("{\"musicAuto\":false}")).music);
        assertEquals("switch", base.merge(j("{\"musicAuto\":true}")).music);
        assertEquals("add", base.merge(j("{\"musicAuto\":false,\"music\":\"add\"}")).music);
        assertEquals("keep", KynthosWall.fromJson("{\"settings\":{\"musicAuto\":false}}").settings.music);
    }

    @Test
    public void theDeadKeysOfTheOldFixedStylesAreNeitherReadNorWritten() {
        JsonObject out = ScreensaverSettings.defaults()
                .merge(j("{\"source\":\"all\",\"order\":\"shuffle\",\"clock\":\"off\",\"wSk\":false,\"wallCount\":4}")).toJson();
        for (String dead : new String[]{"source", "order", "trans", "fit", "clock", "place", "date", "weather", "np", "pc",
                "sketches", "musicAuto", "wSk", "wPh", "wNo", "wRe", "wallCount"}) {
            assertFalse(dead, out.has(dead));
        }
        for (String live : new String[]{"on", "style", "every", "h24", "music", "dim", "night", "after", "off"}) {
            assertTrue(live, out.has(live));
        }
    }

    @Test
    public void theSliderRowsAllReadOnTheirSteps() {
        assertEquals("20", TvSettings.clean("dim", "15"));
        assertEquals("10", TvSettings.clean("wpDim", "11"));
        assertEquals("30", TvSettings.clean("wpBlur", "29"));
    }

    @Test
    public void theSleepTimerReadsAsTimeLeft() {
        assertEquals("", TvSettings.sleepLeftText(0));
        assertEquals("12 min left", TvSettings.sleepLeftText(12));
        assertEquals("1 h left", TvSettings.sleepLeftText(60));
        assertEquals("1 h 5 min left", TvSettings.sleepLeftText(65));
    }

    // ------------------------------------------------------------ thumbnails

    @Test
    public void aThumbnailNameFollowsTheHubsRule() {
        assertTrue(TvThumbs.validRef("1699999999.jpg"));
        assertTrue(TvThumbs.validRef("a_b-c.PNG"));
        assertFalse(TvThumbs.validRef(""));
        assertFalse(TvThumbs.validRef(".hidden"));
        assertFalse(TvThumbs.validRef("a b.jpg"));
        assertFalse(TvThumbs.validRef("a/b.jpg"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 81; i++) sb.append('a');
        assertFalse(TvThumbs.validRef(sb.toString()));
    }

    @Test
    public void aThumbnailKeepsTheShapeWithItsLongSideAt320AndIsNeverEnlarged() {
        assertEquals(320, TvThumbs.scaledSize(1920, 1080)[0]);
        assertEquals(180, TvThumbs.scaledSize(1920, 1080)[1]);
        assertEquals(320, TvThumbs.scaledSize(1080, 1920)[1]);
        assertEquals(100, TvThumbs.scaledSize(100, 80)[0]);
    }

    @Test
    public void onlyNewOrChangedPicturesAreSentAndGoneOnesAreRemoved() {
        File a = new File("a.jpg"), b = new File("b.jpg");
        List<TvThumbs.Item> wanted = Arrays.asList(new TvThumbs.Item("album", "a.jpg", a),
                new TvThumbs.Item("album", "b.jpg", b));
        Map<String, String> sent = new java.util.LinkedHashMap<>();
        sent.put("album/a.jpg", wanted.get(0).stamp());
        sent.put("album/old.jpg", "1:1");
        List<TvThumbs.Item> toSend = new ArrayList<>();
        List<String> toRemove = new ArrayList<>();
        TvThumbs.plan(wanted, sent, toSend, toRemove);
        assertEquals(1, toSend.size());
        assertEquals("b.jpg", toSend.get(0).ref);
        assertEquals(Arrays.asList("album/old.jpg"), toRemove);
    }

    // ------------------------------------------------------------ what phones read

    @Test
    public void aSketchIsCalledByItsDateInTheTvsOwnZone() {
        // 2026-11-13 21:41 IST is 16:11 UTC.
        long at = java.time.Instant.parse("2026-11-13T16:11:00Z").toEpochMilli();
        assertEquals("13 Nov, 9:41 pm", WallSnapshot.sketchName(at, TimeZone.getTimeZone("Asia/Kolkata")));
        assertEquals("Sketch", WallSnapshot.sketchName(0, TimeZone.getTimeZone("UTC")));
    }

    @Test
    public void hdmiIsOnlyReportedWhenTheTvListsAnHdmiInput() {
        com.google.gson.JsonArray none = new com.google.gson.JsonArray();
        assertFalse(WallSnapshot.hasHdmi(none));
        none.add(j("{\"id\":\"av\",\"label\":\"AV\",\"type\":\"other\"}"));
        assertFalse(WallSnapshot.hasHdmi(none));
        none.add(j("{\"id\":\"h2\",\"label\":\"HDMI 2\",\"type\":\"hdmi\"}"));
        assertTrue(WallSnapshot.hasHdmi(none));
    }

    // ------------------------------------------------------------ games

    @Test
    public void theGameListKeepsTheOrderDropsRepeatsAndCapsAtForty() {
        List<GameList.Game> in = new ArrayList<>();
        in.add(new GameList.Game("a", "Alpha"));
        in.add(new GameList.Game("a", "Alpha again"));
        in.add(new GameList.Game(null, "No key"));
        in.add(new GameList.Game("b", null));
        for (int i = 0; i < 60; i++) in.add(new GameList.Game("g" + i, "Game " + i));
        List<GameList.Game> out = GameList.clean(in);
        assertEquals(GameList.MAX, out.size());
        assertEquals("Alpha", out.get(0).title);
        assertEquals("b", out.get(1).key);
        assertEquals("b", out.get(1).title); // a missing title is the key
    }

    @Test
    public void theGameListSurvivesItsJsonFormAndIgnoresJunk() {
        List<GameList.Game> in = Arrays.asList(new GameList.Game("a", "Alpha"), new GameList.Game("b", "Beta"));
        List<GameList.Game> back = GameList.fromJson(GameList.toJson(in).toString());
        assertEquals(2, back.size());
        assertEquals("Beta", back.get(1).title);
        assertTrue(GameList.fromJson("not json").isEmpty());
        assertTrue(GameList.fromJson("{}").isEmpty());
        assertNotNull(GameList.fromJson(null));
    }
}
