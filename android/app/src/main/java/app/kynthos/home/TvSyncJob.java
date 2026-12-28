package app.kynthos.home;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * Keeps the TV's home-screen rows current: every 15 minutes while on a
 * network, when the launcher asks (INITIALIZE_PROGRAMS), and when Kynthos opens.
 * A JobService, because downloading posters can outlast a broadcast.
 */
public class TvSyncJob extends JobService {
    private static final int PERIODIC_ID = 4810;
    private static final int NOW_ID = 4811;
    private static final long PERIOD_MS = 15 * 60 * 1000L;

    /** The launcher asks for programs after install and after a reboot. */
    public static class Init extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            schedule(c);
            runNow(c);
        }
    }

    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || !KynthosTv.isTv(c)) {
            return;
        }
        try {
            js.schedule(new JobInfo.Builder(PERIODIC_ID, new ComponentName(c, TvSyncJob.class))
                    .setPeriodic(PERIOD_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build());
        } catch (RuntimeException e) {
            // The rows still refresh whenever Kynthos opens.
        }
    }

    static void runNow(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || !KynthosTv.isTv(c)) {
            return;
        }
        try {
            js.schedule(new JobInfo.Builder(NOW_ID, new ComponentName(c, TvSyncJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setOverrideDeadline(5000)
                    .build());
        } catch (RuntimeException e) {
            // Next time Kynthos opens.
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null) {
            return false;
        }
        new Thread(() -> {
            boolean retry = false;
            try {
                KynthosTv.syncHomeScreen(this, new KynthosApi(config));
            } catch (Exception e) {
                android.util.Log.w("KynthosTv", "Home screen rows not updated", e);
                retry = params.getJobId() == NOW_ID;
            }
            jobFinished(params, retry);
        }, "kynthos-tv-sync").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
