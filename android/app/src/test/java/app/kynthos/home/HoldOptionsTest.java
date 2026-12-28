package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.HoldOptions.Option;

import java.util.Arrays;

import org.junit.Test;

public class HoldOptionsTest {
    @Test
    public void aGameOffersTheRound14Options() {
        assertEquals(Arrays.asList(Option.PLAY, Option.GAME_PAGE, Option.STREAM_QUALITY, Option.FAVORITE, Option.HIDE_GAME),
                HoldOptions.forGame(false, false));
    }

    @Test
    public void aGameInARowAlsoOffersEditThisRowAboveHide() {
        assertEquals(Arrays.asList(Option.PLAY, Option.GAME_PAGE, Option.STREAM_QUALITY, Option.FAVORITE, Option.EDIT_ROW,
                Option.HIDE_GAME), HoldOptions.forGame(false, false, true));
        assertFalse(HoldOptions.forGame(false, false, false).contains(Option.EDIT_ROW));
    }

    @Test
    public void aGameWithoutAStreamIdHasNoStreamQualityLine() {
        assertEquals(Arrays.asList(Option.PLAY, Option.GAME_PAGE, Option.FAVORITE, Option.HIDE_GAME),
                HoldOptions.forGame(false, false, false, false));
        assertTrue(HoldOptions.forGame(false, false, false, true).contains(Option.STREAM_QUALITY));
    }

    @Test
    public void aFavoriteGameOffersRemoveInsteadOfAdd() {
        assertTrue(HoldOptions.forGame(false, true).contains(Option.UNFAVORITE));
        assertFalse(HoldOptions.forGame(false, true).contains(Option.FAVORITE));
    }

    @Test
    public void anAsleepPcPutsWakeNowFirstAndPlayAdmitsItWakesThePc() {
        assertEquals(Arrays.asList(Option.WAKE_NOW, Option.PLAY_WAKES, Option.GAME_PAGE, Option.STREAM_QUALITY,
                Option.FAVORITE, Option.HIDE_GAME), HoldOptions.forGame(true, false));
    }

    @Test
    public void anAwakePcNeverOffersWake() {
        assertFalse(HoldOptions.forGame(false, false).contains(Option.WAKE_NOW));
    }

    @Test
    public void wakeIsOfferedOnlyWhenThePcIsSilentAndTheTvCanWakeItAtHome() {
        assertTrue(HoldOptions.wakeOffered(false, true, true));
        assertFalse(HoldOptions.wakeOffered(true, true, true));   // the PC answered
        assertFalse(HoldOptions.wakeOffered(false, false, true)); // no address to wake it with
        assertFalse(HoldOptions.wakeOffered(false, true, false)); // not on the home network
    }

    @Test
    public void aSpotifyTileOpensItselfOrSpotifyOrEditsItsRow() {
        assertEquals(Arrays.asList(Option.OPEN, Option.OPEN_SPOTIFY, Option.EDIT_ROW), HoldOptions.forSpotify());
    }

    @Test
    public void anAppTileOffersAllAppsAndEditRow() {
        assertEquals(Arrays.asList(Option.OPEN, Option.ALL_APPS, Option.EDIT_ROW), HoldOptions.forApp());
    }

    @Test
    public void gameDetailsLabelIsUserVisibleName() {
        assertEquals("ℹ  Game details", Option.GAME_PAGE.label);
    }

    @Test
    public void everyLabelIsPlainTextWithTwoSpacesAfterItsGlyph() {
        for (Option o : Option.values()) {
            // A media glyph carries U+FE0E (plain, not emoji), so its two spaces start one place later.
            assertTrue(o.label, o.label.indexOf("  ") == (o.label.charAt(1) == '︎' ? 2 : 1));
            assertFalse(o.label, o.label.contains(String.valueOf((char) 0x2014)));
        }
    }

    @Test
    public void theListsCannotBeChangedByTheCaller() {
        try {
            HoldOptions.forSpotify().add(Option.PLAY);
        } catch (UnsupportedOperationException expected) {
            return;
        }
        throw new AssertionError("the list was mutable");
    }
}
