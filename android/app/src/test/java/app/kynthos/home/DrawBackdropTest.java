package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DrawBackdropTest {
    @Test
    public void noChoiceYetSendsNoData() {
        assertNull(DrawBackdrop.clearData(null));
    }

    @Test
    public void aGameKeyTravelsAsBg() {
        assertEquals("{\"bg\":\"elden-ring\"}", DrawBackdrop.clearData("elden-ring"));
    }

    @Test
    public void noneAndEmptyBothMeanNoPicture() {
        assertEquals("{\"bg\":\"none\"}", DrawBackdrop.clearData(DrawBackdrop.NONE));
        assertEquals("{\"bg\":\"none\"}", DrawBackdrop.clearData(""));
    }

    @Test
    public void aKeyOverTheLimitFallsBackToNone() {
        StringBuilder key = new StringBuilder();
        for (int i = 0; i <= DrawBackdrop.MAX_KEY; i++) key.append('a');
        assertEquals("{\"bg\":\"none\"}", DrawBackdrop.clearData(key.toString()));
        key.setLength(DrawBackdrop.MAX_KEY);
        assertEquals("{\"bg\":\"" + key + "\"}", DrawBackdrop.clearData(key.toString()));
    }

    @Test
    public void quotesAndBackslashesAreEscaped() {
        assertEquals("{\"bg\":\"a\\\"b\\\\c\"}", DrawBackdrop.clearData("a\"b\\c"));
    }

    @Test
    public void theButtonNamesTheChoice() {
        assertEquals("Backdrop", DrawBackdrop.buttonLabel(null, null));
        assertEquals("Backdrop: none", DrawBackdrop.buttonLabel(DrawBackdrop.NONE, null));
        assertEquals("Backdrop: Elden Ring", DrawBackdrop.buttonLabel("elden-ring", "Elden Ring"));
    }
}
