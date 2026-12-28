package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HomeKeyGuideTest {
    @Test
    public void guideShowsOnlyWhenServiceIsOffAndRestrictedSettingsBlock() {
        assertTrue(HomeKeyGuide.needed(false, false));
        assertFalse(HomeKeyGuide.needed(true, false));
        assertFalse(HomeKeyGuide.needed(false, true));
        assertFalse(HomeKeyGuide.needed(true, true));
    }
}
