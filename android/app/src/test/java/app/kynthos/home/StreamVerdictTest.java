package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamVerdictTest {
    @Test
    public void aFastCleanStreamIsGreatWithANearlyFullRing() {
        StreamVerdict v = StreamVerdict.of(6, 0f);
        assertEquals(StreamVerdict.Word.GREAT, v.word);
        assertTrue(v.score >= 95);
    }

    @Test
    public void middlingDelayOrSomeLossIsOkay() {
        assertEquals(StreamVerdict.Word.OKAY, StreamVerdict.of(35, 0f).word);
        assertEquals(StreamVerdict.Word.OKAY, StreamVerdict.of(8, 2f).word);
    }

    @Test
    public void highDelayOrHeavyLossIsPoor() {
        assertEquals(StreamVerdict.Word.POOR, StreamVerdict.of(80, 0f).word);
        assertEquals(StreamVerdict.Word.POOR, StreamVerdict.of(10, 6f).word);
        assertTrue(StreamVerdict.of(120, 10f).score <= 5);
    }

    @Test
    public void noNumbersYetIsWaitingWithAnEmptyRing() {
        StreamVerdict v = StreamVerdict.of(-1, 0f);
        assertEquals(StreamVerdict.Word.WAITING, v.word);
        assertEquals(0, v.score);
        assertEquals("Waiting", v.label());
    }
}
