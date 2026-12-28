package app.kynthos.home;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import okhttp3.Call;

/**
 * "Stay connected" (Settings): while on, Kynthos keeps the
 * PC's live event stream open in a foreground service, so
 * PC alerts arrive the moment they happen instead of at the hourly
 * check. Reconnects with a growing pause when the stream drops (no network,
 * Tailscale off, PC asleep); a silent dead link is caught by the read timeout.
 * Widgets redraw the moment the PC reports a stream change (session::changed);
 * a check every 30 s of what is streaming stays as the fallback.
 */
public class StayConnected extends Service {
    private static final String PREFS = "kynthos_alerts";
    private static final String KEY_ON = "stay_connected";
    private static final String CHANNEL_LINK = "kynthos_link";
    private static final int NOTIFICATION_ID = 4711;
    /** The PC sends a keep-alive every 15 s; four missed means the link is dead. */
    private static final int READ_TIMEOUT_S = 60;
    private static final long RETRY_MIN_MS = 5_000;
    private static final long RETRY_MAX_MS = 5 * 60_000;
    /** How often the streaming state is checked, so widgets follow a stream starting or ending. */
    private static final long SESSION_EVERY_MS = 30_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Call stream;
    private long retryMs = RETRY_MIN_MS;
    private boolean stopped;
    /** The app streaming at the last check ("" for nothing, null before the first answer). */
    private String lastSession;
    private final Runnable sessionTick = new Runnable() {
        @Override
        public void run() {
            checkSession();
            handler.postDelayed(this, SESSION_EVERY_MS);
        }
    };

    static boolean isOn(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false);
    }

    /** Turns Stay connected on or off, and starts or stops the service to match. */
    static void setOn(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply();
        Intent i = new Intent(c, StayConnected.class);
        if (on) ContextCompat.startForegroundService(c, i);
        else c.stopService(i);
    }

    /** After a reboot or an app update, when the switch was left on. */
    static void restoreIfOn(Context c) {
        if (isOn(c) && !OnlyTv.isOn(c)) ContextCompat.startForegroundService(c, new Intent(c, StayConnected.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        KynthosAlerts.createChannels(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_LINK, "Stay connected", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, KynthosActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        android.app.Notification n = new NotificationCompat.Builder(this, CHANNEL_LINK)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle("Connected to your PC")
                .setContentText("Instant alerts from your PC")
                .setContentIntent(open)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        if (stream == null) connect();
        handler.removeCallbacks(sessionTick);
        handler.post(sessionTick);
        return START_STICKY;
    }

    private void connect() {
        if (stopped) return;
        // In-use PC on purpose: the stay-connected service has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            stopSelf();
            return;
        }
        KynthosApi api = new KynthosApi(config);
        // Whatever happened while disconnected comes from the feed first.
        new Thread(() -> {
            try {
                KynthosAlerts.catchUp(this, api);
            } catch (Exception ignored) {
                // The PC is not reachable yet; the stream below retries.
            }
        }, "kynthos-catch-up").start();
        stream = api.openEvents((event, data) -> {
            retryMs = RETRY_MIN_MS; // a live stream resets the backoff
            KynthosAlerts.handle(this, event, data);
            if ("session::changed".equals(event)) {
                // At once; the 30 s check stays as the fallback (and for PCs without the event).
                handler.post(() -> Widgets.refreshAll(this));
            }
        }, () -> handler.post(this::reconnectLater), READ_TIMEOUT_S);
    }

    /** When what streams changes (started, ended, moved device), the widgets redraw (LIVE, Resume). */
    private void checkSession() {
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) return;
        KynthosApi api = KynthosApi.quick(config);
        new Thread(() -> {
            String now;
            try {
                KynthosApi.CurrentSession s = api.session();
                now = s == null ? "" : s.app_uuid + "|" + s.device + "|" + Widgets.connected(s);
            } catch (Exception e) {
                return; // out of reach: nothing to compare
            }
            handler.post(() -> {
                boolean changed = lastSession != null && !lastSession.equals(now);
                lastSession = now;
                if (changed) Widgets.refreshAll(this);
            });
        }, "kynthos-session").start();
    }

    private void reconnectLater() {
        stream = null;
        if (stopped) return;
        handler.postDelayed(this::connect, retryMs);
        retryMs = Math.min(RETRY_MAX_MS, retryMs * 2);
    }

    @Override
    public void onDestroy() {
        stopped = true;
        handler.removeCallbacksAndMessages(null);
        if (stream != null) stream.cancel();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
