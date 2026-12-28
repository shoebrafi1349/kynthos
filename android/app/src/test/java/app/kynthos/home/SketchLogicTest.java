package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

/** The Sketchpad's pure rules: save timing, live-publish throttling and the caption's time text. */
public class SketchLogicTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    private static long ist(int y, int month, int day, int hour, int minute) {
        Calendar c = Calendar.getInstance(IST);
        c.clear();
        c.set(y, month - 1, day, hour, minute, 0);
        return c.getTimeInMillis();
    }

    @Test
    public void savesThreeSecondsAfterTheLastStrokeOnlyWhenThereIsSomethingNew() {
        assertFalse(SketchLogic.saveDue(true, 10_000, 12_999));
        assertTrue(SketchLogic.saveDue(true, 10_000, 13_000));
        assertFalse(SketchLogic.saveDue(false, 10_000, 20_000));
        assertFalse(SketchLogic.saveDue(true, -1, 20_000));
    }

    @Test
    public void saveWaitCountsDownFromTheLastStroke() {
        assertEquals(3_000, SketchLogic.saveWaitMs(10_000, 10_000));
        assertEquals(1_200, SketchLogic.saveWaitMs(10_000, 11_800));
        assertEquals(0, SketchLogic.saveWaitMs(10_000, 14_000));
    }

    @Test
    public void livePublishIsThrottledToAboutFivePerSecond() {
        assertTrue(SketchLogic.publishDue(-1, 100));
        assertFalse(SketchLogic.publishDue(1_000, 1_199));
        assertTrue(SketchLogic.publishDue(1_000, 1_200));
        assertEquals(150, SketchLogic.publishWaitMs(1_000, 1_050));
        assertEquals(0, SketchLogic.publishWaitMs(1_000, 1_500));
        // A burst of 100 strokes, one every 10 ms, publishes about 5 times.
        long last = -1;
        int published = 0;
        for (long t = 0; t < 1_000; t += 10) {
            if (SketchLogic.publishDue(last, t)) {
                last = t;
                published++;
            }
        }
        assertEquals(5, published);
    }

    @Test
    public void captionSaysTodayYesterdayWeekdayOrDate() {
        long now = ist(2026, 11, 1, 18, 0);
        assertEquals("Today 5:14 PM", SketchLogic.captionTime(ist(2026, 11, 1, 17, 14), now, IST, false));
        assertEquals("Yesterday 11:05 PM", SketchLogic.captionTime(ist(2026, 10, 31, 23, 5), now, IST, false));
        assertEquals("Wed 9:00 AM", SketchLogic.captionTime(ist(2026, 10, 28, 9, 0), now, IST, false));
        assertEquals("12 Oct 8:30 AM", SketchLogic.captionTime(ist(2026, 10, 12, 8, 30), now, IST, false));
    }

    @Test
    public void captionFollowsTheTwentyFourHourSettingAndKeepsToTheLocalDay() {
        long now = ist(2026, 11, 1, 0, 30);
        assertEquals("Today 00:05", SketchLogic.captionTime(ist(2026, 11, 1, 0, 5), now, IST, true));
        // 23:50 the day before is "Yesterday" even though it is only 40 minutes earlier.
        assertEquals("Yesterday 23:50", SketchLogic.captionTime(ist(2026, 10, 31, 23, 50), now, IST, true));
    }

    @Test
    public void unknownSaveTimeGivesNoCaption() {
        assertEquals("", SketchLogic.captionTime(0, System.currentTimeMillis(), IST, false));
    }
}
