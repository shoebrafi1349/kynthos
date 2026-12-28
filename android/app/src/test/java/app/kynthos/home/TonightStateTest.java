package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class TonightStateTest {
    private static final long HOUR = 3_600_000L;
    private static final long T0 = 1_000_000_000L;

    private static List<TonightState.Pick> two() {
        return Arrays.asList(new TonightState.Pick("Sekiro", "pick up before the boss", 40),
                new TonightState.Pick("It Takes Two", "a full chapter", 120));
    }

    @Test
    public void withNothingFetchedTheRowIsHiddenAndAsksAtOnce() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true);
        assertEquals(TonightState.Display.HIDDEN, s.display());
        assertTrue(s.shouldRefresh(T0, false));
    }

    @Test
    public void cachedPicksShowAtOnce() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0);
        assertEquals(TonightState.Display.SHOWING, s.display());
        assertEquals(2, s.picks().size());
    }

    @Test
    public void aRefreshWhileShowingKeepsTheCachedCards() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0).refreshStarted();
        assertEquals(TonightState.Display.REFRESHING, s.display());
        assertEquals(2, s.picks().size());
        assertFalse("never two asks at once", s.shouldRefresh(T0 + 5 * HOUR, true));
    }

    @Test
    public void theHourlyRule() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0);
        assertFalse(s.shouldRefresh(T0 + HOUR - 1, false));
        assertTrue(s.shouldRefresh(T0 + HOUR, false));
        assertTrue("the clock went back", s.shouldRefresh(T0 - 1, false));
    }

    @Test
    public void homeOpeningAfterAStreamAsksEvenWithinTheHour() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0);
        assertTrue(s.shouldRefresh(T0 + 60_000L, true));
    }

    @Test
    public void aFailureKeepsTheCardsAndStopsRefreshing() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0).refreshStarted().refreshFailed();
        assertEquals(TonightState.Display.SHOWING, s.display());
    }

    @Test
    public void aFailureWithNothingKeepsTheRowHidden() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true).refreshStarted().refreshFailed();
        assertEquals(TonightState.Display.HIDDEN, s.display());
    }

    @Test
    public void watchIsHiddenWhenNoAppsAreReadableAndPlayIsTheDefault() {
        TonightState s = TonightState.start(TonightState.Mode.WATCH, false);
        assertEquals(TonightState.Mode.PLAY, s.effectiveMode());
        assertFalse(s.showSwitch());
        assertEquals(TonightState.Mode.WATCH, TonightState.start(TonightState.Mode.WATCH, true).effectiveMode());
        assertTrue(TonightState.start(TonightState.Mode.WATCH, true).showSwitch());
    }

    @Test
    public void eachModeKeepsItsOwnPicksAndClock() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0);
        TonightState w = s.withMode(TonightState.Mode.WATCH);
        assertEquals(TonightState.Display.HIDDEN, w.display());
        assertTrue(w.shouldRefresh(T0 + 1, false));
        TonightState both = w.refreshed(TonightState.Mode.WATCH,
                Collections.singletonList(new TonightState.Pick("A show", "short", 30)), T0 + 5);
        assertEquals("A show", both.picks().get(0).title);
        assertEquals("Sekiro", both.withMode(TonightState.Mode.PLAY).picks().get(0).title);
    }

    @Test
    public void anAnswerForTheOtherModeDoesNotEndThisModesRefresh() {
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true).refreshStarted();
        TonightState after = s.refreshed(TonightState.Mode.WATCH, two(), T0);
        assertFalse(after.shouldRefresh(T0, false));
    }

    @Test
    public void atMostFiveCardsShow() {
        TonightState.Pick p = new TonightState.Pick("x", "y", 1);
        TonightState s = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, Arrays.asList(p, p, p, p, p, p, p), T0);
        assertEquals(TonightState.MAX_CARDS, s.picks().size());
    }

    @Test
    public void aCachedAnswerCountsFromWhenItWasMade() {
        assertEquals(T0 - 50 * 60_000L, TonightState.madeAt(T0, 50 * 60));
        assertEquals(0L, TonightState.madeAt(1000L, 999_999L));
        assertEquals(T0, TonightState.madeAt(T0, -5));
    }

    @Test
    public void aSavedCopyComesBackAfterARestart() {
        TonightState s = TonightState.start(TonightState.Mode.WATCH, true)
                .refreshed(TonightState.Mode.WATCH, two(), T0);
        TonightState back = TonightState.fromJson(s.toJson(), TonightState.Mode.PLAY, true);
        assertEquals(TonightState.Mode.WATCH, back.effectiveMode());
        assertEquals(two(), back.picks());
        assertEquals(T0, back.fetchedAt());
        assertEquals(TonightState.Display.SHOWING, back.display());
    }

    @Test
    public void aDamagedSavedCopyStartsEmpty() {
        TonightState back = TonightState.fromJson("{{{", TonightState.Mode.PLAY, true);
        assertEquals(TonightState.Display.HIDDEN, back.display());
        assertEquals(TonightState.Display.HIDDEN,
                TonightState.fromJson(null, TonightState.Mode.PLAY, true).display());
    }

    @Test
    public void sameRowTellsWhetherARedrawIsNeeded() {
        TonightState a = TonightState.start(TonightState.Mode.PLAY, true)
                .refreshed(TonightState.Mode.PLAY, two(), T0);
        TonightState again = a.refreshStarted().refreshed(TonightState.Mode.PLAY, two(), T0 + HOUR);
        assertTrue(a.sameRow(again));
        TonightState other = a.refreshed(TonightState.Mode.PLAY, Collections.singletonList(
                new TonightState.Pick("NieR", "side quests", 30)), T0 + HOUR);
        assertFalse(a.sameRow(other));
    }

    @Test
    public void freeTimeShrinksLaterInTheEvening() {
        assertEquals(120, TonightState.freeMinutes(18));
        assertEquals(90, TonightState.freeMinutes(21));
        assertEquals(45, TonightState.freeMinutes(23));
        assertEquals(45, TonightState.freeMinutes(2));
        assertEquals(120, TonightState.freeMinutes(5));
    }

    @Test
    public void minutesBadges() {
        assertEquals("", TonightState.minutesBadge(0));
        assertEquals("40 MIN", TonightState.minutesBadge(40));
        assertEquals("2 H", TonightState.minutesBadge(120));
        assertEquals("1 H 30 M", TonightState.minutesBadge(90));
    }

    @Test
    public void aWatchPickOpensTheAppItNamesElseTheFirst() {
        List<String> apps = Arrays.asList("YouTube", "Hotstar", "SonyLIV");
        assertEquals(1, TonightState.appForPick("A film", "stream it on Hotstar", apps));
        assertEquals(0, TonightState.appForPick("A film", "about two hours", apps));
        assertEquals(-1, TonightState.appForPick("A film", "x", Collections.<String>emptyList()));
        assertEquals(0, TonightState.appForPick(null, null, apps));
    }

    private static TonightState shown() {
        return TonightState.start(TonightState.Mode.PLAY, true).refreshed(TonightState.Mode.PLAY, two(), T0);
    }

    private static List<TonightState.Pick> fresh() {
        return Arrays.asList(new TonightState.Pick("Sekiro", "again", 40),
                new TonightState.Pick("Minecraft", "build something", 60));
    }

    @Test
    public void askingAnotherRemembersTheTitleAndMarksOnlyThatCard() {
        TonightState s = shown().askingAnother("Sekiro");
        assertEquals(Arrays.asList("Sekiro"), s.excludedTitles());
        assertEquals("Sekiro", s.replacingTitle());
        assertFalse(s.canAskAnother("It Takes Two"));
    }

    @Test
    public void askingAboutAnUnknownTitleChangesNothing() {
        TonightState s = shown();
        assertTrue(s == s.askingAnother("Nope"));
    }

    @Test
    public void theAnswerReplacesJustThatCardWithTheFirstNewTitle() {
        TonightState s = shown().askingAnother("Sekiro").replaced(TonightState.Mode.PLAY, "Sekiro", fresh());
        assertEquals("Minecraft", s.picks().get(0).title);
        assertEquals("It Takes Two", s.picks().get(1).title);
        assertEquals(null, s.replacingTitle());
        assertEquals(T0, s.fetchedAt());
    }

    @Test
    public void withNothingNewTheCardStaysAndTheTitleStaysTurnedDown() {
        TonightState s = shown().askingAnother("Sekiro").replaced(TonightState.Mode.PLAY, "Sekiro",
                Arrays.asList(new TonightState.Pick("sekiro", "", 0), new TonightState.Pick("It Takes Two", "", 0)));
        assertEquals(two(), s.picks());
        assertEquals(Arrays.asList("Sekiro"), s.excludedTitles());
    }

    @Test
    public void aFailedAskKeepsTheCardAndClearsTheMark() {
        TonightState s = shown().askingAnother("Sekiro").replaceFailed();
        assertEquals(two(), s.picks());
        assertEquals(null, s.replacingTitle());
        assertEquals(1, s.excludedTitles().size());
    }

    @Test
    public void turnedDownTitlesSurviveARefreshButNotAModeChangeOrAStream() {
        TonightState s = shown().askingAnother("Sekiro").replaceFailed();
        assertEquals(1, s.refreshStarted().refreshed(TonightState.Mode.PLAY, two(), T0 + 1).excludedTitles().size());
        assertTrue(s.withMode(TonightState.Mode.WATCH).excludedTitles().isEmpty());
        assertTrue(s.withExcludedCleared().excludedTitles().isEmpty());
    }

    @Test
    public void aLateAnswerAfterAModeChangeIsIgnored() {
        TonightState s = shown().askingAnother("Sekiro").withMode(TonightState.Mode.WATCH);
        TonightState after = s.replaced(TonightState.Mode.PLAY, "Sekiro", fresh());
        assertEquals(two(), after.withMode(TonightState.Mode.PLAY).picks());
    }

    @Test
    public void theSwapMarkMakesTheRowDrawAgain() {
        TonightState s = shown();
        assertFalse(s.sameRow(s.askingAnother("Sekiro")));
    }

    @Test
    public void askForAnotherCardTurnsDownEveryPickOnShowOnce() {
        TonightState s = shown().withPicksExcluded().withPicksExcluded();
        assertEquals(Arrays.asList("Sekiro", "It Takes Two"), s.excludedTitles());
        assertEquals(two(), s.picks());
    }

    @Test
    public void theRowAsksOnItsOwnScheduleNotOnEveryShow() {
        assertTrue(TonightRow.attemptAllowed(T0, 0L, false));
        assertFalse(TonightRow.attemptAllowed(T0 + 1000L, T0, false));
        assertTrue(TonightRow.attemptAllowed(T0 + TonightRow.RETRY_MS, T0, false));
        assertTrue(TonightRow.attemptAllowed(T0 + 1000L, T0, true));
        assertTrue(TonightRow.attemptAllowed(T0 - 5L, T0, false));
    }

    @Test
    public void tonightIsTheSecondRowUnderApps() {
        assertEquals(0, FamilyLayout.tonightIndex(0));
        assertEquals(1, FamilyLayout.tonightIndex(1));
        assertEquals(1, FamilyLayout.tonightIndex(4));
    }
}
