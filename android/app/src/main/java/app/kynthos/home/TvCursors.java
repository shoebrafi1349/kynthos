package app.kynthos.home;

import java.io.IOException;
import java.util.List;

/**
 * The event cursor of the TV's poller: the number of the last event the PC delivered. Reset only when the
 * pairing changes.
 */
final class TvCursors {
    private long pc;

    /** One poll of the PC; {@code after} is the cursor. */
    interface Fetch {
        List<TvEventsLogic.Event> get(long after) throws IOException;
    }

    synchronized long pc() {
        return pc;
    }

    /** Polls the PC from the cursor and moves the cursor past what came back. */
    List<TvEventsLogic.Event> poll(Fetch fetch) throws IOException {
        long after = pc();
        List<TvEventsLogic.Event> events = fetch.get(after);
        synchronized (this) {
            pc = TvEventsLogic.nextCursor(pc, events);
        }
        return events;
    }
}
