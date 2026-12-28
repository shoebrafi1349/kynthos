package app.kynthos.home;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;

/**
 * The background half of {@link KynthosArrive}. Android tells {@link Joined} when a Wi-Fi is joined; a light check every
 * 15 minutes notices being away (and coming home, when Android did not tell). The wake itself runs as a job.
 */
public class ArriveJob extends JobService {
    private static final String TAG = "KynthosArrive";
    private static final int CHECK_ID = 4831;
    private static final int WAKE_ID = 4832;
    private static final int NOTICE_ID = 4833;
    private static final long CHECK_EVERY_MS = 15 * 60_000L;
    private static final long WAKE_FOR_MS = 60_000;
    private static final long RESEND_MS = 8_000;

    private volatile boolean stopped;

    /** Called when a Wi-Fi is joined. */
    public static class Joined extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            check(c);
        }
    }

    /** Turns the background checks on or off, as the settings say. Safe to call often. */
    static void apply(Context c) {
        if (KynthosTv.isTv(c)) return;
        boolean on = KynthosArrive.rules(c).on && KynthosArrive.hasNetwork(c) && !OnlyTv.isOn(c);
        JobScheduler js = (JobScheduler) c.getSystemService(JOB_SCHEDULER_SERVICE);
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(CONNECTIVITY_SERVICE);
        try {
            if (js != null) {
                if (!on) js.cancel(CHECK_ID);
                else if (js.getPendingJob(CHECK_ID) == null) {
                    js.schedule(new JobInfo.Builder(CHECK_ID, new ComponentName(c, ArriveJob.class))
                            .setPeriodic(CHECK_EVERY_MS)
                            .setPersisted(true)
                            .build());
                }
            }
            if (cm != null) {
                PendingIntent joined = joined(c);
                cm.unregisterNetworkCallback(joined);
                if (on) {
                    cm.registerNetworkCallback(new NetworkRequest.Builder()
                            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), joined);
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "could not change the background checks", e);
        }
    }

    /** Android adds the network to this intent, so it has to stay changeable; it only opens our own receiver. */
    private static PendingIntent joined(Context c) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(c, 0, new Intent(c, Joined.class), flags);
    }

    private static void check(Context c) {
        if (!KynthosArrive.look(c)) return;
        JobScheduler js = (JobScheduler) c.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        try {
            js.schedule(new JobInfo.Builder(WAKE_ID, new ComponentName(c, ArriveJob.class))
                    .setOverrideDeadline(0).build());
        } catch (RuntimeException e) {
            Log.w(TAG, "could not start the wake", e);
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (params.getJobId() == CHECK_ID) {
            check(this);
            return false;
        }
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) return false;
        stopped = false;
        new Thread(() -> {
            try {
                wake(config);
            } finally {
                jobFinished(params, false);
            }
        }, "kynthos-arrive").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stopped = true;
        return false;
    }

    private void wake(KynthosConfig config) {
        KynthosApi quick = KynthosApi.quick(config);
        String name = pcName(this);
        if (answers(quick)) return; // awake already: nothing to do and nothing to say
        long start = System.currentTimeMillis();
        long sent = 0;
        while (!stopped && System.currentTimeMillis() - start < WAKE_FOR_MS) {
            if (System.currentTimeMillis() - sent >= RESEND_MS) {
                sent = System.currentTimeMillis();
                KynthosWake.send(this);
            }
            if (answers(quick)) {
                try {
                    new UnlockClient(quick).woke(true);
                } catch (java.io.IOException e) {
                    Log.w(TAG, "the PC did not note the wake", e);
                }
                notice(name + " is awake", "Tap to unlock it with your fingerprint.", true);
                return;
            }
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                return;
            }
        }
        if (!stopped) notice(name + " did not wake", "You are home, but the PC did not answer. Tap to see what to do.", false);
    }

    private static boolean answers(KynthosApi api) {
        try {
            api.status();
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    static String pcName(Context c) {
        KynthosPcs.Pc pc = KynthosPcs.find(c, KynthosPcs.inUseId(c));
        return pc == null || pc.name == null || pc.name.isEmpty() ? "Your PC" : pc.name;
    }

    private void notice(String title, String text, boolean unlock) {
        KynthosAlerts.createChannels(this);
        Intent open = WakeUnlockActivity.intent(this, unlock ? WakeUnlockActivity.UNLOCK : WakeUnlockActivity.PROBLEMS);
        PendingIntent tap = PendingIntent.getActivity(this, NOTICE_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new NotificationCompat.Builder(this, KynthosAlerts.CHANNEL_PC)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build();
        try {
            getSystemService(NotificationManager.class).notify(NOTICE_ID, n);
        } catch (SecurityException e) {
            Log.i(TAG, "notifications are off for Kynthos");
        }
    }
}
