package app.kynthos.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.util.Log;

import com.google.gson.JsonParser;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Shares the TV's live state with the PC so phones at home can read it ({@code PUT /tv/state}): after a volume
 * change, a new track or another screen, and every {@link TvState#KEEPALIVE_MS} while the TV is on. Failures
 * are logged and dropped (the next change or tick sends it again).
 */
final class TvStateSync implements MediaListener.Store.Listener {
    private static final String TAG = "TvStateSync";
    private static final String VOLUME_ACTION = "android.media.VOLUME_CHANGED_ACTION";
    private static TvStateSync running;
    private static volatile String screen = "";
    private static volatile String screenPkg = "";

    private final Context app;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "kynthos-tv-state");
        t.setDaemon(true);
        return t;
    });
    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            push();
        }
    };
    private String lastJson;
    private long lastAt;

    private TvStateSync(Context context) {
        this.app = context.getApplicationContext();
    }

    /** Starts sharing (once); safe to call again. */
    static synchronized void start(Context context) {
        if (running != null) return;
        TvStateSync s = new TvStateSync(context);
        running = s;
        MediaListener.Store.add(s);
        try {
            s.app.registerReceiver(s.volumeReceiver, new IntentFilter(VOLUME_ACTION));
        } catch (RuntimeException e) {
            Log.w(TAG, "volume changes not watched: " + e.getClass().getSimpleName());
        }
        s.worker.scheduleWithFixedDelay(s::send, 0, 15, TimeUnit.SECONDS);
    }

    static synchronized void stop() {
        TvStateSync s = running;
        running = null;
        if (s == null) return;
        MediaListener.Store.remove(s);
        try {
            s.app.unregisterReceiver(s.volumeReceiver);
        } catch (RuntimeException ignored) {
            // not registered
        }
        s.worker.shutdownNow();
    }

    /** What showed before the screensaver started, put back when it stops; null while no screensaver is up. */
    private static volatile String[] beforeSaver;

    /** The Kynthos screensaver started: report it, and remember what was on screen under it. */
    static synchronized void enterScreensaver(String pkg) {
        if (beforeSaver == null) beforeSaver = new String[]{screen, screenPkg};
        apply(SCREENSAVER, pkg);
    }

    /** The screensaver stopped: report what is under it again (the next window event corrects it if that moved). */
    static synchronized void leaveScreensaver() {
        String[] was = beforeSaver;
        beforeSaver = null;
        if (was != null) apply(was[0], was[1]);
    }

    /** The screen the TV shows changed (an app came to the front); {@code label} is its name. */
    static void noteScreen(String label, String pkg) {
        // While the screensaver is up, window events (its own window, the home behind it) must not rename it.
        if (beforeSaver != null) return;
        apply(label, pkg);
    }

    private static void apply(String label, String pkg) {
        String next = label == null ? "" : label;
        String nextPkg = pkg == null ? "" : pkg;
        if (next.equals(screen) && nextPkg.equals(screenPkg)) return;
        screen = next;
        screenPkg = nextPkg;
        TvStateSync s = running;
        if (s != null) TvAppIcons.noteApp(s.app, nextPkg);
        if (s != null) {
            s.push();
            WallSync.push(s.app); // the wall snapshot carries the screen name too (tv.screen)
        }
    }

    /** The name of what the TV shows now ("Family home", an app's label), or "" before it is known. */
    static String screen() {
        return screen;
    }

    /** The package of what the TV shows now ("" before it is known); sent with the wall as {@code tv.screenPkg}. */
    static String screenPkg() {
        return screenPkg;
    }

    /** Something the state carries changed outside a media or volume event (the input, HDMI 1's name): send now. */
    static void refresh() {
        TvStateSync s = running;
        if (s != null) s.push();
    }

    /** The screen name sent while the Kynthos screensaver is showing. */
    static final String SCREENSAVER = "Screensaver";

    /** The name to show for a package: "Family home" for Kynthos itself, else the app's label (or the package). */
    static String labelFor(Context c, String pkg) {
        if (pkg.equals(c.getPackageName())) return "Family home";
        try {
            PackageManager pm = c.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    @Override
    public void onChanged() {
        push();
    }

    private void push() {
        try {
            worker.execute(this::send);
        } catch (RuntimeException ignored) {
            // stopped
        }
    }

    private void send() {
        try {
            KynthosConfig config = KynthosConfig.load(app);
            if (config == null) return;
            MediaListener.Snapshot song = MediaListener.Store.current();
            String json = TvState.build(volume(), song == null ? "" : song.title,
                    song == null ? "" : song.artist, screen,
                    TvInputLogic.stateValue(TvInput.onHdmi()), TvInput.name(app)).toString();
            long now = System.currentTimeMillis();
            if (!TvState.shouldSend(lastJson, lastAt, json, now)) return;
            new KynthosApi(config).tvStatePut(JsonParser.parseString(json).getAsJsonObject());
            lastJson = json;
            lastAt = now;
        } catch (Exception e) {
            if (e instanceof java.io.IOException && TvRoleNotice.report(app, "tv state", (java.io.IOException) e)) return;
            Log.w(TAG, "state not shared: " + e.getClass().getSimpleName());
        }
    }

    private int[] volume() {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return null;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            return max <= 0 ? null : new int[]{am.getStreamVolume(AudioManager.STREAM_MUSIC), max};
        } catch (RuntimeException e) {
            return null;
        }
    }
}
