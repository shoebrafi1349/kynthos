package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WakeRuleTest {
    private static final String SAY = "This PC can't be woken from the phone. Keep it awake or switch it on yourself.";

    @Test
    public void savedCanWakeIsTrueFalseOrUnknown() {
        assertEquals(Boolean.TRUE, KynthosWake.parseCanWake("true"));
        assertEquals(Boolean.FALSE, KynthosWake.parseCanWake("false"));
        assertNull(KynthosWake.parseCanWake(null));
        assertNull(KynthosWake.parseCanWake("maybe"));
    }

    @Test
    public void cannotWakeBeatsEveryOtherWakeAnswer() {
        assertEquals(KynthosPcState.WakeAction.CANNOT, KynthosPcState.wakeAction(false, true, true, true));
        assertEquals(KynthosPcState.WakeAction.CANNOT, KynthosPcState.wakeAction(false, false, false, true));
        assertEquals(KynthosPcState.WakeAction.NONE, KynthosPcState.wakeAction(true, true, true, true));
        assertEquals(SAY, KynthosPcState.wakeRefusal(KynthosPcState.WakeAction.CANNOT));
    }

    @Test
    public void unknownBehavesAsToday() {
        assertEquals(KynthosPcState.WakeAction.WAKE, KynthosPcState.wakeAction(false, true, true, false));
        assertEquals(KynthosPcState.WakeAction.AWAY, KynthosPcState.wakeAction(false, true, false, false));
        assertEquals(KynthosPcState.WakeAction.NO_ADDRESS, KynthosPcState.wakeAction(false, false, true, false));
    }

    @Test
    public void pagesAndCardsSayItInsteadOfOfferingWake() {
        KynthosPcState.Page p = KynthosPcState.libraryUnreachable(true, false, true);
        assertEquals(SAY, p.body);
        KynthosPcState.Card c = KynthosPcState.homeCard(true, "", false, true);
        assertTrue(c.line.contains(SAY));
        assertFalse(c.act == KynthosPcState.Act.WAKE);
        assertTrue(OfflinePages.pcPage(PcActivity.POWER, false, true).body.contains(SAY));
        assertEquals(KynthosPcState.Act.WAKE, KynthosPcState.homeCard(true, "", false, false).act);
    }
}
