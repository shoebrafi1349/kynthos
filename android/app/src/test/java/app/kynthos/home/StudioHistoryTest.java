package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StudioHistoryTest {
    @Test
    public void undoThenRedoWalksBackAndForward() {
        StudioHistory h = new StudioHistory();
        KynthosLayout a = KynthosLayout.template("clock");
        KynthosLayout b = a.addCentered("note");
        KynthosLayout c = b.addCentered("text");
        h.push(a);
        h.push(b);
        assertTrue(h.canUndo());
        assertFalse(h.canRedo());
        KynthosLayout back = h.undo(c);
        assertSame(b, back);
        assertTrue(h.canRedo());
        assertSame(a, h.undo(back));
        assertFalse(h.canUndo());
        assertSame(b, h.redo(a));
        assertSame(c, h.redo(b));
        assertFalse(h.canRedo());
    }

    @Test
    public void aNewChangeForgetsRedo() {
        StudioHistory h = new StudioHistory();
        KynthosLayout a = KynthosLayout.template("clock");
        KynthosLayout b = a.addCentered("note");
        h.push(a);
        h.undo(b);
        assertTrue(h.canRedo());
        h.push(a);
        assertFalse(h.canRedo());
    }

    @Test
    public void keepsOnlyTheLastFiftySteps() {
        StudioHistory h = new StudioHistory();
        KynthosLayout l = KynthosLayout.template("clock");
        for (int i = 0; i < 80; i++) h.push(l);
        assertEquals(StudioHistory.MAX_STEPS, h.size());
    }

    @Test
    public void undoAndRedoWithNothingToDoReturnTheCurrentLayout() {
        StudioHistory h = new StudioHistory();
        KynthosLayout l = KynthosLayout.template("clock");
        assertSame(l, h.undo(l));
        assertSame(l, h.redo(l));
    }
}
