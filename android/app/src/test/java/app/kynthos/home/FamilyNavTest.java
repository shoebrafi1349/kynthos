package app.kynthos.home;

import static app.kynthos.home.FamilyNav.Target;
import static app.kynthos.home.FamilyNav.Where;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Up and Down routing on the Family home. */
public class FamilyNavTest {
    @Test
    public void upFromFirstRowReachesTheBarWhenNoPlayer() {
        assertEquals(Target.BAR, FamilyNav.up(Where.ROW, 0, false));
    }

    @Test
    public void upFromFirstRowReachesThePlayerWhenShown() {
        assertEquals(Target.PLAYER, FamilyNav.up(Where.ROW, 0, true));
    }

    @Test
    public void upFromLowerRowGoesToTheRowAbove() {
        assertEquals(Target.ROW_ABOVE, FamilyNav.up(Where.ROW, 2, true));
    }

    @Test
    public void upFromPlayerOrOtherViewReachesTheBar() {
        assertEquals(Target.BAR, FamilyNav.up(Where.PLAYER, -1, true));
        assertEquals(Target.BAR, FamilyNav.up(Where.OTHER, -1, false));
    }

    @Test
    public void downFromBarReturnsToTheRowOrPlayer() {
        assertEquals(Target.FIRST_ROW, FamilyNav.down(Where.BAR, false));
        assertEquals(Target.PLAYER, FamilyNav.down(Where.BAR, true));
        assertEquals(Target.FIRST_ROW, FamilyNav.down(Where.PLAYER, true));
        assertEquals(Target.ROW_BELOW, FamilyNav.down(Where.ROW, false));
    }
}
