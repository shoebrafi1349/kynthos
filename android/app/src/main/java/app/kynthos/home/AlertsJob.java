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
 * Notifications from the PC without keeping a connection open (round-3 plan:
 * "check every 1 hour is OK"): once an hour, on any network, the phone asks
 * the PC's feed for what happened since the last check. With Stay connected
 * on, the same events arrive live instead and this finds nothing new.
 */
public class AlertsJob extends JobService {
    private static final int PERIODIC_ID = 4820;
    private static final long PERIOD_MS = 60 * 60 * 1000L;

    /** Reboots and app updates: the hourly check and Stay connected come back. */
    public static class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            schedule(c);
            StayConnected.restoreIfOn(c);
            ArriveJob.apply(c);
            final PendingResult pending = goAsync();
            rebindHomeButton(c, pending::finish);
        }
    }

    /**
     * An app update unbinds Kynthos's Home-button service, which would quietly
     * hand Home back to Google TV after every self-update. Writing the same
     * enabled-services value again makes Android bind it anew (needs
     * WRITE_SECURE_SETTINGS, granted once over adb on the TV).
     */
    static void rebindHomeButton(Context c) {
        rebindHomeButton(c, null);
    }

    /**
     * Blanks the list, waits a moment, then writes it back, so Android sees two separate changes
     * instead of one merged write. {@code onDone} runs after the second write (or at once when
     * nothing needs rewriting).
     */
    static void rebindHomeButton(Context c, Runnable onDone) {
        final Context app = c.getApplicationContext();
        String key = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
        String mine = c.getPackageName() + "/" + HomeKeyService.class.getName();
        try {
            String on = android.provider.Settings.Secure.getString(c.getContentResolver(), key);
            if (!HomeKeyEnable.isListed(on, mine)) {
                HomeKeyEnable.ensureEnabled(c);
                if (onDone != null) onDone.run();
                return;
            }
            android.provider.Settings.Secure.putString(c.getContentResolver(), key, "");
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                try {
                    android.provider.Settings.Secure.putString(app.getContentResolver(), key, on);
                    android.provider.Settings.Secure.putInt(app.getContentResolver(), android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                } catch (SecurityException ignored) {
                    // Permission revoked in between.
                } finally {
                    if (onDone != null) onDone.run();
                }
            }, HomeKeyEnable.REBIND_GAP_MS);
        } catch (SecurityException ignored) {
            // Not granted on this device: the Home button is not Kynthos's here.
            if (onDone != null) onDone.run();
        }
    }

    static void schedule(Context c) {
        if (KynthosTv.isTv(c) || OnlyTv.isOn(c)) return; // the TV, and Only TV, have no use for PC alerts
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || js.getPendingJob(PERIODIC_ID) != null) return;
        try {
            js.schedule(new JobInfo.Builder(PERIODIC_ID, new ComponentName(c, AlertsJob.class))
                    .setPeriodic(PERIOD_MS)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build());
        } catch (RuntimeException e) {
            // Alerts still arrive while Kynthos is open or Stay connected is on.
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        // In-use PC on purpose: the alerts job has no PC of its own to choose, so it follows the PC in use (KynthosPcs.inUse).
        KynthosConfig config = KynthosConfig.load(this);
        if (config == null || OnlyTv.isOn(this)) return false;
        new Thread(() -> {
            try {
                KynthosAlerts.createChannels(this);
                KynthosAlerts.catchUp(this, KynthosApi.quick(config));
            } catch (Exception ignored) {
                // The PC is off or out of reach: the next hour tries again.
            } finally {
                jobFinished(params, false);
            }
        }, "kynthos-alerts").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
