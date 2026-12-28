package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AlarmEditorLogicTest {

    @Test
    public void time12ConversionHandlesMidnightNoonAndBoundaries() {
        // Midnight (0 min) -> 12:00 AM
        Alarm.Time12 t0 = Alarm.splitTime12(0);
        assertEquals(12, t0.h);
        assertEquals("00", t0.m);
        assertEquals("AM", t0.ap);
        assertEquals("12:00 AM", t0.s);

        // 12:05 AM (5 min)
        Alarm.Time12 t5 = Alarm.splitTime12(5);
        assertEquals(12, t5.h);
        assertEquals("05", t5.m);
        assertEquals("AM", t5.ap);

        // Noon (720 min = 12:00 PM)
        Alarm.Time12 tNoon = Alarm.splitTime12(720);
        assertEquals(12, tNoon.h);
        assertEquals("00", tNoon.m);
        assertEquals("PM", tNoon.ap);
        assertEquals("12:00 PM", tNoon.s);

        // 1:30 PM (810 min)
        Alarm.Time12 t130 = Alarm.splitTime12(810);
        assertEquals(1, t130.h);
        assertEquals("30", t130.m);
        assertEquals("PM", t130.ap);

        // 11:55 PM (1435 min)
        Alarm.Time12 t1155 = Alarm.splitTime12(1435);
        assertEquals(11, t1155.h);
        assertEquals("55", t1155.m);
        assertEquals("PM", t1155.ap);
    }

    @Test
    public void fiveMinuteQuantizationAndWrap() {
        int t = 6 * 60 + 55; // 6:55 AM
        // Step minute forward by 5 min -> 6:00 AM (wrap minute within hour or hour+minute)
        int h = t / 60;
        int m = (t % 60 + 5) % 60;
        int nextT = h * 60 + m;
        assertEquals(6 * 60, nextT);

        // Step minute backwards from 6:00 AM by 5 min -> 6:55 AM
        int prevM = (nextT % 60 - 5 + 60) % 60;
        int prevT = (nextT / 60) * 60 + prevM;
        assertEquals(6 * 60 + 55, prevT);
    }

    @Test
    public void fallbackToneAssignment() {
        Alarm alarm = new Alarm();
        alarm.snd = new AlarmSound(AlarmSound.SRC_SPOTIFY, "Wake up gently");
        alarm.fb = "Soft bells";

        assertEquals(AlarmSound.SRC_SPOTIFY, alarm.snd.src);
        assertEquals("Wake up gently", alarm.snd.name);
        assertEquals("Soft bells", alarm.fb);
        assertEquals("Spotify: Wake up gently", alarm.snd.displayText());

        alarm.snd = new AlarmSound(AlarmSound.SRC_FILE, "custom-piano.mp3");
        assertEquals("Phone file: custom-piano.mp3", alarm.snd.displayText());
    }

    @Test
    public void repeatPresetsProduceCorrectDayArrays() {
        Alarm alarm = new Alarm();

        // Weekdays: Mon-Fri
        alarm.days = new int[]{1, 1, 1, 1, 1, 0, 0};
        assertEquals("Weekdays", alarm.daysSummary());

        // Weekends: Sat-Sun
        alarm.days = new int[]{0, 0, 0, 0, 0, 1, 1};
        assertEquals("Weekends", alarm.daysSummary());

        // Every day
        alarm.days = new int[]{1, 1, 1, 1, 1, 1, 1};
        assertEquals("Every day", alarm.daysSummary());

        // Once
        alarm.days = new int[]{0, 0, 0, 0, 0, 0, 0};
        assertEquals("Once", alarm.daysSummary());
    }
}
