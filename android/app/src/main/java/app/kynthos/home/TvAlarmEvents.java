package app.kynthos.home;

import android.content.Context;
import android.util.Log;

import com.google.gson.JsonObject;

/** The phone's alarm messages, applied on the TV: the TV keeps the alarms and rings by itself. */
final class TvAlarmEvents {
    private TvAlarmEvents() {}

    static boolean isAlarmKind(String kind) {
        return kind != null && kind.startsWith("alarm.");
    }

    static void apply(Context c, String kind, JsonObject data) {
        if (data == null) return;
        long nowMs = System.currentTimeMillis();
        try {
            switch (kind) {
                case TvEvent.ALARM_SET:
                    Alarm alarm = received(data);
                    if (alarm.on && alarm.at > 0 && nowMs >= alarm.at + 60_000L) {
                        // An old message, its time is over. This TV may know that ring already: it may be snoozed now.
                        for (Alarm have : AlarmStore.load(c)) if (have.id == alarm.id && have.at == alarm.at) return;
                        AlarmReceiver.finish(c, alarm);
                        break;
                    }
                    AlarmStore.saveAlarm(c, alarm, false);
                    AlarmReceiver.scheduleNext(c);
                    break;
                case TvEvent.ALARM_DELETE:
                    AlarmStore.deleteAlarm(c, data.get("id").getAsLong());
                    AlarmReceiver.scheduleNext(c);
                    break;
                case TvEvent.ALARM_SNOOZE:
                    if (fresh(data, nowMs)) TvAlarmManager.snooze(c);
                    break;
                case TvEvent.ALARM_DISMISS:
                    if (fresh(data, nowMs)) TvAlarmManager.dismiss(c);
                    break;
                case TvEvent.ALARM_PREVIEW:
                    if (fresh(data, nowMs)) TvAlarmManager.preview(c, received(data));
                    break;
                default:
                    break; // a newer phone's message
            }
        } catch (RuntimeException e) {
            Log.w("TvAlarmEvents", "Unreadable " + kind + ": " + e.getMessage());
        }
    }

    /**
     * The PC keeps alarm messages for days and a restarted TV app reads them all again. Setting and deleting may
     * repeat, but an old preview must not sound and an old dismiss must not stop anything.
     */
    static boolean fresh(JsonObject data, long nowMs) {
        return data.has("sent") && Math.abs(nowMs - data.get("sent").getAsLong()) < 120_000L;
    }

    /** The alarm in a message; throws when it has no id or no valid time. */
    static Alarm received(JsonObject data) {
        if (!data.has("id") || !data.has("t")) throw new IllegalArgumentException("no id or time");
        Alarm alarm = Alarm.fromJson(data);
        alarm.q = false;
        return alarm;
    }
}
