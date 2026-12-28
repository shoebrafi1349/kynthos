package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

/**
 * One thread that long-polls the PC for what phones send to this TV and hands each batch to the
 * main thread. No busy loop: the PC holds an empty read for 20 s, a quick empty answer is followed
 * by a short gap, failures back off from 2 s to 60 s, a 429 waits at least 15 s, and an unpaired TV
 * looks again only every 30 s. The pairing is read afresh on every round, so a re-pair is picked up.
 */
final class TvEventsPoller {
    private static final String TAG = "TvEvents";
    private static final long UNPAIRED_WAIT_MS = 30_000;

    private final Context context;
    private final Consumer<List<TvEventsLogic.Event>> sink;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Thread thread;
    private volatile boolean stopped;

    TvEventsPoller(Context context, Consumer<List<TvEventsLogic.Event>> sink) {
        this.context = context.getApplicationContext();
        this.sink = sink;
    }

    synchronized void start() {
        if (thread != null) return;
        stopped = false;
        Thread t = new Thread(this::loop, "kynthos-tv-events");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    synchronized void stop() {
        stopped = true;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void loop() {
        TvCursors cursors = new TvCursors();
        int failures = 0;
        TvEventsApi api = null;
        String pairing = null;
        while (!stopped) {
            long wait;
            try {
                KynthosConfig config = KynthosConfig.load(context);
                if (config == null) {
                    api = null;
                    wait = UNPAIRED_WAIT_MS;
                } else {
                    String now = config.host + ":" + config.port + ":" + config.token;
                    if (!now.equals(pairing)) {
                        cursors = new TvCursors(); // another PC: its numbers mean nothing here
                        pairing = now;
                        api = null;
                    }
                    if (api == null) {
                        api = new TvEventsApi(config);
                    }
                    long started = SystemClock.elapsedRealtime();
                    List<TvEventsLogic.Event> events = api.poll(cursors);
                    failures = 0;
                    if (!events.isEmpty() && !stopped) main.post(() -> deliver(events));
                    wait = TvEventsLogic.gapAfterSuccessMs(SystemClock.elapsedRealtime() - started, events.size());
                }
            } catch (KynthosApi.ApiException e) {
                failures++;
                wait = e.status == 429 ? TvEventsLogic.tooManyBackoffMs(failures) : TvEventsLogic.backoffMs(failures);
                if (e.status == 401 || e.status == 403) wait = Math.max(wait, UNPAIRED_WAIT_MS);
                TvRoleNotice.report(context, "tv events", e);
            } catch (IOException e) {
                failures++;
                wait = TvEventsLogic.backoffMs(failures);
            } catch (RuntimeException e) {
                failures++;
                wait = TvEventsLogic.backoffMs(failures);
                Log.w(TAG, "poll failed: " + e.getClass().getSimpleName());
            }
            if (wait > 0 && !sleep(wait)) return;
        }
    }

    private void deliver(List<TvEventsLogic.Event> events) {
        if (stopped) return;
        try {
            sink.accept(events);
        } catch (RuntimeException e) {
            // Never let one bad event take the accessibility service down.
            Log.w(TAG, "show failed: " + e.getClass().getSimpleName());
        }
    }

    private boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return !stopped;
        } catch (InterruptedException e) {
            return false;
        }
    }
}
