package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HomeKeyEnableTest {
    private static final String MINE = "app.kynthos.android/app.kynthos.home.HomeKeyService";
    private static final String KEY_MAPPER =
            "io.github.sds100.keymapper/.system.accessibility.MyAccessibilityService";

    @Test
    public void isUpdateOnlyWhenCurrentIsHigherThanSaved() {
        assertTrue(HomeKeyEnable.isUpdate(100, 101));
        assertFalse(HomeKeyEnable.isUpdate(100, 100));
        assertFalse(HomeKeyEnable.isUpdate(101, 100));
        assertFalse(HomeKeyEnable.isUpdate(-1, 100));
        assertFalse(HomeKeyEnable.isUpdate(0, 100));
    }

    @Test
    public void emptyListBecomesJustOurService() {
        assertEquals(MINE, HomeKeyEnable.withService(null, MINE));
        assertEquals(MINE, HomeKeyEnable.withService("", MINE));
    }

    @Test
    public void appendsAfterKeyMapperAndKeepsIt() {
        assertEquals(KEY_MAPPER + ":" + MINE, HomeKeyEnable.withService(KEY_MAPPER, MINE));
    }

    @Test
    public void leavesAListThatAlreadyHasOurServiceUntouched() {
        String both = KEY_MAPPER + ":" + MINE;
        assertEquals(both, HomeKeyEnable.withService(both, MINE));
        assertEquals(MINE + ":" + KEY_MAPPER, HomeKeyEnable.withService(MINE + ":" + KEY_MAPPER, MINE));
    }

    @Test
    public void aLongerComponentNameIsNotOurs() {
        String other = "app.kynthos.android/app.kynthos.home.HomeKeyServiceX";
        assertEquals(other + ":" + MINE, HomeKeyEnable.withService(other, MINE));
    }

    @Test
    public void listedButNotRunningNeedsARewrite() {
        String both = KEY_MAPPER + ":" + MINE;
        assertTrue(HomeKeyEnable.needsRewrite(both, MINE, false));
        assertFalse(HomeKeyEnable.needsRewrite(both, MINE, true));
        assertTrue(HomeKeyEnable.needsRewrite(KEY_MAPPER, MINE, true));
        assertTrue(HomeKeyEnable.needsRewrite(null, MINE, false));
    }

    @Test
    public void rebindOnlyWhenListedStillNotRunningAndWaitedLongEnough() {
        String both = KEY_MAPPER + ":" + MINE;
        assertFalse(HomeKeyEnable.shouldRebind(both, MINE, false, 14999));
        assertTrue(HomeKeyEnable.shouldRebind(both, MINE, false, 15000));
        assertFalse(HomeKeyEnable.shouldRebind(both, MINE, true, 60000));
    }

    @Test
    public void aMissingEntryIsPutBackButProjectivyNeverTriggersTheRebind() {
        // 2026-11-13: an app update drops the service from the list; Kynthos is the TV's home and puts it back.
        assertTrue(HomeKeyEnable.shouldRebind(KEY_MAPPER, MINE, false, 60000));
        assertTrue(HomeKeyEnable.shouldRebind(null, MINE, false, 60000));
        assertFalse("not while it runs", HomeKeyEnable.shouldRebind(KEY_MAPPER, MINE, true, 60000));
        String projectivy = "com.spocky.projengmenu/.services.ProjectivyAccessibilityService:" + MINE;
        assertFalse(HomeKeyEnable.shouldRebind(projectivy, MINE, false, 60000));
    }

    @Test
    public void isListedMatchesWholeEntriesOnly() {
        assertTrue(HomeKeyEnable.isListed(KEY_MAPPER + ":" + MINE, MINE));
        assertFalse(HomeKeyEnable.isListed(MINE + "X", MINE));
        assertFalse(HomeKeyEnable.isListed("", MINE));
    }

    @Test
    public void projectivyListingMeansTheUserChoseIt() {
        assertTrue(HomeKeyEnable.projectivyOwnsHome("com.spocky.projengmenu/.services.ProjectivyAccessibilityService:" + KEY_MAPPER));
        assertFalse(HomeKeyEnable.projectivyOwnsHome(KEY_MAPPER));
        assertFalse(HomeKeyEnable.projectivyOwnsHome(null));
    }
}
