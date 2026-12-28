package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class LayoutRemovalTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static KynthosLayout.Widget widget(String id, String type, String key, Object value) {
        JsonObject extra = new JsonObject();
        if (value instanceof Number) extra.addProperty(key, (Number) value);
        else if (value != null) extra.addProperty(key, value.toString());
        return KynthosLayout.create(id, type, 5, 5, 30, 30, extra);
    }

    private static KynthosLayout layout(KynthosLayout.Widget... ws) {
        return new KynthosLayout("lamp", new ArrayList<>(Arrays.asList(ws)));
    }

    // ------------------------------------------------------------ notes

    @Test
    public void aNoteWidgetMovesToTheNewestRemainingNote() {
        KynthosLayout l = layout(widget("w1", "note", "noteId", 5L), widget("w2", "note", "noteId", 3L));

        LayoutRemoval.Result r = LayoutRemoval.noteRemoved(l, 5, Arrays.asList(5L, 7L, 3L));

        assertEquals(7L, r.layout.find("w1").extra.get("noteId").getAsLong());
        assertSame(l.find("w2"), r.layout.find("w2"));
        assertEquals(1, r.moved);
        assertEquals(0, r.gone);
    }

    @Test
    public void aNoteWidgetLeavesWhenNoNoteIsLeft() {
        KynthosLayout l = layout(widget("w1", "note", "noteId", 5L), widget("w2", "clock", "x", null));

        LayoutRemoval.Result r = LayoutRemoval.noteRemoved(l, 5, Arrays.asList(5L));

        assertNull(r.layout.find("w1"));
        assertNotNull(r.layout.find("w2"));
        assertEquals(1, r.gone);
        assertEquals(0, r.moved);
    }

    @Test
    public void anOldNoteWidgetWithAPositionIsResolvedBeforeTheDelete() {
        KynthosLayout l = layout(widget("w1", "note", "note", 1));

        LayoutRemoval.Result r = LayoutRemoval.noteRemoved(l, 3, Arrays.asList(9L, 3L));

        assertEquals(9L, r.layout.find("w1").extra.get("noteId").getAsLong());
        assertEquals(1, r.moved);
    }

    @Test
    public void aWidgetOnAnotherNoteIsLeftAlone() {
        KynthosLayout l = layout(widget("w1", "note", "noteId", 3L));

        LayoutRemoval.Result r = LayoutRemoval.noteRemoved(l, 5, Arrays.asList(5L, 3L));

        assertSame(l, r.layout);
        assertEquals(0, r.moved + r.gone);
    }

    // ------------------------------------------------------------ dates

    @Test
    public void aDateWidgetSwitchesToNextUpcoming() {
        KynthosLayout l = layout(widget("w1", "reminder", "rem", 4L), widget("w2", "reminder", "rem", "next"));

        LayoutRemoval.Result r = LayoutRemoval.reminderRemoved(l, 4, 2);

        assertEquals("next", r.layout.find("w1").extra.get("rem").getAsString());
        assertSame(l.find("w2"), r.layout.find("w2"));
        assertEquals(1, r.moved);
    }

    @Test
    public void aDateWidgetLeavesWhenNoDateIsLeft() {
        KynthosLayout l = layout(widget("w1", "reminder", "rem", 4L));

        LayoutRemoval.Result r = LayoutRemoval.reminderRemoved(l, 4, 0);

        assertTrue(r.layout.widgets.isEmpty());
        assertEquals(1, r.gone);
    }

    // ------------------------------------------------------------ photos

    @Test
    public void aPhotoWidgetMovesToTheFirstRemainingPhoto() {
        KynthosLayout l = layout(widget("w1", "photo", "ref", "2.jpg"));

        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(l, "2.jpg", Arrays.asList("1.jpg", "2.jpg", "3.jpg"));

        assertEquals("1.jpg", r.layout.find("w1").extra.get("ref").getAsString());
        assertEquals(1, r.moved);
    }

    @Test
    public void aPhotoWidgetOnTheFirstPhotoMovesToTheSecond() {
        KynthosLayout l = layout(widget("w1", "photo", "ref", "1.jpg"));

        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(l, "1.jpg", Arrays.asList("1.jpg", "2.jpg"));

        assertEquals("2.jpg", r.layout.find("w1").extra.get("ref").getAsString());
    }

    @Test
    public void aPhotoWidgetLeavesWhenTheAlbumIsEmpty() {
        KynthosLayout l = layout(widget("w1", "photo", "ref", "1.jpg"));

        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(l, "1.jpg", Arrays.asList("1.jpg"));

        assertTrue(r.layout.widgets.isEmpty());
        assertEquals(1, r.gone);
    }

    @Test
    public void aSlideshowDropsTheDeletedPhotoFromItsPicksWithoutCountingAsMoved() {
        JsonArray pick = new JsonArray();
        pick.add("1.jpg");
        pick.add("2.jpg");
        KynthosLayout.Widget slides = KynthosLayout.create("w1", "slides", 0, 0, 30, 30, new JsonObject()).with("pick", pick);
        KynthosLayout l = layout(slides);

        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(l, "1.jpg", Arrays.asList("1.jpg", "2.jpg"));

        JsonArray left = r.layout.find("w1").extra.getAsJsonArray("pick");
        assertEquals(1, left.size());
        assertEquals("2.jpg", left.get(0).getAsString());
        assertEquals(0, r.moved + r.gone);
    }

    @Test
    public void theBackgroundPhotoMovesOnToo() {
        KynthosLayout l = layout().withBgPhoto("1.jpg");

        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(l, "1.jpg", Arrays.asList("1.jpg", "2.jpg"));
        LayoutRemoval.Result none = LayoutRemoval.photoRemoved(l, "1.jpg", Arrays.asList("1.jpg"));

        assertEquals("2.jpg", r.layout.bgPhoto);
        assertNull(none.layout.bgPhoto);
    }

    @Test
    public void aPhotoNobodyShowsChangesNothing() {
        KynthosLayout l = layout(widget("w1", "photo", "ref", "3.jpg"));

        LayoutRemoval.Result r = LayoutRemoval.photoRemoved(l, "1.jpg", Arrays.asList("1.jpg", "3.jpg"));

        assertSame(l, r.layout);
    }

    // ------------------------------------------------------------ the TV's event

    @Test
    public void theTvFixesItsLayoutFromTheRemoveEvent() {
        KynthosWall wall = KynthosWall.empty().addNote("one", "p", 1).addNote("two", "p", 2);
        long first = wall.notes.get(1).id;
        long newest = wall.notes.get(0).id;
        KynthosLayout l = layout(widget("w1", "note", "noteId", first));
        JsonObject data = new JsonObject();
        data.addProperty("id", first);

        LayoutRemoval.Result r = LayoutRemoval.afterEvent("wall.note.remove", data, wall, l);

        assertEquals(newest, r.layout.find("w1").extra.get("noteId").getAsLong());
        assertTrue(LayoutRemoval.isRemoval("wall.album.remove"));
        assertFalse(LayoutRemoval.isRemoval("wall.note.add"));
    }

    @Test
    public void aPhotoRemoveEventDropsTheLastPhotoWidget() {
        KynthosWall wall = KynthosWall.empty().addPhoto("1.jpg", "p");
        KynthosLayout l = layout(widget("w1", "photo", "ref", "1.jpg"));
        JsonObject data = new JsonObject();
        data.addProperty("ref", "1.jpg");

        LayoutRemoval.Result r = LayoutRemoval.afterEvent("wall.album.remove", data, wall, l);

        assertTrue(r.layout.widgets.isEmpty());
    }

    @Test
    public void aDateRemoveEventUsesTheDatesThatAreLeft() {
        KynthosWall wall = KynthosWall.empty().addReminder("a", 2030, 1, 1, "p").addReminder("b", 2030, 2, 1, "p");
        long id = wall.reminders.get(0).id;
        KynthosLayout l = layout(widget("w1", "reminder", "rem", id));
        JsonObject data = new JsonObject();
        data.addProperty("id", id);

        LayoutRemoval.Result r = LayoutRemoval.afterEvent("wall.reminder.remove", data, wall, l);

        assertEquals("next", r.layout.find("w1").extra.get("rem").getAsString());
    }

    // ------------------------------------------------------------ the picture file

    @Test
    public void theRemovedPhotosFileIsDeletedWhenNothingElseUsesIt() throws IOException {
        File dir = tmp.newFolder();
        File pic = new File(dir, "1.jpg");
        assertTrue(pic.createNewFile());
        JsonObject data = new JsonObject();
        data.addProperty("ref", "1.jpg");

        boolean deleted = WallStore.deleteUnusedPicture(dir, KynthosWall.empty(), data);

        assertTrue(deleted);
        assertFalse(pic.exists());
    }

    @Test
    public void thePictureStaysWhenAnAlbumEntryOrAPinStillUsesIt() throws IOException {
        File dir = tmp.newFolder();
        File pic = new File(dir, "1.jpg");
        assertTrue(pic.createNewFile());
        JsonObject data = new JsonObject();
        data.addProperty("ref", "1.jpg");

        boolean inAlbum = WallStore.deleteUnusedPicture(dir, KynthosWall.empty().addPhoto("1.jpg", "p"), data);
        boolean pinned = WallStore.deleteUnusedPicture(dir, KynthosWall.empty().pin("photo", "1.jpg", "p", 1), data);

        assertFalse(inAlbum);
        assertFalse(pinned);
        assertTrue(pic.exists());
    }

    @Test
    public void aPathLikeRefNeverReachesOutsideTheAlbumFolder() throws IOException {
        File dir = tmp.newFolder();
        File outside = new File(dir.getParentFile(), "secret.txt");
        assertTrue(outside.createNewFile() || outside.exists());
        JsonObject data = new JsonObject();
        data.addProperty("ref", "../secret.txt");

        boolean deleted = WallStore.deleteUnusedPicture(dir, KynthosWall.empty(), data);

        assertFalse(deleted);
        assertTrue(outside.exists());
        assertTrue(outside.delete());
    }

    // ------------------------------------------------------------ undo

    @Test
    public void undoPutsTheOldLayoutBackWhenNothingChangedSince() {
        KynthosLayout before = layout(widget("w1", "note", "noteId", 5L));
        KynthosLayout after = LayoutRemoval.noteRemoved(before, 5, Arrays.asList(5L)).layout;

        assertSame(before, LayoutRemoval.undo(after, before, after));
    }

    @Test
    public void undoKeepsEditsMadeSinceAndRestoresWhatTheDeleteChanged() {
        KynthosLayout.Widget moved = widget("w1", "note", "noteId", 5L);
        KynthosLayout.Widget dropped = widget("w3", "photo", "ref", "1.jpg");
        KynthosLayout before = layout(moved, widget("w2", "clock", "x", null), dropped);
        KynthosLayout after = LayoutRemoval.photoRemoved(
                LayoutRemoval.noteRemoved(before, 5, Arrays.asList(5L, 8L)).layout, "1.jpg", Arrays.asList("1.jpg")).layout;
        KynthosLayout edited = after.replace(after.find("w2").withTilt(4));

        KynthosLayout back = LayoutRemoval.undo(edited, before, after);

        assertEquals(5L, back.find("w1").extra.get("noteId").getAsLong());
        assertNotNull(back.find("w3"));
        assertEquals(4, back.find("w2").tilt);
    }

    // ------------------------------------------------------------ words

    @Test
    public void theNoticeSaysWhatMovedAndWhatLeft() {
        assertEquals("Deleted \"Dinner at 8\". 1 widget now shows the next one.",
                LayoutRemoval.noticeText("Dinner at 8", 1, 0));
        assertEquals("Deleted \"Dinner at 8\". 1 widget left the wall (nothing else to show).",
                LayoutRemoval.noticeText("Dinner at 8", 0, 1));
        assertEquals("Deleted the photo. 2 widgets now show the next one. 1 widget left the wall (nothing else to show).",
                LayoutRemoval.noticeText(null, 2, 1));
        assertEquals("Deleted \"Milk\".", LayoutRemoval.noticeText("Milk", 0, 0));
    }

    @Test
    public void aLongTitleIsCutSoTheSentenceStaysWhole() {
        String text = LayoutRemoval.noticeText("x".repeat(100), 1, 0);

        assertTrue(text.endsWith("1 widget now shows the next one."));
        assertTrue(text.length() <= NoticeLogic.TEXT_MAX);
    }
}
