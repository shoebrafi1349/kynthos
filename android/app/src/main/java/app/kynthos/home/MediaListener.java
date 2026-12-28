package app.kynthos.home;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lets Kynthos see which music is playing on the TV. Android only hands out the media
 * sessions to an enabled notification listener, so this service does nothing but watch
 * the sessions and push the chosen one into {@link Store}. The service has no
 * notifications of its own.
 */
public class MediaListener extends NotificationListenerService {

    /** What the Now Playing row shows. Immutable; a new one replaces the old on every change. */
    static final class Snapshot {
        final String pkg;
        final String appName;
        final String title;
        final String artist;
        final String album;
        final Bitmap cover;
        final String artUri;
        final boolean playing;
        final long lastPos;
        final long updateElapsed;
        final float speed;
        final long duration;
        final MediaController controller;

        Snapshot(String pkg, String appName, String title, String artist, String album, Bitmap cover,
                 String artUri, boolean playing, long lastPos, long updateElapsed, float speed,
                 long duration, MediaController controller) {
            this.pkg = pkg;
            this.appName = appName;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.cover = cover;
            this.artUri = artUri;
            this.playing = playing;
            this.lastPos = lastPos;
            this.updateElapsed = updateElapsed;
            this.speed = speed;
            this.duration = duration;
            this.controller = controller;
        }

        long position() {
            return MediaLogic.interpolate(lastPos, updateElapsed, SystemClock.elapsedRealtime(), speed, playing, duration);
        }

        Snapshot withCover(Bitmap b) {
            return new Snapshot(pkg, appName, title, artist, album, b, artUri, playing, lastPos,
                    updateElapsed, speed, duration, controller);
        }
    }

    /** In-process store of the current snapshot. Reads and listeners run on the main thread. */
    static final class Store {
        interface Listener {
            void onChanged();
        }

        private static final Handler MAIN = new Handler(Looper.getMainLooper());
        private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
        private static volatile Snapshot current;
        private static volatile boolean connected;

        private Store() {}

        static Snapshot current() {
            return current;
        }

        /** True while Android has the listener connected (the notification access is on). */
        static boolean isConnected() {
            return connected;
        }

        static void add(Listener l) {
            if (!LISTENERS.contains(l)) LISTENERS.add(l);
        }

        static void remove(Listener l) {
            LISTENERS.remove(l);
        }

        static void publish(Snapshot s, boolean nowConnected) {
            current = s;
            connected = nowConnected;
            MAIN.post(() -> {
                for (Listener l : LISTENERS) l.onChanged();
            });
        }

        /** Whether the user has switched Kynthos on in Notification access (works before the service connects). */
        static boolean hasAccess(Context c) {
            String flat = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            return MediaLogic.isListenerEnabled(flat, c.getPackageName());
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaSessionManager manager;
    private ComponentName me;
    private final List<MediaController> watched = new ArrayList<>();
    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            refresh();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            refresh();
        }

        @Override
        public void onSessionDestroyed() {
            refresh();
        }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = controllers -> {
        rewatch(controllers);
        refresh();
    };

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        me = new ComponentName(this, MediaListener.class);
        manager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
        try {
            manager.addOnActiveSessionsChangedListener(sessionsChanged, me, main);
            rewatch(manager.getActiveSessions(me));
            refresh();
        } catch (SecurityException e) {
            // Access was switched off between the connect and now.
            Store.publish(null, false);
        }
    }

    @Override
    public void onListenerDisconnected() {
        unwatchAll();
        if (manager != null) {
            try {
                manager.removeOnActiveSessionsChangedListener(sessionsChanged);
            } catch (RuntimeException ignored) {
                // Already gone.
            }
        }
        Store.publish(null, false);
        super.onListenerDisconnected();
    }

    @Override
    public void onDestroy() {
        unwatchAll();
        Store.publish(null, false);
        super.onDestroy();
    }

    private void unwatchAll() {
        for (MediaController c : watched) c.unregisterCallback(callback);
        watched.clear();
    }

    private void rewatch(List<MediaController> controllers) {
        unwatchAll();
        if (controllers == null) return;
        for (MediaController c : controllers) {
            c.registerCallback(callback, main);
            watched.add(c);
        }
    }

