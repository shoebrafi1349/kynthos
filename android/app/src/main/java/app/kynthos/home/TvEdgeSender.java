package app.kynthos.home;

import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * On the TV: when an arrow could not move the focus (the end of a row), tell the phone through the PC
 * (POST /tv/edge) so its remote can bump. Fire and forget, one at a time, at most one every 150 ms, and
 * silent when the TV is not paired: it never slows a key press.
 */
final class TvEdgeSender {
    private static final long MIN_GAP_MS = 150;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-tv-edge");
        t.setDaemon(true);
        return t;
    });
    private static volatile long last;

    private TvEdgeSender() {}

    static void send(Context c, int keyCode) {
        String dir = RemoteEdgeLogic.nameOfKey(keyCode);
        long now = android.os.SystemClock.uptimeMillis();
        if (dir == null || now - last < MIN_GAP_MS) return;
        last = now;
        Context app = c.getApplicationContext();
        WORKER.execute(() -> {
            try {
                KynthosConfig config = KynthosConfig.load(app);
                if (config != null) new KynthosApi(config).tvEdge(dir);
            } catch (Exception ignored) {
                // The bump is a nicety; a PC that is away is fine.
            }
        });
    }
}