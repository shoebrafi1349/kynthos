package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** More edge cases of the hold-OK option lists and the "PC is not answering" decision. */
public class PcOffAndHoldEdgeTest {
    private static int indexOf(List<HoldOptions.Option> l, HoldOptions.Option o) {
        return l.indexOf(o);
    }

    @Test
    public void hideIsAlwaysTheLastLineOfAGameList() {
        boolean[] flags = {false, true};
        for (boolean asleep : flags) for (boolean fav : flags) for (boolean row : flags) for (boolean id : flags) {
            List<HoldOptions.Option> l = HoldOptions.forGame(asleep, fav, row, id);
            assertEquals(HoldOptions.Option.HIDE_GAME, l.get(l.size() - 1));
        }
    }

    @Test
    public void aGameListNeverOffersBothFavoriteAndUnfavorite() {
        List<HoldOptions.Option> l = HoldOptions.forGame(false, true, true, true);
        assertTrue(l.contains(HoldOptions.Option.UNFAVORITE));
        assertFalse(l.contains(HoldOptions.Option.FAVORITE));
    }

    @Test
    public void wakeNowLeadsOnlyWhenThePcIsAsleep() {
        assertEquals(HoldOptions.Option.WAKE_NOW, HoldOptions.forGame(true, false).get(0));
        assertEquals(HoldOptions.Option.PLAY, HoldOptions.forGame(false, false).get(0));
    }

    @Test
    public void playAlwaysComesBeforeTheGamePage() {
        for (boolean asleep : new boolean[]{false, true}) {
            List<HoldOptions.Option> l = HoldOptions.forGame(asleep, false);
            int play = Math.max(indexOf(l, HoldOptions.Option.PLAY), indexOf(l, HoldOptions.Option.PLAY_WAKES));
            assertTrue(play < indexOf(l, HoldOptions.Option.GAME_PAGE));
        }
    }

    @Test
    public void theLongestGameListHasAllSevenLines() {
        assertEquals(7, HoldOptions.forGame(true, false, true, true).size());
    }

    @Test
    public void theShortestGameListHasFourLines() {
        assertEquals(4, HoldOptions.forGame(false, false, false, false).size());
    }

    @Test
    public void wakeIsNeverOfferedWhenThePcAnswered() {
        assertFalse(HoldOptions.wakeOffered(true, true, true));
    }

    @Test
    public void wakeNeedsBothAnAddressAndTheHomeNetwork() {
        assertFalse(HoldOptions.wakeOffered(false, false, true));
        assertFalse(HoldOptions.wakeOffered(false, true, false));
        assertTrue(HoldOptions.wakeOffered(false, true, true));
    }

    @Test
    public void everyOptionHasAUniqueLabel() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (HoldOptions.Option o : HoldOptions.Option.values()) assertTrue(o.label, seen.add(o.label));
    }

    @Test
    public void aTailscaleHostWithTheVpnUpAndWakeDataStillOffersWakeWhenAtHome() {
        PcOffState s = PcOffState.decide(true, "100.64.0.11", true, true);
        assertEquals(PcOffState.Cause.ASLEEP, s.cause);
        assertTrue(s.showWake);
    }

    @Test
    public void noVpnAndNoSavedHostIsNotBlamedOnTailscale() {
        assertEquals(PcOffState.Cause.NOT_ANSWERING, PcOffState.decide(false, null, false, true).cause);
        assertEquals(PcOffState.Cause.NOT_ANSWERING, PcOffState.decide(false, "", false, true).cause);
    }

    @Test
    public void aHostWithSpacesAroundItIsStillRecognisedAsTailscale() {
        assertTrue(PcOffState.isTailscaleAddress("  100.64.0.11 "));
        assertFalse(PcOffState.isTailscaleAddress(null));
    }

    @Test
    public void tailscaleOffNeverShowsWakeEvenWithWakeData() {
        PcOffState s = PcOffState.decide(false, "100.64.0.5", true, true);
        assertEquals(PcOffState.Cause.TAILSCALE_OFF, s.cause);
        assertFalse(s.showWake);
        assertEquals(PcOffState.Focus.TRY_AGAIN, s.focusStart);
    }

    @Test
    public void theRecheckIsTwentySeconds() {
        assertEquals(20_000, PcOffState.RECHECK_MS);
    }

    @Test
    public void aSameStateNeverNeedsARebuild() {
        PcOffState a = PcOffState.decide(true, "192.168.1.5", true, true);
        PcOffState b = PcOffState.decide(true, "192.168.1.5", true, true);
        assertFalse(a.differsFrom(b));
    }
}
