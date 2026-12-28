package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TvEventTest {
    @Test
    public void controlCharactersBecomeSpacesAndTheEndsAreTrimmed() {
        assertEquals("a b c", TvEvent.cleanText("  a\nb\tc\u001B ", 200));
    }

    @Test
    public void invisibleMarksAreRemoved() {
        assertEquals("abc", TvEvent.cleanText("a​b‮c", 200));
    }

    @Test
    public void blankOrNullTextCleansToEmpty() {
        assertEquals("", TvEvent.cleanText("  \n\t ", 200));
        assertEquals("", TvEvent.cleanText(null, 200));
    }

    @Test
    public void textIsCutToTheLimitInCharactersNotUtf16Units() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 205; i++) sb.appendCodePoint(0x1F600);
        String cut = TvEvent.cleanText(sb.toString(), TvEvent.MAX_TEXT_CHARS);
        assertEquals(200, cut.codePointCount(0, cut.length()));
    }

    @Test
    public void textWithinTheLimitIsKeptWhole() {
        String s = "Dinner is ready";
        assertEquals(s, TvEvent.cleanText(s, TvEvent.MAX_TEXT_CHARS));
    }

    @Test
    public void textDataIsAJsonObjectWithTheTextAndNothingElse() {
        assertEquals("{\"text\":\"Hi\"}", TvEvent.textData("Hi"));
    }

    @Test
    public void photosNeedBetweenOneAndTwentyIds() {
        assertNull(TvEvent.photosData(new ArrayList<>()));
        assertNull(TvEvent.photosData(null));
        assertEquals("{\"ids\":[4,5]}", TvEvent.photosData(Arrays.asList(4L, 5L)));
        List<Long> many = new ArrayList<>();
        for (long i = 1; i <= 20; i++) many.add(i);
        assertNotNull(TvEvent.photosData(many));
        many.add(21L);
        assertNull(TvEvent.photosData(many));
    }

    @Test
    public void refusalsHavePlainWords() {
        assertEquals("Sending too fast. Wait a second and try again.", TvEvent.problemFor(429));
        assertEquals("That is too big to send to the TV.", TvEvent.problemFor(413));
        assertTrue(TvEvent.problemFor(500).contains("PC had a problem"));
        assertFalse(TvEvent.problemFor(418).contains("HTTP"));
    }

    @Test
    public void tvInputEventsCarryOnlyATargetOrACleanName() {
        assertEquals("{\"to\":\"hdmi1\"}", TvEvent.inputData("hdmi1"));
        assertEquals("{\"name\":\"Set-top box\"}", TvEvent.inputNameData(" Set-top box\n"));
        assertEquals("{\"name\":\"\"}", TvEvent.inputNameData("HDMI 1"));
        assertEquals("tv.input", TvEvent.TV_INPUT);
    }

    @Test
    public void alarmEventsAreAcceptedAndDataFormatted() {
        assertEquals("alarm.set", TvEvent.ALARM_SET);
        assertEquals("alarm.delete", TvEvent.ALARM_DELETE);
        assertEquals("alarm.snooze", TvEvent.ALARM_SNOOZE);
        assertEquals("alarm.dismiss", TvEvent.ALARM_DISMISS);
        assertEquals("alarm.preview", TvEvent.ALARM_PREVIEW);

        Alarm alarm = new Alarm(123L, 420, "Work", new int[7], true, false, false, false,
                new AlarmSound("tone", "Birdsong"), "Morning light", 15, 10, 3, 5);
        String setData = TvEvent.alarmSetData(alarm);
        assertTrue(setData.contains("\"id\":123"));
        assertTrue(setData.contains("\"label\":\"Work\""));
        assertTrue("the PC refuses anything but HH:MM", setData.contains("\"t\":\"07:00\""));

        String actionData = TvEvent.alarmActionData(123L, "snooze");
        assertTrue(actionData.contains("\"id\":123"));
        assertTrue(actionData.contains("\"action\":\"snooze\""));
    }
}
