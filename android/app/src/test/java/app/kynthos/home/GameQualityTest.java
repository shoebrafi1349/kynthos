package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GameQualityTest {
    @Test
    public void gameChoiceLowersTheTvStep() {
        assertEquals(8_000, GameQuality.start(20_000, 8_000));
    }

    @Test
    public void gameChoiceIsOnlyACeilingNeverAboveThePlansStep() {
        // The plan's step (already carrying Auto quality's learned step) is 8 Mb/s; Sharp 20 cannot lift it.
        assertEquals(8_000, GameQuality.start(8_000, 20_000));
        assertEquals(11_000, GameQuality.start(11_000, 15_000));
    }

    @Test
    public void noChoiceKeepsTheUsualStart() {
        assertEquals(20_000, GameQuality.start(20_000, 0));
    }

    @Test
    public void choicesAreSmoothBalancedSharpAndDefault() {
        assertEquals(4, GameQuality.CHOICES.length);
        assertEquals("Smooth 8", GameQuality.choiceText(8_000));
        assertEquals("Balanced 15", GameQuality.choiceText(15_000));
        assertEquals("Sharp 20", GameQuality.choiceText(20_000));
        assertEquals("Use the default", GameQuality.choiceText(0));
    }

    @Test
    public void gamesAreKeyedByHostAppUuidThenLibraryKey() {
        assertEquals("uuid-1", GameQuality.keyFor("uuid-1", "elden-ring"));
        assertEquals("elden-ring", GameQuality.keyFor("", "elden-ring"));
        assertEquals("elden-ring", GameQuality.keyFor(null, "elden-ring"));
        assertEquals("", GameQuality.keyFor(null, null));
    }

    @Test
    public void theSheetAndTheStreamStartUseOneKey() {
        // The sheet saves under keyForGame(uuid); the stream start reads keyForGame(uuid) too.
        assertEquals("uuid-1", GameQuality.keyForGame("uuid-1"));
        // A game without a uuid never gets a library-key entry the stream could not find.
        assertEquals("", GameQuality.keyForGame(null));
        assertEquals("", GameQuality.keyForGame(""));
    }

    @Test
    public void gameTilesInFavoritesAreRecognised() {
        assertTrue(LauncherStore.isGameTile("game:elden-ring"));
        assertFalse(LauncherStore.isGameTile("com.netflix.ninja"));
        assertFalse(LauncherStore.isGameTile(null));
    }

    @Test
    public void legendKeepsHoldBackQuickMenuLast() {
        for (KeyLegend.Mode m : KeyLegend.Mode.values()) {
            if (m == KeyLegend.Mode.GAMES) continue; // round 29: the Games home legend has the drawer key last
            String[][] e = KeyLegend.entries(m, PadHints.REMOTE);
            assertEquals("hold Back", e[e.length - 2][0]);
            assertEquals("quick menu", e[e.length - 2][1]);
        }
        String[][] games = KeyLegend.entries(KeyLegend.Mode.GAMES, PadHints.REMOTE);
        assertEquals("hold OK", games[games.length - 3][0]);
        assertEquals("options", games[games.length - 3][1]);
        assertEquals("hold OK", KeyLegend.entries(KeyLegend.Mode.TILE, PadHints.REMOTE)[1][0]);
    }
}
