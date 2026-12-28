package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LastTileTest {
    private static final long HOUR = 3_600_000L;

    @Test
    public void aRecentTileIsRestored() {
        assertTrue(LastTile.shouldRestore(5 * HOUR, 6 * HOUR));
    }

    @Test
    public void aTileOlderThanHalfADayIsForgotten() {
        assertFalse(LastTile.shouldRestore(1 * HOUR, 14 * HOUR));
        assertTrue(LastTile.shouldRestore(1 * HOUR, 13 * HOUR));
    }

    @Test
    public void aRestartOfTheTvForgetsIt() {
        // Uptime counts from boot: a smaller "now" than the saved time means the TV restarted.
        assertFalse(LastTile.shouldRestore(50 * HOUR, 2 * HOUR));
    }

    @Test
    public void nothingSavedMeansTheTop() {
        assertFalse(LastTile.shouldRestore(0, 2 * HOUR));
    }

    @Test
    public void onlyRealTilesAreWorthRemembering() {
        assertTrue(LastTile.worthSaving("app:com.netflix"));
        assertTrue(LastTile.worthSaving("cw:elden"));
        assertTrue(LastTile.worthSaving("hero:play"));
        assertFalse(LastTile.worthSaving(5));
        assertFalse(LastTile.worthSaving(null));
        assertFalse(LastTile.worthSaving("panel:line"));
    }
}
