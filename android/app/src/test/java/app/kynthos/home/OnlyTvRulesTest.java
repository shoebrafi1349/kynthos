package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OnlyTvRulesTest {
    private static final OnlyTvRules.Destination[] PC_SIDE = {
            OnlyTvRules.Destination.HOME, OnlyTvRules.Destination.LIBRARY, OnlyTvRules.Destination.DOWNLOADS,
            OnlyTvRules.Destination.DISCOVER, OnlyTvRules.Destination.GAME_PAGE, OnlyTvRules.Destination.PC_MENU,
            OnlyTvRules.Destination.PC_PAGES, OnlyTvRules.Destination.PCS_AND_PAIRING, OnlyTvRules.Destination.STREAM,
            OnlyTvRules.Destination.STREAM_SETTINGS, OnlyTvRules.Destination.STREAM_QUALITY, OnlyTvRules.Destination.STORAGE,
            OnlyTvRules.Destination.WIDGETS, OnlyTvRules.Destination.SHARE_TO_PC,
            OnlyTvRules.Destination.SHORTCUTS, OnlyTvRules.Destination.DEEP_LINKS, OnlyTvRules.Destination.PC_NOTIFICATIONS};

    @Test
    public void everyPcSideDestinationIsBlockedWhileOnlyTvIsOn() {
        for (OnlyTvRules.Destination d : PC_SIDE) assertFalse(d.name(), OnlyTvRules.isAllowed(d, true));
    }

    @Test
    public void everyPcSideDestinationIsOpenWhenOnlyTvIsOff() {
        for (OnlyTvRules.Destination d : PC_SIDE) assertTrue(d.name(), OnlyTvRules.isAllowed(d, false));
    }

    @Test
    public void theTvPlacesSettingsAndUpdatesStayOpenInOnlyTv() {
        OnlyTvRules.Destination[] kept = {
                OnlyTvRules.Destination.ONLY_TV_HOME, OnlyTvRules.Destination.REMOTE, OnlyTvRules.Destination.TV_APPS,
                OnlyTvRules.Destination.DRAW, OnlyTvRules.Destination.PHOTOS,
                OnlyTvRules.Destination.MESSAGE, OnlyTvRules.Destination.TYPE_ON_TV, OnlyTvRules.Destination.SETTINGS,
                OnlyTvRules.Destination.THEME, OnlyTvRules.Destination.APP_UPDATES};
        for (OnlyTvRules.Destination d : kept) assertTrue(d.name(), OnlyTvRules.isAllowed(d, true));
    }

    @Test
    public void everyDestinationIsEitherAPcSideOneOrAKeptOne() {
        // A new destination must be placed on purpose: this fails until the lists above name it.
        int kept = 0;
        for (OnlyTvRules.Destination d : OnlyTvRules.Destination.values()) if (OnlyTvRules.isAllowed(d, true)) kept++;
        assertEquals(OnlyTvRules.Destination.values().length, kept + PC_SIDE.length);
    }

    @Test
    public void onlyHerScreensAndSettingsMayBeOnScreen() {
        assertTrue(OnlyTvRules.isAllowedClass("app.kynthos.home.OnlyTvActivity"));
        assertTrue(OnlyTvRules.isAllowedClass("app.kynthos.home.OnlyTvEntryActivity"));
        assertTrue(OnlyTvRules.isAllowedClass("app.kynthos.home.SettingsActivity"));
    }

    @Test
    public void pcScreensAndEntryPointsAreClosedByTheGuard() {
        String[] closed = {"app.kynthos.home.KynthosActivity", "app.kynthos.home.PcActivity", "app.kynthos.home.GameActivity",
                "app.kynthos.home.ShareActivity", "app.kynthos.home.LinkActivity", "app.kynthos.home.ShortcutActivity",
                "app.kynthos.home.WidgetActivity", "app.kynthos.home.PairActivity",
                "app.kynthos.home.StreamQualityActivity", "app.kynthos.home.StreamHealthActivity",
                "app.kynthos.home.StorageActivity", "app.kynthos.stream.PcView", "app.kynthos.stream.Game", "app.kynthos.stream.ShortcutTrampoline",
                "app.kynthos.stream.preferences.StreamSettings", "app.kynthos.stream.AppView"};
        for (String name : closed) assertFalse(name, OnlyTvRules.isAllowedClass(name));
        assertFalse(OnlyTvRules.isAllowedClass(null));
    }

    @Test
    public void aLookAlikeNameOutsideThePackageIsNotAllowed() {
        assertFalse(OnlyTvRules.isAllowedClass("com.other.OnlyTvActivity"));
    }

    @Test
    public void everyOutsideDoorToThePcIsListedForSwitchingOff() {
        java.util.List<String> doors = java.util.Arrays.asList(OnlyTvRules.OUTSIDE_ENTRIES);
        assertTrue(doors.contains("app.kynthos.home.ShareActivity"));
        assertTrue(doors.contains("app.kynthos.home.ShortcutActivity"));
        assertTrue(doors.contains("app.kynthos.home.KynthosTileService"));
        assertTrue(doors.contains("app.kynthos.home.DashboardWidget"));
        assertTrue(doors.contains("app.kynthos.home.GameWidget"));
        assertTrue(doors.contains("app.kynthos.home.PosterWidget"));
        assertTrue(doors.contains("app.kynthos.home.ShelfWidget"));
        assertTrue(doors.contains("app.kynthos.home.WidgetConfigActivity"));
        assertTrue(doors.contains("app.kynthos.home.LinkActivity"));
        assertTrue(doors.contains("app.kynthos.home.PairActivity"));
        assertTrue(doors.contains("app.kynthos.stream.ShortcutTrampoline"));
        assertTrue(doors.contains("app.kynthos.stream.PcView"));
    }

    @Test
    public void noClosedDoorIsAScreenOnlyTvNeeds() {
        for (String door : OnlyTvRules.OUTSIDE_ENTRIES) assertFalse(door, OnlyTvRules.isAllowedClass(door));
    }

    @Test
    public void homeHoldsTheFiveExtrasAfterRemoteAndTvApps() {
        assertEquals(OnlyTvRules.Entry.REMOTE, OnlyTvRules.homeEntries().get(0));
        assertEquals(7, OnlyTvRules.homeEntries().size());
        assertTrue(OnlyTvRules.homeEntries().contains(OnlyTvRules.Entry.DRAW));
        assertTrue(OnlyTvRules.homeEntries().contains(OnlyTvRules.Entry.PHOTOS));
        assertTrue(OnlyTvRules.homeEntries().contains(OnlyTvRules.Entry.MESSAGE));
        assertTrue(OnlyTvRules.homeEntries().contains(OnlyTvRules.Entry.TYPE_ON_TV));
    }

    @Test
    public void everyEntryIsAllowedAndRoundTripsThroughItsKey() {
        for (OnlyTvRules.Entry e : OnlyTvRules.Entry.values()) {
            assertTrue(e.name(), OnlyTvRules.isAllowed(e.destination(), true));
            assertEquals(e, OnlyTvRules.Entry.fromKey(e.key));
            assertNotNull(e.title);
        }
        assertNull(OnlyTvRules.Entry.fromKey("library"));
        assertNull(OnlyTvRules.Entry.fromKey(null));
    }

    @Test
    public void noEntryTitleUsesAnEmDash() {
        for (OnlyTvRules.Entry e : OnlyTvRules.Entry.values()) assertFalse(e.title.contains(String.valueOf((char) 0x2014)));
    }
}
