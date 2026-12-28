package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The round 53 Family home must land where the approved mock-up put it (values of 2026-11-08). */
public class FamilyLayoutTest {
    private static final float E = 0.01f;

    @Test
    public void topLeftItemsMoveTowardTheEdgeAndShrinkWithTheLayout() {
        FamilyLayout.Place bar = FamilyLayout.place(FamilyLayout.El.BAR);
        assertEquals(3.2f, bar.x, E);
        assertEquals(4.0f, bar.y, E);
        assertEquals(0.49f, bar.scale, E);
        FamilyLayout.Place greet = FamilyLayout.place(FamilyLayout.El.GREETING);
        assertEquals(3.2f, greet.x, E);
        assertEquals(4f + 12.4f * 0.7f, greet.y, E);
        assertEquals(0.7f, greet.scale, E);
    }

    @Test
    public void clockAndSketchSitOnTheRight() {
        FamilyLayout.Place clock = FamilyLayout.place(FamilyLayout.El.CLOCK);
        assertTrue(clock.fromRight);
        assertEquals(96.4f, clock.x, E);
        assertEquals(3.6f, clock.y, E);
        assertEquals(0.45f, clock.scale, E);
        assertEquals(3.6f, clock.right(), E);
        FamilyLayout.Place sketch = FamilyLayout.place(FamilyLayout.El.SKETCH);
        assertEquals(96.1f, sketch.x, E);
        assertEquals(17f, sketch.y, E);
        assertEquals(1.127f, sketch.scale, E);
    }

    @Test
    public void hintsSitLowAndSmaller() {
        FamilyLayout.Place h = FamilyLayout.place(FamilyLayout.El.HINTS);
        assertEquals(3.2f, h.x, E);
        assertEquals(53f + (50.8f + 4f - 53f) * 0.7f, h.y, E);
        assertEquals(0.623f, h.scale, E);
        FamilyLayout.Place g = FamilyLayout.place(FamilyLayout.El.GAMES_HINT);
        assertEquals(96.8f, g.x, E);
        assertEquals(h.y, g.y, E);
    }

    @Test
    public void theFocusedRowAlwaysSitsInTheSamePlace() {
        float first = FamilyLayout.rowTop(0, 0);
        assertEquals(53f + (30.8f - 53f) * 0.7f, first, E);
        assertEquals(first, FamilyLayout.rowTop(2, 2), E);
        assertEquals(first + (17.6f + FamilyLayout.PEEK_DROP) * 0.7f, FamilyLayout.rowTop(1, 0), E);
        assertTrue(FamilyLayout.rowTop(0, 1) < first);
        assertEquals(0.7f, FamilyLayout.rowScale(), E);
    }

    @Test
    public void onlyTheNextRowPeeksAndTheTopPartStepsAsideBelowTheFirstRow() {
        assertEquals(FamilyLayout.RowState.FULL, FamilyLayout.rowState(0, 0));
        assertEquals(FamilyLayout.RowState.PEEK, FamilyLayout.rowState(1, 0));
        assertEquals(FamilyLayout.RowState.GONE, FamilyLayout.rowState(2, 0));
        assertEquals(FamilyLayout.RowState.GONE, FamilyLayout.rowState(0, 1));
        assertEquals(FamilyLayout.RowState.FULL, FamilyLayout.rowState(0, -1));
        assertFalse(FamilyLayout.topPartAside(0));
        assertTrue(FamilyLayout.topPartAside(1));
    }

    @Test
    public void thePeekingRowSitsLowerThanTheStepAndStaysAboveTheKeyHints() {
        float step = FamilyLayout.rowTop(0, 0) + 17.6f * 0.7f;
        float peek = FamilyLayout.rowTop(1, 0);
        assertEquals(step + FamilyLayout.PEEK_DROP * 0.7f, peek, E);
        assertTrue(peek > step);
        assertTrue(peek < FamilyLayout.place(FamilyLayout.El.HINTS).y);
        // Once it becomes the focused row it is back in the focused place, not dropped.
        assertEquals(FamilyLayout.rowTop(0, 0), FamilyLayout.rowTop(1, 1), E);
    }

    @Test
    public void topPositionsAt1080pWithSafeMarginsOff() {
        float px = 1920f / 100f;
        assertEquals(76.8f, FamilyLayout.topOnScreen(FamilyLayout.El.BAR, false) * px, 0.5f);
        assertEquals(176.3f, FamilyLayout.topOnScreen(FamilyLayout.El.WEATHER, false) * px, 1f);
        assertEquals(243.8f, FamilyLayout.topOnScreen(FamilyLayout.El.GREETING, false) * px, 1f);
        assertEquals(325f, FamilyLayout.topOnScreen(FamilyLayout.El.PLAYER, false) * px, 1f);
        assertEquals(69.1f, FamilyLayout.topOnScreen(FamilyLayout.El.CLOCK, false) * px, 0.5f);
        assertEquals(61.4f, FamilyLayout.sideOnScreen(FamilyLayout.El.BAR, false) * px, 0.5f);
    }

    @Test
    public void safeMarginsAddOnlyTheirOwnInset() {
        for (FamilyLayout.El e : new FamilyLayout.El[]{FamilyLayout.El.BAR, FamilyLayout.El.CLOCK, FamilyLayout.El.PLAYER}) {
            assertEquals(2.8f, FamilyLayout.topOnScreen(e, true) - FamilyLayout.topOnScreen(e, false), E);
            assertEquals(2.8f, FamilyLayout.sideOnScreen(e, true) - FamilyLayout.sideOnScreen(e, false), E);
        }
        assertEquals(0f, FamilyLayout.safeInsetCq(false), E);
    }
}
