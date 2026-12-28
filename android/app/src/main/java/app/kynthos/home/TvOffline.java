package app.kynthos.home;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

/**
 * What the TV Library tab shows when the PC does not answer (round 17, frames 1a and 1c): the saved library
 * dimmed under a banner, or the calm page when nothing was ever saved. Pure, so it is unit tested; the drawing
 * is {@link TvOfflineViews} and {@link PcOffView}.
 */
final class TvOffline {
    enum Page { SAVED_LIBRARY, PC_OFF }

    static final String LIBRARY_TEXT = "Showing your saved games. Kynthos keeps checking.";
    static final String ROUTE_STREAM = "Stream settings";
    static final String ROUTE_PAIRING = "PCs and pairing";
    /** The two things that never need the PC, in focus order. */
    static final List<String> ROUTES = Collections.unmodifiableList(Arrays.asList(ROUTE_STREAM, ROUTE_PAIRING));

    private TvOffline() {}

    static Page libraryPage(int savedGames) {
        return savedGames > 0 ? Page.SAVED_LIBRARY : Page.PC_OFF;
    }

    /** Wake my PC sits in the Library banner only (frame 1c has just Try again). */
    static boolean bannerHasWake(Page page) {
        return page == Page.SAVED_LIBRARY;
    }

    static String bannerTitle(Page page) {
        return PcOffState.TITLE;
    }

    static String bannerText(Page page) {
        return page == Page.SAVED_LIBRARY ? LIBRARY_TEXT : "";
    }

    /** The top-right line: "saved 8:14 PM" for the library, else empty. */
    static String timeLine(Page page, long libraryAtMs, TimeZone zone) {
        if (page == Page.SAVED_LIBRARY) return libraryAtMs > 0 ? "saved " + KynthosClock.format(libraryAtMs, zone) : "";
        return "";
    }
}
