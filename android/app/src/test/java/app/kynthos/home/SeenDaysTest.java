package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SeenDaysTest {
    @Test
    public void theFirstLookOnlySetsTheBaselineAndShowsNoDay() {
        Map<String, Long> out = SeenDays.stamp(new LinkedHashMap<>(), Arrays.asList("a", "b"), 100);
        assertEquals(Long.valueOf(SeenDays.BASELINE), out.get("a"));
        assertEquals("", SeenDays.label(out.get("a"), 100));
    }

    @Test
    public void aGameThatAppearsLaterIsTodayThenAgesAndKnownOnesKeepTheirDay() {
        Map<String, Long> first = SeenDays.stamp(new LinkedHashMap<>(), Arrays.asList("a"), 100);
        Map<String, Long> second = SeenDays.stamp(first, Arrays.asList("a", "b"), 101);
        assertEquals(Long.valueOf(SeenDays.BASELINE), second.get("a"));
        assertEquals(Long.valueOf(101), second.get("b"));
        assertEquals("today", SeenDays.label(101, 101));
        assertEquals("yesterday", SeenDays.label(101, 102));
        assertEquals("5 days ago", SeenDays.label(101, 106));
        assertEquals("3 weeks ago", SeenDays.label(101, 123));
        assertEquals("2 months ago", SeenDays.label(101, 165));
        assertEquals("", SeenDays.label(110, 101));
    }

    @Test
    public void aBlankHrefIsIgnoredAndTheStoreIsCapped() {
        Map<String, Long> seed = new LinkedHashMap<>();
        seed.put("old", 1L);
        List<String> many = new ArrayList<>();
        many.add(null);
        many.add("");
        for (int i = 0; i < 700; i++) many.add("g" + i);
        Map<String, Long> out = SeenDays.stamp(seed, many, 5);
        assertEquals(600, out.size());
        assertFalse(out.containsKey("old"));
        assertTrue(out.containsKey("g699"));
    }

    @Test
    public void theSizeLineJoinsSizeAndDay() {
        assertEquals("62 GB · today", SeenDays.line("62 GB", "today"));
        assertEquals("62 GB", SeenDays.line("62 GB", ""));
        assertEquals("today", SeenDays.line("", "today"));
        assertEquals("", SeenDays.line(null, null));
    }

    @Test
    public void dayNumbersGrowByOnePerCalendarDayWhateverTheTime() {
        Calendar late = Calendar.getInstance();
        late.set(2026, Calendar.NOVEMBER, 13, 23, 59, 59);
        Calendar early = Calendar.getInstance();
        early.set(2026, Calendar.NOVEMBER, 14, 0, 0, 1);
        assertEquals(1, SeenDays.dayNumber(early) - SeenDays.dayNumber(late));
    }

    @Test
    public void thePostDayFromThePcBecomesADayNumberAndBadTextDoesNot() {
        long nov12 = SeenDays.dayOfPosted("2026-11-12");
        assertEquals(nov12 + 1, SeenDays.dayOfPosted("2026-11-13"));
        assertEquals(SeenDays.BASELINE, SeenDays.dayOfPosted(null));
        assertEquals(SeenDays.BASELINE, SeenDays.dayOfPosted(""));
        assertEquals(SeenDays.BASELINE, SeenDays.dayOfPosted("12/11/2026"));
    }

    @Test
    public void aRowShowsThePostDayFirstThenTheDayThePhoneSawItThenNothing() {
        long today = SeenDays.dayOfPosted("2026-11-13");
        Map<String, Long> seen = new LinkedHashMap<>();
        seen.put("h", today);
        assertEquals("yesterday", SeenDays.rowDay("2026-11-12", seen, "h", today));
        assertEquals("3 days ago", SeenDays.rowDay("2026-11-10", null, "h", today));
        assertEquals("today", SeenDays.rowDay(null, seen, "h", today));
        assertEquals("", SeenDays.rowDay(null, seen, "other", today));
        assertEquals("", SeenDays.rowDay("2026-11-20", seen, "other", today));
    }
}
