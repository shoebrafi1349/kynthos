package app.kynthos.home;

import android.content.Context;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shares the TV's Family wall with the PC (round 58) so phones can read it: after every change and once when
 * the event channel starts, the whole wall (texts and picture names, never picture bytes) is PUT to the PC's
 * {@code /tv/wall}. One background thread, and only the newest wall is sent: pushes queued behind a slow one
 * collapse into a single call. Failures are logged and dropped; the next change or boot sends it again.
 */
final class WallSync {
    private static final String TAG = "WallSync";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-wall-sync");
        t.setDaemon(true);
        return t;
    });
    private static final java.util.concurrent.atomic.AtomicBoolean QUEUED = new java.util.concurrent.atomic.AtomicBoolean();

    private WallSync() {}

    /** Thumbnails of the album and the sketches ride along with the wall; a failure here never hides the wall. */
    private static void syncThumbs(Context app, KynthosApi api) {
        try {
            TvThumbs.sync(app, api);
        } catch (Exception e) {
            Log.w(TAG, "thumbnails not shared: " + e.getClass().getSimpleName());
        }
    }

    /** Sends the current wall in the background. Safe to call from any thread, as often as needed. */
    static void push(Context context) {
        Context app = context.getApplicationContext();
        if (!QUEUED.compareAndSet(false, true)) return; // a push already waiting will read the newest wall
        WORKER.execute(() -> {
            QUEUED.set(false);
            try {
                KynthosConfig config = KynthosConfig.load(app);
                if (config == null) return;
                KynthosApi api = new KynthosApi(config);
                api.tvWallPut(WallStore.sharedJson(app));
                syncThumbs(app, api);
            } catch (Exception e) {
                if (e instanceof java.io.IOException && TvRoleNotice.report(app, "tv wall", (java.io.IOException) e)) return;
                Log.w(TAG, "wall not shared: " + e.getClass().getSimpleName());
            }
        });
    }
}
