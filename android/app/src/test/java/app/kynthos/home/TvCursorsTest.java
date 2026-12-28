package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/** The TV poller keeps one cursor, the PC's. */
public class TvCursorsTest {
    private static List<TvEventsLogic.Event> events(long... ids) {
        List<TvEventsLogic.Event> out = new ArrayList<>();
        for (long id : ids) out.add(new TvEventsLogic.Event(id, "message.show", null));
        return out;
    }

    @Test
    public void theCursorMovesPastWhatTheAnswerHolds() throws IOException {
        TvCursors c = new TvCursors();
        List<Long> asked = new ArrayList<>();
        c.poll(after -> {
            asked.add(after);
            return events(38, 40);
        });
        c.poll(after -> {
            asked.add(after);
            return events(41);
        });
        assertEquals(java.util.Arrays.asList(0L, 40L), asked);
        assertEquals(41, c.pc());
    }

    @Test
    public void aFailedPollMovesNoCursor() {
        TvCursors c = new TvCursors();
        try {
            c.poll(after -> {
                throw new KynthosApi.ApiException(401, "no");
            });
        } catch (IOException expected) {
            // thrown as it is
        }
        assertEquals(0, c.pc());
    }
}
