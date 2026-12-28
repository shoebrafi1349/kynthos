package app.kynthos.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * {@link TvRemote} for the Sharp Google TV, spoken straight from the phone over the home
 * network with the TV's own remote protocol (see {@link GoogleRemoteLink} and
 * {@link GoogleRemotePairing}). Work runs one call at a time on a background thread and the
 * answers come back on the main thread. Several screens can hold their own instance; they all
 * share one connection.
 */
final class GoogleRemote implements TvRemote {
    /** No built-in TV address: it comes from pairing or discovery (an address saved earlier is kept). */
    static final String DEFAULT_HOST = "";
    private static final String PREFS = "kynthos_phone";
    private static final String KEY_HOST = "tv_remote_host";
    private static final String KEY_NAME = "tv_remote_name";
    static final String UNREACHABLE = "Can't reach the TV. Make sure it is on and on the home Wi-Fi.";
    static final String PAIR_AGAIN = "The TV does not know this phone any more. Set the remote up again.";

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kynthos-tv-remote-io");
        t.setDaemon(true);
        return t;
    });
    private static GoogleRemoteLink sharedLink;

    private final Context app;
    private final GoogleRemoteIdentity identity;
    private final GoogleRemoteLink link;
    private final Handler main = new Handler(Looper.getMainLooper());

    GoogleRemote(Context context) {
        app = context.getApplicationContext();
        identity = GoogleRemoteIdentity.of(app);
        link = link(identity);
    }

    private static synchronized GoogleRemoteLink link(GoogleRemoteIdentity identity) {
        if (sharedLink == null) sharedLink = new GoogleRemoteLink(identity);
        return sharedLink;
    }

    static String host(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HOST, DEFAULT_HOST);
    }

    /** The paired TV's name, or "Your TV" when it was paired before names were kept. */
    static String name(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_NAME, "Your TV");
    }

    /** Keeps the TV that was just paired. Only after a pairing, so a saved address always means a paired TV. */
    static void setTv(Context c, String host, String name) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_HOST, host.trim()).putString(KEY_NAME, name).apply();
    }

    boolean isSetUp() {
        return identity.isPaired();
    }

    /** One piece of work that may fail with a sentence for the person. */
    private interface Job<T> {
        T run() throws IOException;
    }

    private <T> void async(Done<T> done, Job<T> job) {
        IO.execute(() -> {
            T result = null;
            String problem = null;
            try {
                result = job.run();
            } catch (GoogleRemoteLink.PairingNeeded e) {
                problem = identity.isPaired() ? PAIR_AGAIN : TvRemotes.NOT_SET_UP;
            } catch (IOException e) {
                problem = UNREACHABLE;
            }
            T r = result;
            String p = problem;
            if (done != null) main.post(() -> done.done(r, p));
        });
    }

    /** Connects (and once more if the first try hit a connection that had gone stale). */
    private void connected() throws IOException {
        if (!identity.isPaired()) throw new GoogleRemoteLink.PairingNeeded(TvRemotes.NOT_SET_UP, null);
        String host = host(app);
        if (host.isEmpty()) throw new IOException("No TV address is saved yet");
        try {
            link.connect(host);
        } catch (GoogleRemoteLink.PairingNeeded e) {
            throw e;
        } catch (IOException first) {
            link.close();
            link.connect(host);
        }
    }

    @Override
    public void status(Done<Status> done) {
        IO.execute(() -> {
            State state;
            if (!identity.isPaired()) {
                state = State.UNKNOWN;
            } else {
                try {
                    connected();
                    state = link.isOn() ? State.ON : State.OFF;
                } catch (GoogleRemoteLink.PairingNeeded e) {
                    state = State.UNKNOWN;
                } catch (IOException e) {
                    state = State.UNREACHABLE;
                }
            }
            Status status = new Status(TvRemotes.TV_NAME, state);
            if (done != null) main.post(() -> done.done(status, null));
        });
    }

    @Override
    public void sendKey(Key key, Done<Boolean> done) {
        async(done, () -> {
            connected();
            sendOrRetry(() -> link.sendKey(GoogleRemoteKeys.code(key)));
            return Boolean.TRUE;
        });
    }

    @Override
    public void holdKey(Key key, boolean down, Done<Boolean> done) {
        async(done, () -> {
            connected();
            sendOrRetry(() -> link.sendKeyHold(GoogleRemoteKeys.code(key), down));
            return Boolean.TRUE;
        });
    }

    @Override
    public void listApps(Done<List<TvApp>> done) {
        // The protocol can open an app by link but cannot list what is installed.
        async(done, () -> {
            if (!identity.isPaired()) throw new GoogleRemoteLink.PairingNeeded(TvRemotes.NOT_SET_UP, null);
            return GoogleRemoteKeys.knownApps();
        });
    }

    @Override
    public void openApp(TvApp app, Done<Boolean> done) {
        async(done, () -> {
            connected();
            sendOrRetry(() -> link.launch(GoogleRemoteKeys.appLink(app.id)));
            return Boolean.TRUE;
        });
    }

    @Override
    public int[] volume() {
        GoogleRemoteMessages.Volume v = link.volume();
        return v == null ? null : new int[]{v.level, v.max};
    }

    @Override
    public boolean muted() {
        GoogleRemoteMessages.Volume v = link.volume();
        return v != null && v.muted;
    }

    @Override
    public void currentTextField(Done<String> done) {
        // Returns the TV's open field if reported, or null when none is open.
        if (done != null) main.post(() -> done.done(null, null));
    }

    private interface Send {
        void send() throws IOException;
    }

    /** A write on a connection the TV dropped quietly fails once; reconnect and send again. */
    private void sendOrRetry(Send s) throws IOException {
        try {
            s.send();
        } catch (IOException first) {
            link.close();
            connected();
            s.send();
        }
    }

    /** The pairing screen's way to drop the old connection after a new pairing. */
    void reset() {
        IO.execute(link::close);
    }
}
