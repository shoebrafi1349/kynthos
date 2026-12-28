package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;

import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** What the phone sends must end up as an alarm the TV really has planned. */
@Config(sdk = {33})
@RunWith(RobolectricTestRunner.class)
public class TvAlarmEventsTest {
    private Context c;

    @Before
    public void setUp() {
        c = ApplicationProvider.getApplicationContext();
        AlarmStore.file(c).delete();
    }

    private static Alarm alarm(long id, int t, int... days) {
        return new Alarm(id, t, "Work", days.length == 7 ? days : new int[7], true, false, false, true,
                new AlarmSound("tone", "Birdsong"), "Morning light", 15, 10, 3, 5);
    }

    private static JsonObject sent(Alarm a) {
        return JsonParser.parseString(TvEvent.alarmSetData(a)).getAsJsonObject();
    }

    private AlarmManager manager() {
        return (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
    }

    @Test
    public void anAlarmFromThePhoneIsKeptAndPlanned() {
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, sent(alarm(7L, 390)));
        assertEquals(390, AlarmStore.load(c).get(0).t);
        assertFalse(AlarmStore.load(c).get(0).q);
        assertNotNull(Shadows.shadowOf(manager()).peekNextScheduledAlarm());
    }

    @Test
    public void aDeletedAlarmIsGoneAndNoLongerPlanned() {
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, sent(alarm(7L, 390)));
        TvAlarmEvents.apply(c, TvEvent.ALARM_DELETE,
                JsonParser.parseString(TvEvent.alarmActionData(7L, "delete")).getAsJsonObject());
        assertTrue(AlarmStore.load(c).isEmpty());
        assertNull(Shadows.shadowOf(manager()).peekNextScheduledAlarm());
    }

    @Test
    public void nonsenseIsIgnored() {
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, JsonParser.parseString("{\"id\":1,\"t\":\"25:00\"}").getAsJsonObject());
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, new JsonObject());
        TvAlarmEvents.apply(c, "alarm.new", new JsonObject());
        assertTrue(AlarmStore.load(c).isEmpty());
    }

    @Test
    public void skipNextSkipsExactlyOnce() {
        Alarm a = alarm(7L, 390, 1, 1, 1, 1, 1, 1, 1);
        a.skip = true;
        AlarmStore.saveAlarm(c, a, false);
        new AlarmReceiver().onReceive(c, new Intent(AlarmReceiver.ACTION_ALARM_TRIGGER).putExtra(AlarmReceiver.EXTRA_ALARM_ID, 7L));
        assertFalse(AlarmStore.load(c).get(0).skip);
        assertTrue(AlarmStore.load(c).get(0).on);
        assertFalse(TvAlarmManager.isRinging());
    }

    @Test
    public void aSnoozeIsPlanned() {
        AlarmReceiver.scheduleSnooze(c, alarm(7L, 390), 10, 1);
        assertNotNull(Shadows.shadowOf(manager()).peekNextScheduledAlarm());
        AlarmReceiver.cancelSnooze(c);
        assertNull(Shadows.shadowOf(manager()).peekNextScheduledAlarm());
    }

    @Test
    public void everyToneHasItsSoundFile() {
        for (String tone : Alarm.TONES) {
            assertTrue(tone, new java.io.File("src/tv/res/raw/" + TvAlarmManager.toneFile(tone) + ".wav").isFile());
        }
        assertEquals("alarm_morning_light", TvAlarmManager.toneFile("gone"));
    }

    @Test
    public void onThePhoneARungOneTimeAlarmIsOffAndARungNapIsGone() {
        long now = System.currentTimeMillis();
        Alarm once = alarm(1L, 390);
        Alarm nap = alarm(2L, 400);
        nap.nap = true;
        Alarm daily = alarm(3L, 410, 1, 1, 1, 1, 1, 1, 1);
        for (Alarm a : new Alarm[]{once, nap, daily}) {
            AlarmStore.noteOnce(a, now);
            a.q = false;
            AlarmStore.saveAlarm(c, a, false);
        }
        AlarmStore.clearRung(c, now);
        assertEquals(3, AlarmStore.load(c).size());
        AlarmStore.clearRung(c, now + 25L * 3_600_000L);
        assertEquals(2, AlarmStore.load(c).size());
        assertFalse(AlarmStore.load(c).get(0).on);
        assertTrue(AlarmStore.load(c).get(1).on);
    }

    @Test
    public void anOldMessageReadAgainDoesNotBringARungAlarmBack() {
        long now = System.currentTimeMillis();
        Alarm once = alarm(7L, 390);
        once.at = now - 3_600_000L;
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, sent(once));
        assertFalse(AlarmStore.load(c).get(0).on);
        once.on = true;
        once.at = now + 3_600_000L;
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, sent(once));
        assertTrue(AlarmStore.load(c).get(0).on);
    }

    @Test
    public void anOldPreviewOrDismissIsNotFresh() {
        long now = System.currentTimeMillis();
        JsonObject d = JsonParser.parseString(TvEvent.alarmActionData(7L, "dismiss")).getAsJsonObject();
        assertTrue(TvAlarmEvents.fresh(d, now));
        assertFalse(TvAlarmEvents.fresh(d, now + 3_600_000L));
        assertFalse(TvAlarmEvents.fresh(new JsonObject(), now));
    }

    @Test
    public void anOldMessageLeavesASnoozedNapAloneAndNeverRevivesAFinishedOne() {
        Alarm nap = alarm(8L, 390);
        nap.nap = true;
        nap.at = System.currentTimeMillis() - 180_000L;
        AlarmStore.saveAlarm(c, nap, false);
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, sent(nap));
        assertEquals(1, AlarmStore.load(c).size());
        assertTrue(AlarmStore.load(c).get(0).on);
        AlarmStore.deleteAlarm(c, 8L);
        TvAlarmEvents.apply(c, TvEvent.ALARM_SET, sent(nap));
        assertEquals(0, AlarmStore.load(c).size());
    }

    @Test
    public void aNapCutOffByPowerOffIsOverButASnoozedOneIsNot() {
        Alarm nap = alarm(9L, 390);
        nap.nap = true;
        nap.at = System.currentTimeMillis() - 180_000L;
        AlarmStore.saveAlarm(c, nap, false);
        AlarmReceiver.scheduleSnooze(c, nap, 5, 1);
        AlarmReceiver.scheduleNext(c);
        assertEquals(1, AlarmStore.load(c).size());
        AlarmReceiver.cancelSnooze(c);
        AlarmReceiver.scheduleNext(c);
        assertEquals(0, AlarmStore.load(c).size());
    }
}
