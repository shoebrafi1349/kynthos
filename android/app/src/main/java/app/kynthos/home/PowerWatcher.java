package app.kynthos.home;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Phone only, while a stream runs: asks the PC for its power every 30 seconds on a background
 * thread and shows the warnings PowerWatch decides on (round-17 frames 4a and 4b). Started and
 * stopped by StreamTools. "Mute this game" lasts for this watcher only, so it is never stored.
 */
final class PowerWatcher {
    static final String CHANNEL_POWER = "kynthos_power";
    private static final String ACTION_MUTE = "app.kynthos.home.POWER_MUTE";
    private static final long POLL_SECONDS = 30;
    private static final int NOTIFICATION_ID = 4017;
    private static final long TERMINATION_WAIT_SECONDS = 10;

    private final Context app;
    private final PowerWatch watch = new PowerWatch();
    private final AtomicBoolean muted = new AtomicBoolean(false);
    /** Set by stop(): a poll still in flight (OkHttp ignores interrupts) must not show anything after it. */
    private volatile boolean stopped;
    private ScheduledExecutorService poller;
    private BroadcastReceiver muteReceiver;

    PowerWatcher(Context context) {
        this.app = context.getApplicationContext();
    }

    void start() {
        if (poller != null) return;
        KynthosConfig config = KynthosConfig.load(app);
        if (config == null) return;
        KynthosApi api = KynthosApi.quick(config);
        stopped = false;
        registerMute();
        poller = Executors.newSingleThreadScheduledExecutor();
        poller.scheduleWithFixedDelay(() -> poll(api), 0, POLL_SECONDS, TimeUnit.SECONDS);
    }

    void stop() {
        if (poller == null) return;
        stopped = true;
        ScheduledExecutorService old = poller;
        old.shutdownNow();
        poller = null;
        if (muteReceiver != null) {
            try {
                app.unregisterReceiver(muteReceiver);
            } catch (IllegalArgumentException e) {
                // already gone
            }
            muteReceiver = null;
        }
        cancelNotification();
        // An in-flight poll can outlive shutdownNow; clear again once it ended, off the caller's thread.
        Thread t = new Thread(() -> {
            try {
                old.awaitTermination(TERMINATION_WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            cancelNotification();
        }, "kynthos-power-stop");
        t.setDaemon(true);
        t.start();
    }

    private void cancelNotification() {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIFICATION_ID);
    }

    private void poll(KynthosApi api) {
        try {
            KynthosApi.Power p = api.power();
            if (p == null) return;
            PowerWatch.Sample sample = new PowerWatch.Sample(p.has_battery, p.charging, p.on_battery, p.battery_percent);
            List<PowerWatch.Event> events = watch.next(sample, PowerPrefs.enabled(app), PowerPrefs.percent(app), muted.get());
            for (PowerWatch.Event e : events) if (!stopped) show(PowerText.forEvent(e, p.battery_percent, p.minutes_left));
        } catch (IOException e) {
            // An older PC app (404) or out of reach: no power info, no warning, no toast.
        } catch (RuntimeException e) {
            // A bad answer must never touch the stream.
        }
    }

    private void show(PowerText.Message m) {
        if (stopped || !canNotify()) return;
        createChannel();
        Intent open = new Intent(app, KynthosActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(app, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent mute = new Intent(ACTION_MUTE).setPackage(app.getPackageName());
        PendingIntent mutePi = PendingIntent.getBroadcast(app, 2, mute, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(app, CHANNEL_POWER)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(m.title)
                .setContentText(m.text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(m.text))
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .addAction(0, PowerText.ACTION_OPEN, openPi)
                .addAction(0, PowerText.ACTION_MUTE, mutePi);
        try {
            app.getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, b.build());
        } catch (SecurityException e) {
            // Notifications are off for Kynthos; nothing to show.
        }
    }

    /**
     * The first time a stream starts with the warnings on and the permission missing, asks for it
     * (once ever; the Settings switch asks again whenever it is switched on).
     */
    static void askOnce(android.app.Activity activity) {
        if (Build.VERSION.SDK_INT < 33 || !PowerPrefs.enabled(activity)) return;
        if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences p = activity.getSharedPreferences("kynthos_power_ask", Context.MODE_PRIVATE);
        if (p.getBoolean("asked", false)) return;
        p.edit().putBoolean("asked", true).apply();
        activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    /** Android 13+ drops notifications silently without the permission; skip quietly instead. */
    private boolean canNotify() {
        return Build.VERSION.SDK_INT < 33
                || app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        app.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL_POWER, "PC power", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private void registerMute() {
        muteReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                muted.set(true);
                NotificationManager nm = context.getSystemService(NotificationManager.class);
                if (nm != null) nm.cancel(NOTIFICATION_ID);
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_MUTE);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(muteReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(muteReceiver, filter);
        }
    }
}
