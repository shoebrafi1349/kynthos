package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FailCopyTest {
    @Test
    public void error403SaysThePhoneIsNotAllowedYet() {
        FailCopy c = FailCopy.forError(403, 0, "app launch", "Elden Ring");
        assertEquals("This phone is not allowed yet", c.title);
        assertEquals(3, c.checks.size());
    }

    @Test
    public void aTimeoutOrClosedPortsSayTheLaptopDidNotAnswer() {
        assertEquals("Your PC did not answer", FailCopy.forError(-408, 0, "app launch", "x").title);
        assertEquals("Your PC did not answer", FailCopy.forError(0, 3, "video stream", "x").title);
        assertEquals("Your PC did not answer", FailCopy.forError(-1, 0, "Name resolution", "x").title);
    }

    @Test
    public void anythingElseNamesTheGame() {
        FailCopy c = FailCopy.forError(500, 0, "app launch", "Elden Ring");
        assertEquals("Elden Ring did not open", c.title);
        assertTrue(c.checks.isEmpty());
        assertEquals("The game did not open", FailCopy.forError(500, 0, "app launch", " ").title);
    }

    @Test
    public void noMessageShowsAnErrorCodeOrAPortOrADash() {
        int[] codes = {403, -408, 500};
        for (int code : codes) {
            FailCopy c = FailCopy.forError(code, 5, "video stream", "Game");
            String all = c.title + c.body + c.checks;
            assertFalse(all.contains("error"));
            assertFalse(all.contains("—"));
            assertFalse(all.matches("(?s).*\\d{4,}.*"));
        }
    }

    @Test
    public void eachFailureKindHasItsSecondButton() {
        assertEquals(FailCopy.Second.SHOW_HOW, FailCopy.forError(403, 0, "app launch", "x").second);
        assertEquals(FailCopy.Second.WAKE, FailCopy.forError(-408, 0, "app launch", "x").second);
        assertEquals(FailCopy.Second.OPEN_LAPTOP, FailCopy.forError(500, 0, "app launch", "x").second);
        assertEquals("Wake my PC", FailCopy.Second.WAKE.label);
        assertEquals("Open it on the PC", FailCopy.Second.OPEN_LAPTOP.label);
        assertEquals("Show me how", FailCopy.Second.SHOW_HOW.label);
    }
}
