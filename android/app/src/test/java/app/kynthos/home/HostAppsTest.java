package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The host's own tools are not games: the phone and the TV must not list them as playable. */
public class HostAppsTest {
    @Test
    public void knownUtilitiesAreUtilities() {
        String[] names = {"Close All Games", "Close all", "Restart Apollo", "Restart PC", "Restart the PC",
                "Shut down", "Shutdown", "Shut down PC", "Sleep", "Sleep PC", "Lock", "Lock PC",
                "Remote Input", "Remote Monitor", "Mobile"};
        for (String n : names) assertTrue(n, HostApps.isUtility(n));
    }

    @Test
    public void caseAndSpacesDoNotMatter() {
        assertTrue(HostApps.isUtility("  restart pc  "));
        assertTrue(HostApps.isUtility("CLOSE ALL GAMES"));
    }

    @Test
    public void desktopAndGamesAreNotUtilities() {
        assertFalse(HostApps.isUtility("Desktop"));
        assertFalse(HostApps.isUtility("Sekiro"));
        assertFalse(HostApps.isUtility("Mobile Legends"));
        assertFalse(HostApps.isUtility("Sleep Tight"));
    }

    @Test
    public void builtInDesktopIsHiddenButWindowsDesktopIsShown() {
        assertTrue(HostApps.isHidden("Desktop"));
        assertTrue(HostApps.isHidden("  desktop "));
        assertTrue(HostApps.isHidden("Remote Monitor"));
        assertFalse(HostApps.isHidden("Windows Desktop"));
        assertFalse(HostApps.isHidden("Sekiro"));
        assertFalse(HostApps.isHidden(null));
    }

    @Test
    public void nullAndEmptyAreNotUtilities() {
        assertFalse(HostApps.isUtility(null));
        assertFalse(HostApps.isUtility(""));
        assertFalse(HostApps.isUtility("   "));
    }
}
