package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.TimeZone;

public class TvOfflineTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");
    /** 2026-10-24 20:14 IST. */
    private static final long EVENING = 1_792_853_040_000L;

    @Test
    public void libraryShowsTheSavedGamesWhenThereAreAny() {
        assertEquals(TvOffline.Page.SAVED_LIBRARY, TvOffline.libraryPage(3));
        assertEquals(TvOffline.Page.PC_OFF, TvOffline.libraryPage(0));
    }

    @Test
    public void onlyTheLibraryBannerOffersWake() {
        assertTrue(TvOffline.bannerHasWake(TvOffline.Page.SAVED_LIBRARY));
        assertFalse(TvOffline.bannerHasWake(TvOffline.Page.PC_OFF));
    }

    @Test
    public void bannerWordsMatchTheMockUp() {
        assertEquals("Your PC is not answering", TvOffline.bannerTitle(TvOffline.Page.SAVED_LIBRARY));
        assertEquals("Showing your saved games. Kynthos keeps checking.", TvOffline.bannerText(TvOffline.Page.SAVED_LIBRARY));
    }

    @Test
    public void topRightLineIsTheSavedTime() {
        assertEquals("saved 8:14 PM", TvOffline.timeLine(TvOffline.Page.SAVED_LIBRARY, EVENING, IST));
        assertEquals("", TvOffline.timeLine(TvOffline.Page.SAVED_LIBRARY, 0, IST));
        assertEquals("", TvOffline.timeLine(TvOffline.Page.PC_OFF, EVENING, IST));
    }

    @Test
    public void routeLabelsAreFixed() {
        assertEquals(Arrays.asList("Stream settings", "PCs and pairing"), TvOffline.ROUTES);
    }
}
