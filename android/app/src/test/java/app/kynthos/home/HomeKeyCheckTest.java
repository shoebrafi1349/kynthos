package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HomeKeyCheckTest {
    @Test
    public void aCheckIsQueuedOnlyOncePerMinute() {
        assertTrue(HomeKeyEnable.shouldSchedule(-60_000, 1_000));
        assertFalse(HomeKeyEnable.shouldSchedule(10_000, 40_000));
        assertTrue(HomeKeyEnable.shouldSchedule(10_000, 70_000));
    }
}
