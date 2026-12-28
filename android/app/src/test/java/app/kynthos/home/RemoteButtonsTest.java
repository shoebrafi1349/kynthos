package app.kynthos.home;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RemoteButtonsTest {
    @Test
    public void youTubeButtonIsLinuxBrightnessMin() {
        assertTrue(RemoteButtons.isYouTubeButton(592));
    }

    @Test
    public void otherButtonsAreNotTheYouTubeButton() {
        assertFalse(RemoteButtons.isYouTubeButton(0));
        assertFalse(RemoteButtons.isYouTubeButton(240));
        assertFalse(RemoteButtons.isYouTubeButton(439));
    }

    @Test
    public void theInputButtonIsKeyTvInputOrScanCode383() {
        assertTrue(RemoteButtons.isInputButton(178, 0));
        assertTrue(RemoteButtons.isInputButton(0, 383));
        assertTrue(RemoteButtons.isInputButton(178, 383));
        assertFalse(RemoteButtons.isInputButton(0, 240));
        assertFalse(RemoteButtons.isInputButton(66, 28));
        assertFalse(RemoteButtons.isInputButton(0, 0));
    }

    @Test
    public void aPressIsOwnedByTheFirstHandlerThatClaimsIt() {
        RemoteButtons.Claim claim = new RemoteButtons.Claim();
        assertTrue(claim.claim(1000, "service"));
        assertFalse(claim.claim(1000, "launcher"));
        assertTrue(claim.claim(1000, "service"));
        assertTrue(claim.claim(2000, "launcher"));
        assertFalse(claim.claim(2000, "service"));
    }

    @Test
    public void aHoldIsLongerThanAQuickPress() {
        assertTrue(RemoteButtons.INPUT_HOLD_MS >= 500);
    }
}
