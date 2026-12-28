package app.kynthos.home;

import android.os.Handler;
import android.os.Looper;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sends the drawing board's batches to the TV in order on one background thread. When a call fails it stops
 * sending and reports it (the strokes stay on the phone); {@link #resend} clears the TV's board and sends the
 * whole drawing again. A slow call (over 400 ms) is reported so the screen can say so.
 */
final class DrawSender {
    enum State { READY, LIVE, SLOW, PAUSED }

    interface Listener {
        /** On the main thread. {@code problem} is plain words when the state is PAUSED, else null. */
        void onState(State state, String problem);
    }

    /** Over this long for one call counts as slow (round-22, frame 4). */
    private static final long SLOW_MS = 400;
    /** More waiting than this means the link cannot keep up: stop and let the person retry. */
    private static final int MAX_WAITING = 40;
    /** Gap between batches when sending a whole drawing again, under the PC's 30 a second. */
    private static final long RESEND_GAP_MS = 40;

    private final KynthosApi api;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicInteger waiting = new AtomicInteger();
    private volatile boolean paused;
    private volatile State shown = State.READY;
    private volatile String backdrop;

    DrawSender(KynthosApi api, Listener listener) {
        this.api = api;
        this.listener = listener;
    }

    boolean isPaused() {
        return paused;
    }

    /** The backdrop every board.clear carries from now on (DrawBackdrop); {@link #resend} puts it on the TV. */
    void setBackdrop(String choice) {
        backdrop = choice;
    }

    /** One live batch. Dropped while paused: the stroke is kept and goes out with {@link #resend}. */
    void stroke(String json) {
        if (paused) return;
        if (waiting.get() >= MAX_WAITING) {
            pause("The connection is too slow. Your drawing is kept here. Tap Retry.");
            return;
        }
        waiting.incrementAndGet();
        worker.execute(() -> {
            try {
                if (!paused) post(TvEvent.BOARD_STROKE, json);
            } finally {
                waiting.decrementAndGet();
            }
        });
    }

    /** Wipes the TV's board (nothing is sent while paused; Retry sends the real picture). */
    void clear() {
        if (paused) return;
        worker.execute(() -> {
            if (!paused) post(TvEvent.BOARD_CLEAR, DrawBackdrop.clearData(backdrop));
        });
    }

    /** Tells the TV the board is closed. Tried once, even when paused. */
    void close() {
        worker.execute(() -> {
            try {
                api.tvEvent(TvEvent.BOARD_CLOSE, null);
            } catch (Exception ignored) {
                // The TV closes the board by itself when strokes stop; nothing to tell the person.
            }
            worker.shutdown();
        });
    }

    /**
     * Round 53, "When I send": the TV gets the whole drawing at once (its board cleared with the chosen
     * background, every batch, then board.close so the TV keeps it as its newest sketch). Also used to show an
     * old sketch from the phone's history again. {@code done} runs on the main thread with true when all went.
     */
    void sendWhole(List<String> batches, Runnable whenSent) {
        paused = false;
        worker.execute(() -> {
            if (!post(TvEvent.BOARD_CLEAR, DrawBackdrop.clearData(backdrop == null ? DrawBackdrop.NONE : backdrop))) return;
            for (String batch : batches) {
                if (paused || !post(TvEvent.BOARD_STROKE, batch)) return;
                try {
                    Thread.sleep(RESEND_GAP_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (!post(TvEvent.BOARD_CLOSE, null)) return;
            if (whenSent != null) main.post(whenSent);
        });
    }

    /** Ends a Live drawing without leaving the screen: the TV saves it as its newest sketch. */
    void finish() {
        worker.execute(() -> {
            if (!paused) post(TvEvent.BOARD_CLOSE, null);
        });
    }

    /** Round 53: show or hide the Family home's sketch, with its timer ({@link SketchShow#toJson}). */
    void visibility(SketchShow show, Runnable whenSent) {
        worker.execute(() -> {
            if (post(TvEvent.BOARD_VISIBILITY, show.toJson()) && whenSent != null) main.post(whenSent);
        });
    }

    /** Lets the worker thread end once anything queued has gone (a screen that never sends board.close). */
    void shutdown() {
        worker.shutdown();
    }

    /** Clears the TV's board and sends every stroke again, then goes on live. */
    void resend(List<DrawStroke> strokes) {
        paused = false;
        worker.execute(() -> {
            if (!post(TvEvent.BOARD_CLEAR, DrawBackdrop.clearData(backdrop))) return;
            for (DrawStroke s : strokes) {
                for (String batch : DrawStroke.allBatches(s)) {
                    if (paused || !post(TvEvent.BOARD_STROKE, batch)) return;
                    try {
                        Thread.sleep(RESEND_GAP_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        });
    }

    private boolean post(String kind, String json) {
        long start = System.nanoTime();
        try {
            api.tvEvent(kind, json);
        } catch (Exception e) {
            pause(TvEvents.problem(e));
            return false;
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        report(ms > SLOW_MS ? State.SLOW : State.LIVE, null);
        return true;
    }

    private void pause(String problem) {
        paused = true;
        report(State.PAUSED, problem);
    }

    private void report(State state, String problem) {
        if (state == shown && state != State.PAUSED) return;
        shown = state;
        main.post(() -> listener.onState(state, problem));
    }
}
