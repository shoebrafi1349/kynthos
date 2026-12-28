package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PcAccessTest {
    @Test
    public void onlyAClearPlayerAnswerHidesTheTools() {
        assertTrue(PcAccess.saysPlayOnly("player"));
        assertFalse(PcAccess.saysPlayOnly("full"));
        assertFalse(PcAccess.saysPlayOnly(null));
        assertFalse(PcAccess.saysPlayOnly(""));
    }

    @Test
    public void theStateLineSaysWhyToolsAreMissing() {
        assertEquals("on, ready", PcAccess.stateLine(true, false));
        assertEquals("on, ready. This phone can only play.", PcAccess.stateLine(true, true));
        assertEquals("on, the streaming host is not answering", PcAccess.stateLine(false, true));
    }
}
