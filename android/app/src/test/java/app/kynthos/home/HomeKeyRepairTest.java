package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class HomeKeyRepairTest {
    private static final String MINE = "app.kynthos.android/app.kynthos.home.HomeKeyService";
    private static final String OTHER = "io.github.sds100.keymapper/.MyAccessibilityService";

    @Test
    public void nullAndEmptyGiveEmpty() {
        assertEquals("", HomeKeyRepair.withoutService(null, MINE));
        assertEquals("", HomeKeyRepair.withoutService("", MINE));
    }

    @Test
    public void onlyOursBecomesEmpty() {
        assertEquals("", HomeKeyRepair.withoutService(MINE, MINE));
    }

    @Test
    public void keepsOthersInOrder() {
        assertEquals(OTHER, HomeKeyRepair.withoutService(MINE + ":" + OTHER, MINE));
        assertEquals(OTHER, HomeKeyRepair.withoutService(OTHER + ":" + MINE, MINE));
        assertEquals(OTHER + ":a/b", HomeKeyRepair.withoutService(OTHER + ":" + MINE + ":a/b", MINE));
    }

    @Test
    public void listWithoutOursIsUnchanged() {
        assertEquals(OTHER, HomeKeyRepair.withoutService(OTHER, MINE));
    }

    @Test
    public void removeThenAddRestoresOursAtEnd() {
        String removed = HomeKeyRepair.withoutService(MINE + ":" + OTHER, MINE);
        assertEquals(OTHER + ":" + MINE, HomeKeyEnable.withService(removed, MINE));
    }
}
