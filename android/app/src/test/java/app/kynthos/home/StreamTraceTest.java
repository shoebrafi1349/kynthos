package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StreamTraceTest {
    @Test
    public void keepsOnlyTheNewestSixtySeconds() {
        StreamTrace t = StreamTrace.EMPTY;
        for (int i = 0; i < 75; i++) t = t.with(i, 0f);
        assertEquals(StreamTrace.SECONDS, t.size());
        assertEquals(15f, t.rate().get(0), 0f);
        assertEquals(74f, t.rate().get(59), 0f);
        assertEquals(74f, t.maxRate(), 0f);
    }

    @Test
    public void addingDoesNotChangeTheOldTrace() {
        StreamTrace a = StreamTrace.EMPTY.with(5f, 1f);
        StreamTrace b = a.with(6f, 2f);
        assertEquals(1, a.size());
        assertEquals(2, b.size());
        assertEquals(2f, b.loss().get(1), 0f);
    }

    @Test
    public void theAxisHasRoomForTheTargetAndTheFastestSecond() {
        assertEquals(20f, StreamTrace.axisMax(8f, 5f), 0f);
        assertEquals(37.5f, StreamTrace.axisMax(30f, 5f), 0.001f);
        assertEquals(66f, StreamTrace.axisMax(10f, 60f), 0.001f);
    }
}
