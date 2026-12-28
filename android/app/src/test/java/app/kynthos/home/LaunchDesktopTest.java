package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Desktop migration (2026-11-08): every desktop button opens "Windows Desktop"; the built-in "Desktop" still counts as a desktop. */
public class LaunchDesktopTest {
    @Test
    public void windowsDesktopIsPreferredOverTheBuiltInDesktop() {
        assertEquals(0, KynthosLaunch.desktopRank("Windows Desktop"));
        assertEquals(0, KynthosLaunch.desktopRank("  windows desktop "));
        assertEquals(1, KynthosLaunch.desktopRank("Desktop"));
        assertTrue(KynthosLaunch.desktopRank("Windows Desktop") < KynthosLaunch.desktopRank("Desktop"));
    }

    @Test
    public void otherAppsAreNotDesktops() {
        assertEquals(Integer.MAX_VALUE, KynthosLaunch.desktopRank("Remote Monitor"));
        assertEquals(Integer.MAX_VALUE, KynthosLaunch.desktopRank("Remote Input"));
        assertEquals(Integer.MAX_VALUE, KynthosLaunch.desktopRank("Desktop Mate"));
        assertEquals(Integer.MAX_VALUE, KynthosLaunch.desktopRank(null));
        assertFalse(KynthosLaunch.isDesktop("Elden Ring"));
        assertTrue(KynthosLaunch.isDesktop("Windows Desktop"));
        assertTrue(KynthosLaunch.isDesktop("Desktop"));
    }
}
