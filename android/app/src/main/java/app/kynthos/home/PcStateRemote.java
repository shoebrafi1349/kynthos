package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Puts the PC's copy of the TV's live state (volume, now playing; {@code GET /tv/state}) in front of any remote:
 * a phone at home reads it from the PC, and when the PC has nothing fresh (or cannot be reached) the wrapped
 * remote answers as before. Every other call goes straight through.
 */
final class PcStateRemote implements TvRemote {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-pc-tv-state");
        t.setDaemon(true);
        return t;
    });
    private final Context app;
    private final TvRemote inner;
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final long ASK_EVERY_MS = 4000;
    private volatile int[] pcVolume;
    private volatile long askedAt;

    PcStateRemote(Context context, TvRemote inner) {
        this.app = context.getApplicationContext();
        this.inner = inner;
    }

    @Override
    public void extras(Done<Status> done) {
        WORKER.execute(() -> {
            TvPlaying now = readPc();
            boolean useful = now != null && (now.volume != null || !now.title.isEmpty());
            if (!useful) {
                main.post(() -> inner.extras(done));
                return;
            }
            Status status = new Status(TvRemotes.TV_NAME, State.ON, now.volume, now.title, now.artist);
            main.post(() -> {
                if (done != null) done.done(status, null);
            });
        });
    }

    /** The PC's fresh copy, or null when it has none or cannot be reached. Remembers the volume for {@link #volume}. */
    private TvPlaying readPc() {
        try {
            KynthosConfig config = KynthosConfig.load(app);
            if (config == null) return null;
            JsonObject answer = new KynthosApi(config).tvState();
            TvPlaying now = TvState.now(answer, System.currentTimeMillis());
            pcVolume = now == null ? null : now.volume;
            return now;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public int[] volume() {
        int[] v = inner.volume();
        if (v != null) return v;
        // Ask the PC in the background (at most every few seconds) so the next read has the TV's level.
        long now = System.currentTimeMillis();
        if (now - askedAt > ASK_EVERY_MS) {
            askedAt = now;
            WORKER.execute(this::readPc);
        }
        return pcVolume;
    }

    @Override
    public boolean muted() {
        return inner.muted();
    }

    @Override
    public void status(Done<Status> done) {
        inner.status(done);
    }

    @Override
    public void sendKey(Key key, Done<Boolean> done) {
        inner.sendKey(key, done);
    }

    @Override
    public void holdKey(Key key, boolean down, Done<Boolean> done) {
        inner.holdKey(key, down, done);
    }

    @Override
    public void listApps(Done<List<TvApp>> done) {
        inner.listApps(done);
    }

    @Override
    public void openApp(TvApp app, Done<Boolean> done) {
        inner.openApp(app, done);
    }

    @Override
    public void currentTextField(Done<String> done) {
        inner.currentTextField(done);
    }
}
