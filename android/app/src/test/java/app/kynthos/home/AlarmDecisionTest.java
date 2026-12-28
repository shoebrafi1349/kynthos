package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AlarmDecisionTest {

    @Test
    public void evaluateTriggerReturnsMissedWhenTvIsOff() {
        Alarm alarm = new Alarm();
        assertEquals(AlarmDecision.TriggerResult.MISSED, AlarmDecision.evaluateTrigger(alarm, false));
    }

    @Test
    public void evaluateTriggerReturnsRingWhenTvIsOn() {
        Alarm alarm = new Alarm();
        assertEquals(AlarmDecision.TriggerResult.RING, AlarmDecision.evaluateTrigger(alarm, true));
    }

    @Test
    public void ringPresentationChoosesFullScreenOnlyWhenLauncherInFront() {
        assertEquals(AlarmDecision.Presentation.FULL_SCREEN, AlarmDecision.ringPresentation(true));
        assertEquals(AlarmDecision.Presentation.CARD_OVERLAY, AlarmDecision.ringPresentation(false));
    }

    @Test
    public void snoozeIncrementsCountAndComputesNewFireTimeUntilMax() {
        Alarm alarm = new Alarm();
        alarm.snooze = 10;
        alarm.maxSn = 2;

        AlarmDecision.SnoozeResult r1 = AlarmDecision.snooze(alarm, 0, 420);
        assertTrue(r1.ok);
        assertEquals(1, r1.newSnoozeCount);
        assertEquals(430, r1.newFireTimeMinutes);
        assertNull(r1.error);

        AlarmDecision.SnoozeResult r2 = AlarmDecision.snooze(alarm, 1, 430);
        assertTrue(r2.ok);
        assertEquals(2, r2.newSnoozeCount);
        assertEquals(440, r2.newFireTimeMinutes);

        AlarmDecision.SnoozeResult r3 = AlarmDecision.snooze(alarm, 2, 440);
        assertFalse(r3.ok);
        assertEquals(2, r3.newSnoozeCount);
        assertEquals("No snoozes left", r3.error);
    }

    @Test
    public void dismissDisablesOneTimeAlarm() {
        Alarm alarm = new Alarm();
        alarm.days = new int[]{0, 0, 0, 0, 0, 0, 0};
        alarm.on = true;
        alarm.nap = false;

        AlarmDecision.DismissResult res = AlarmDecision.dismiss(alarm);
        assertFalse(res.shouldRemove);
        assertFalse(res.updatedOn);
        assertFalse(alarm.on);
    }

    @Test
    public void dismissRemovesNapAlarm() {
        Alarm alarm = new Alarm();
        alarm.nap = true;
        alarm.on = true;

        AlarmDecision.DismissResult res = AlarmDecision.dismiss(alarm);
        assertTrue(res.shouldRemove);
    }

    @Test
    public void dismissKeepsRepeatingAlarmEnabled() {
        Alarm alarm = new Alarm();
        alarm.days = new int[]{1, 1, 1, 1, 1, 0, 0};
        alarm.on = true;
        alarm.nap = false;

        AlarmDecision.DismissResult res = AlarmDecision.dismiss(alarm);
        assertFalse(res.shouldRemove);
        assertTrue(res.updatedOn);
        assertTrue(alarm.on);
    }

    @Test
    public void untilMinCalculatesSameDayAndNextDayWrap() {
        // Thursday (index 3), now is 6:12 AM (372 min)
        int nowMinutes = 372;
        int todayIndex = 3;

        // Alarm at 6:30 AM (390 min), repeating on weekdays
        Alarm weekdayAlarm = new Alarm();
        weekdayAlarm.t = 390;
        weekdayAlarm.days = new int[]{1, 1, 1, 1, 1, 0, 0};
        Integer diff = weekdayAlarm.untilMin(nowMinutes, todayIndex);
        assertNotNull(diff);
        assertEquals(18, diff.intValue());

        // Alarm at 6:00 AM (360 min, already passed today)
        weekdayAlarm.t = 360;
        Integer diffTomorrow = weekdayAlarm.untilMin(nowMinutes, todayIndex);
        assertNotNull(diffTomorrow);
        // Tomorrow is Friday (index 4, which is in weekdays), so diff = 1440 - 12 = 1428 min
        assertEquals(1428, diffTomorrow.intValue());

        // Weekend alarm tested on Thursday: Friday (index 4) skipped, hits Saturday (index 5)
        Alarm weekendAlarm = new Alarm();
        weekendAlarm.t = 480; // 8:00 AM
        weekendAlarm.days = new int[]{0, 0, 0, 0, 0, 1, 1};
        Integer weekendDiff = weekendAlarm.untilMin(nowMinutes, todayIndex);
        assertNotNull(weekendDiff);
        // 2 days forward (d = 2): 2 * 1440 + 480 - 372 = 2880 + 108 = 2988
        assertEquals(2988, weekendDiff.intValue());
    }

    @Test
    public void untilMinSupportsSkipNext() {
        int nowMinutes = 372; // 6:12 AM
        int todayIndex = 3; // Thursday

        Alarm alarm = new Alarm();
        alarm.t = 390; // 6:30 AM
        alarm.days = new int[]{1, 1, 1, 1, 1, 0, 0};
        alarm.skip = true;

        Integer diff = alarm.untilMin(nowMinutes, todayIndex);
        assertNotNull(diff);
        // Skips today (d=0) and fires tomorrow (d=1, Friday): 1440 + 390 - 372 = 1458
        assertEquals(1458, diff.intValue());
    }

    @Test
    public void time12AndDaySummaryFormatting() {
        Alarm alarm = new Alarm();
        alarm.t = 390; // 6:30 AM
        alarm.days = new int[]{1, 1, 1, 1, 1, 0, 0};
        assertEquals("6:30 AM", alarm.formatTime12());
        assertEquals("Weekdays", alarm.daysSummary());

        alarm.days = new int[]{0, 0, 0, 0, 0, 1, 1};
        assertEquals("Weekends", alarm.daysSummary());

        alarm.days = new int[]{1, 1, 1, 1, 1, 1, 1};
        assertEquals("Every day", alarm.daysSummary());

        alarm.days = new int[]{0, 0, 0, 0, 0, 0, 0};
        assertEquals("Once", alarm.daysSummary());

        alarm.nap = true;
        assertEquals("Nap timer", alarm.daysSummary());

        alarm.nap = false;
        alarm.days = new int[]{1, 0, 1, 0, 1, 0, 0};
        assertEquals("Mon Wed Fri", alarm.daysSummary());
    }
}
