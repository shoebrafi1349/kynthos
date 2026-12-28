package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class AlarmSchedulerTest {

    @Test
    public void picksSoonestUpcomingAlarmAndIgnoresDisabled() {
        // Today is Thursday (index 3), time is 6:12 AM (372 min)
        int now = 372;
        int today = 3;

        List<Alarm> alarms = new ArrayList<>();

        // Alarm 1: 6:30 AM (390 min), on=true, weekdays
        Alarm a1 = new Alarm(1L, 390, "Soonest", new int[]{1, 1, 1, 1, 1, 0, 0}, true, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10);
        alarms.add(a1);

        // Alarm 2: 6:20 AM (380 min), on=false (disabled), weekdays
        Alarm a2 = new Alarm(2L, 380, "Disabled", new int[]{1, 1, 1, 1, 1, 0, 0}, false, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10);
        alarms.add(a2);

        // Alarm 3: 8:00 AM (480 min), on=true, weekends
        Alarm a3 = new Alarm(3L, 480, "Weekend", new int[]{0, 0, 0, 0, 0, 1, 1}, true, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10);
        alarms.add(a3);

        Alarm best = null;
        Integer minDiff = null;
        for (Alarm a : alarms) {
            if (!a.on) continue;
            Integer diff = a.untilMin(now, today);
            if (diff != null && (minDiff == null || diff < minDiff)) {
                minDiff = diff;
                best = a;
            }
        }

        assertNotNull(best);
        assertEquals(1L, best.id);
        assertEquals(18, minDiff.intValue());
    }

    @Test
    public void returnsNullWhenAllAlarmsDisabled() {
        int now = 372;
        int today = 3;

        List<Alarm> alarms = new ArrayList<>();
        alarms.add(new Alarm(1L, 390, "Off 1", new int[]{1, 1, 1, 1, 1, 0, 0}, false, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10));
        alarms.add(new Alarm(2L, 450, "Off 2", new int[]{0, 0, 0, 0, 0, 1, 1}, false, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10));

        Alarm best = null;
        Integer minDiff = null;
        for (Alarm a : alarms) {
            if (!a.on) continue;
            Integer diff = a.untilMin(now, today);
            if (diff != null && (minDiff == null || diff < minDiff)) {
                minDiff = diff;
                best = a;
            }
        }

        assertNull(best);
        assertNull(minDiff);
    }

    @Test
    public void napAlarmPrecedesLaterRegularAlarms() {
        int now = 372; // 6:12 AM
        int today = 3;

        List<Alarm> alarms = new ArrayList<>();
        // Regular alarm at 6:30 AM (in 18 min)
        alarms.add(new Alarm(1L, 390, "Regular", new int[]{1, 1, 1, 1, 1, 0, 0}, true, false, false, false, new AlarmSound(), "Morning light", 30, 10, 3, 10));

        // Nap alarm for 10 min from now (6:22 AM, 382 min)
        Alarm nap = new Alarm(2L, 382, "Nap", new int[7], true, true, false, false, new AlarmSound(), "Soft bells", 15, 5, 1, 5);
        alarms.add(nap);

        Alarm best = null;
        Integer minDiff = null;
        for (Alarm a : alarms) {
            if (!a.on) continue;
            Integer diff = a.untilMin(now, today);
            if (diff != null && (minDiff == null || diff < minDiff)) {
                minDiff = diff;
                best = a;
            }
        }

        assertNotNull(best);
        assertEquals(2L, best.id);
        assertEquals(10, minDiff.intValue());
    }
}
