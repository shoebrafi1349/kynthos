package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PowerPrefsTest {
    @Test
    public void clampKeepsTheLevelOnTheGridBetweenTenAndFifty() {
        assertEquals(10, PowerPrefs.clamp(0));
        assertEquals(10, PowerPrefs.clamp(10));
        assertEquals(30, PowerPrefs.clamp(30));
        assertEquals(35, PowerPrefs.clamp(34));
        assertEquals(50, PowerPrefs.clamp(99));
    }

    @Test
    public void stepMovesByFiveAndStopsAtTheEnds() {
        assertEquals(35, PowerPrefs.step(30, 1));
        assertEquals(25, PowerPrefs.step(30, -1));
        assertEquals(10, PowerPrefs.step(10, -1));
        assertEquals(50, PowerPrefs.step(50, 1));
    }

    @Test
    public void theDefaultIsThirtyAndOn() {
        assertEquals(30, PowerPrefs.DEFAULT_PERCENT);
        assertEquals(true, PowerPrefs.DEFAULT_ENABLED);
    }
}
