package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

/** Round 69: notes and photos saved before round 67 said "SM-S928B"; the TV relabels them once it learns the name. */
public class WallRenameTest {
    private static final String CODE = "SM-S928B";
    private static final String NAME = "Example Phone";

    @Test
    public void everyKindOfCardFromThatPhoneGetsTheName() {
        KynthosWall w = KynthosWall.empty()
                .addNote("hi", CODE, 1)
                .addReminder("trip", 2030, 1, 1, CODE)
                .addPhoto("1.jpg", CODE)
                .pin("photo", "2.jpg", CODE, 2);
        KynthosWall r = w.renamedBy(CODE, NAME);
        assertEquals(NAME, r.notes.get(0).by);
        assertEquals(NAME, r.reminders.get(0).by);
        assertEquals(NAME, r.album.get(0).by);
        assertEquals(NAME, r.pins.get(0).by);
        assertEquals("hi", r.notes.get(0).text);
        assertEquals(w.lastId, r.lastId);
    }

    @Test
    public void cardsFromOtherPhonesStayAsTheyAre() {
        KynthosWall w = KynthosWall.empty().addNote("a", "Note 20", 1).addNote("b", CODE, 2);
        KynthosWall r = w.renamedBy(CODE, NAME);
        assertEquals(NAME, r.notes.get(0).by);
        assertEquals("Note 20", r.notes.get(1).by);
    }

    @Test
    public void nothingToRenameReturnsTheSameWall() {
        KynthosWall w = KynthosWall.empty().addNote("a", "Note 20", 1);
        assertSame(w, w.renamedBy(CODE, NAME));
        assertSame(w, w.renamedBy(CODE, ""));
        assertSame(w, w.renamedBy(null, NAME));
        assertSame(w, w.renamedBy("Note 20", "Note 20"));
    }
}
