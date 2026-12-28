package app.kynthos.home;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;

import java.util.Calendar;
import java.util.List;

/**
 * Kynthos TV Alarm Receiver and Scheduler.
 * Listens for system boot, time changes, and alarm wakeups.
 * Evaluates whether the TV is on before ringing: if off, marks missed and leaves display asleep.
 */
public class AlarmReceiver extends BroadcastReceiver {
    public static final String ACTION_ALARM_TRIGGER = "app.kynthos.home.ALARM_TRIGGER";
    public static final String ACTION_RESCHEDULE = "app.kynthos.home.ALARM_RESCHEDULE";
    public static final String EXTRA_ALARM_ID = "alarm_id";
    /** How often the ringing alarm was snoozed already. */
    static final String EXTRA_SNOOZES = "snoozes";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || ACTION_RESCHEDULE.equals(action)) {
            scheduleNext(context);
            return;
        }

        if (ACTION_ALARM_TRIGGER.equals(action)) {
            long alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L);
            List<Alarm> alarms = AlarmStore.load(context);
            Alarm triggered = null;

            if (alarmId != -1L) {
                for (Alarm a : alarms) {
                    if (a.id == alarmId) {
                        triggered = a;
                        break;
                    }
                }
            }

            if (triggered == null && alarmId == -1L) {
                // Only without an id: an alarm deleted meanwhile must not ring another one
                for (Alarm a : alarms) {
                    if (a.on) {
                        triggered = a;
                        break;
                    }
                }
            }

            if (triggered == null) {
                scheduleNext(context);
                return;
            }

            int snoozes = intent.getIntExtra(EXTRA_SNOOZES, 0);
            if (triggered.skip && snoozes == 0) {
                // "Skip next": this is the one to skip; the following one rings again.
                triggered.skip = false;
                AlarmStore.saveAlarm(context, triggered, false);
                scheduleNext(context);
                return;
            }

            // Inspect screen state
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            boolean isInteractive = pm != null && pm.isInteractive();

            AlarmDecision.TriggerResult result = AlarmDecision.evaluateTrigger(triggered, isInteractive);

            if (result == AlarmDecision.TriggerResult.MISSED) {
                // TV is asleep: do NOT wake screen. Mark missed and log.
                AlarmStore.addMissed(context, triggered);
                finish(context, triggered);
            } else {
                // TV is on: ring alarm
                TvAlarmManager.ring(context, triggered, snoozes);
            }

            scheduleNext(context);
        }
    }

    /**
     * Finds the next upcoming enabled alarm and registers it with AlarmManager.
     */
    public static void scheduleNext(Context context) {
        if (context == null) return;

        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        Intent intent = new Intent(context, AlarmReceiver.class);
        intent.setAction(ACTION_ALARM_TRIGGER);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }

        List<Alarm> alarms = AlarmStore.load(context);
        Calendar cal = Calendar.getInstance();
        int nowMinutes = Alarm.currentNowMinutes(cal);
        int todayIndex = Alarm.currentDayIndex(cal);

        Alarm bestAlarm = null;
        Integer bestDiff = null;

        for (Alarm a : alarms) {
            if (!a.on) continue;
            if (cutOff(a, System.currentTimeMillis(), TvAlarmManager.isRinging() || snoozePending(context))) {
                finish(context, a);
                continue;
            }
            // A skipped one still fires, so onReceive can clear the skip after exactly one time.
            Alarm due = a.copy();
            due.skip = false;
            Integer diff = due.untilMin(nowMinutes, todayIndex);
            if (diff != null && (bestDiff == null || diff < bestDiff)) {
                bestDiff = diff;
                bestAlarm = a;
            }
        }

        if (bestAlarm == null || bestDiff == null) {
            PendingIntent pi = PendingIntent.getBroadcast(context, 0, intent, flags);
            am.cancel(pi);
            return;
        }

        intent.putExtra(EXTRA_ALARM_ID, bestAlarm.id);
        PendingIntent pi = PendingIntent.getBroadcast(context, 0, intent, flags);

        Calendar target = Calendar.getInstance();
        target.add(Calendar.MINUTE, bestDiff);
        target.set(Calendar.SECOND, 0);
        target.set(Calendar.MILLISECOND, 0);

        long triggerMs = target.getTimeInMillis();
        if (triggerMs <= System.currentTimeMillis()) {
            triggerMs = System.currentTimeMillis() + 60_000L;
        }

        setAlarm(am, triggerMs, pi);
    }

    private static void setAlarm(AlarmManager am, long atMs, PendingIntent pi) {
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi); // exact alarms refused: a little late beats never
        }
    }

    private static PendingIntent snoozeIntent(Context c, long alarmId, int snoozes) {
        Intent i = new Intent(c, AlarmReceiver.class).setAction(ACTION_ALARM_TRIGGER)
                .putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_SNOOZES, snoozes);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Rings {@code alarm} again in {@code minutes}, next to the normal schedule. */
    static void scheduleSnooze(Context c, Alarm alarm, int minutes, int snoozes) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) setAlarm(am, System.currentTimeMillis() + minutes * 60_000L, snoozeIntent(c, alarm.id, snoozes));
    }

    static void cancelSnooze(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = snoozeIntent(c, -1L, 0);
        if (am != null) am.cancel(pi);
        pi.cancel(); // so snoozePending() knows
    }

    /** True from a snooze until it is dismissed or silenced; a restart of the TV drops it. */
    private static boolean snoozePending(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class).setAction(ACTION_ALARM_TRIGGER);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE) != null;
    }

    /** A nap or one-time alarm whose time is over and that nobody finished: the TV was switched off while it rang. */
    static boolean cutOff(Alarm a, long nowMs, boolean busy) {
        return a.on && a.at > 0 && nowMs >= a.at + 60_000L && !busy;
    }

    /** An alarm is over: naps go away, one-time alarms switch off, repeating ones stay. */
    static void finish(Context c, Alarm alarm) {
        AlarmDecision.DismissResult dr = AlarmDecision.dismiss(alarm);
        if (dr.shouldRemove) AlarmStore.deleteAlarm(c, alarm.id);
        else if (!dr.updatedOn) AlarmStore.saveAlarm(c, alarm, false);
    }
}