    /** Picks the session to show and publishes it. */
    private void refresh() {
        List<MediaController> list;
        try {
            list = manager.getActiveSessions(me);
        } catch (SecurityException e) {
            Store.publish(null, false);
            return;
        }
        List<MediaLogic.Candidate> candidates = new ArrayList<>();
        for (MediaController c : list) {
            PlaybackState ps = c.getPlaybackState();
            candidates.add(new MediaLogic.Candidate(c.getPackageName(), ps == null ? PlaybackState.STATE_NONE : ps.getState()));
        }
        int i = MediaLogic.chooseSession(candidates, getPackageName());
        if (i < 0) {
            Store.publish(null, true);
            return;
        }
        Snapshot s = snapshotOf(list.get(i));
        Snapshot before = Store.current();
        // Keep the cover we already loaded when only the position or state changed.
        if (before != null && s.cover == null && before.pkg.equals(s.pkg) && same(before.title, s.title) && same(before.artUri, s.artUri)) {
            s = s.withCover(before.cover);
        }
        Store.publish(s, true);
        if (s.cover == null && s.artUri != null) loadArt(s);
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private Snapshot snapshotOf(MediaController c) {
        MediaMetadata m = c.getMetadata();
        PlaybackState ps = c.getPlaybackState();
        String title = text(m, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
        String artist = text(m, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        String album = text(m, MediaMetadata.METADATA_KEY_ALBUM, null);
        Bitmap cover = null;
        String uri = null;
        if (m != null) {
            cover = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (cover == null) cover = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (cover == null) cover = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            uri = text(m, MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_ART_URI);
            if (uri == null) uri = text(m, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, null);
        }
        long duration = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        int state = ps == null ? PlaybackState.STATE_NONE : ps.getState();
        long pos = ps == null ? 0 : ps.getPosition();
        long upd = ps == null ? SystemClock.elapsedRealtime() : ps.getLastPositionUpdateTime();
        float speed = ps == null ? 1f : ps.getPlaybackSpeed();
        return new Snapshot(c.getPackageName(), appName(c.getPackageName()), title, artist, album, cover, uri,
                MediaLogic.isPlaying(state), pos, upd, speed, duration, c);
    }

    private static String text(MediaMetadata m, String key, String alt) {
        if (m == null) return null;
        CharSequence s = m.getText(key);
        if ((s == null || s.length() == 0) && alt != null) s = m.getText(alt);
        return s == null || s.length() == 0 ? null : s.toString();
    }

    private String appName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return pkg;
        }
    }

    /** A cover that failed is asked for again only after this long (a Wi-Fi blip must not hide it for the session). */
    private static final long ART_RETRY_MS = 30_000;

    private volatile String lastArtFailed;
    private volatile long lastArtFailedAt;
    private volatile String artInFlight;

    /**
     * Best effort, always off the main thread: a cover given as a content or file address is read
     * from the device; one given as a web address (Spotify) is downloaded by MediaArt.
     */
    private void loadArt(Snapshot wanted) {
        final String uri = wanted.artUri;
        String scheme = Uri.parse(uri).getScheme();
        final boolean local = ContentResolver.SCHEME_CONTENT.equals(scheme) || ContentResolver.SCHEME_FILE.equals(scheme);
        if (!local && !MediaArt.isWebArt(uri)) return;
        // An address that just failed is not asked again (refresh() runs on every position change).
        boolean failedRecently = uri.equals(lastArtFailed)
                && android.os.SystemClock.elapsedRealtime() - lastArtFailedAt < ART_RETRY_MS;
        if (failedRecently || uri.equals(artInFlight)) return;
        artInFlight = uri;
        new Thread(() -> {
            Bitmap b = null;
            if (!local) {
                b = MediaArt.fetch(uri);
            } else {
                try (InputStream in = getContentResolver().openInputStream(Uri.parse(uri))) {
                    if (in != null) b = BitmapFactory.decodeStream(in);
                } catch (Exception ignored) {
                    // No cover; the row shows its plain tile.
                }
            }
            final Bitmap got = b;
            // Only clear our own marker: a newer cover may already be loading.
            if (uri.equals(artInFlight)) artInFlight = null;
            if (got == null) {
                lastArtFailed = uri;
                lastArtFailedAt = android.os.SystemClock.elapsedRealtime();
                return;
            }
            main.post(() -> {
                Snapshot now = Store.current();
                if (now != null && now.cover == null && uri.equals(now.artUri)) Store.publish(now.withCover(got), true);
            });
        }, "kynthos-media-art").start();
    }
}
