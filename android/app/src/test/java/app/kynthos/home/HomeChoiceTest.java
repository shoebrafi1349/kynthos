package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HomeChoiceTest {
    @Test
    public void theFirstRunOpensTheFamilyHome() {
        assertTrue(HomeChoice.isFirstRun(null));
        assertTrue(HomeChoice.isFirstRun(""));
        assertEquals(HomeChoice.FAMILY, HomeChoice.initial(null));
    }

    @Test
    public void theLastUsedHomeIsRemembered() {
        assertEquals(HomeChoice.GAMES, HomeChoice.initial("games"));
        assertEquals(HomeChoice.FAMILY, HomeChoice.initial("family"));
        assertFalse(HomeChoice.isFirstRun("games"));
    }

    @Test
    public void anUnknownSavedValueFallsBackToFamily() {
        assertEquals(HomeChoice.FAMILY, HomeChoice.initial("cinema"));
    }

    @Test
    public void switchingGoesToTheOtherHome() {
        assertEquals(HomeChoice.GAMES, HomeChoice.other(HomeChoice.FAMILY));
        assertEquals(HomeChoice.FAMILY, HomeChoice.other(HomeChoice.GAMES));
        assertEquals(HomeChoice.GAMES, HomeChoice.other(null));
    }

    @Test
    public void theLegendShowsOnlyOnce() {
        assertTrue(HomeChoice.shouldShowLegend(false));
        assertFalse(HomeChoice.shouldShowLegend(true));
    }

    @Test
    public void labelsAreThePlainNames() {
        assertEquals("Games home", HomeChoice.label(HomeChoice.GAMES));
        assertEquals("Family home", HomeChoice.label(HomeChoice.FAMILY));
    }

    @Test
    public void theLegendLineHasNoEmDash() {
        assertFalse(HomeChoice.LEGEND.contains("—"));
    }

    @Test
    public void theHomeThatLeavesIsTheOtherOneInBothDirections() {
        // Games to Family must hide Games, not Family (the bug that kept the TV on the Games home)
        org.junit.Assert.assertEquals(HomeChoice.GAMES, HomeChoice.leavingAfterSwitchTo(HomeChoice.FAMILY));
        org.junit.Assert.assertEquals(HomeChoice.FAMILY, HomeChoice.leavingAfterSwitchTo(HomeChoice.GAMES));
        org.junit.Assert.assertTrue(HomeChoice.isGames(HomeChoice.GAMES));
        org.junit.Assert.assertFalse(HomeChoice.isGames(HomeChoice.FAMILY));
    }
}
