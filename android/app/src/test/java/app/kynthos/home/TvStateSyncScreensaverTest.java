package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The screensaver is reported by the dream itself, and window events cannot rename it while it is up. */
public class TvStateSyncScreensaverTest {
    @Test
    public void theScreensaverIsNamedAndWhatWasUnderItComesBack() {
        // Arrange: an app is on screen
        TvStateSync.leaveScreensaver();
        TvStateSync.noteScreen("SmartTube", "org.smarttube.stable");

        // Act: the screensaver starts, and a window event for the home behind it arrives
        TvStateSync.enterScreensaver("app.kynthos.android");
        TvStateSync.noteScreen("Family home", "app.kynthos.android");

        // Assert: still the screensaver
        assertEquals(TvStateSync.SCREENSAVER, TvStateSync.screen());

        // Act: it stops (twice: stop and detach both call it)
        TvStateSync.leaveScreensaver();
        TvStateSync.leaveScreensaver();

        // Assert: the app under it is reported again, and window events work again
        assertEquals("SmartTube", TvStateSync.screen());
        assertEquals("org.smarttube.stable", TvStateSync.screenPkg());
        TvStateSync.noteScreen("Family home", "app.kynthos.android");
        assertEquals("Family home", TvStateSync.screen());
    }
}
