package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Weather marks, rain hour, the sketch timer and the time of day for the round 53 Family home. */
public class Round53LogicTest {
    @Test
    public void uvAndAirMarksFollowTheApprovedBands() {
        assertEquals(WeatherLogic.Mark.OKAY, WeatherLogic.uvMark(5));
        assertEquals(WeatherLogic.Mark.CAUTION, WeatherLogic.uvMark(6));
        assertEquals(WeatherLogic.Mark.CAUTION, WeatherLogic.uvMark(7));
        assertEquals(WeatherLogic.Mark.HIGH, WeatherLogic.uvMark(8));
        assertEquals(WeatherLogic.Mark.OKAY, WeatherLogic.aqiMark(100));
        assertEquals(WeatherLogic.Mark.CAUTION, WeatherLogic.aqiMark(101));
        assertEquals(WeatherLogic.Mark.CAUTION, WeatherLogic.aqiMark(150));
        assertEquals(WeatherLogic.Mark.HIGH, WeatherLogic.aqiMark(151));
    }

    @Test
    public void highLowRounds() {
        assertEquals("33°/18°", WeatherLogic.highLow(32.6, 18.4));
    }

    @Test
    public void rainShowsOnlyForHoursStillToCome() {
        int[] chance = new int[24];
        chance[9] = 80;
        chance[18] = 55;
        assertEquals(9, WeatherLogic.rainHour(chance, 7));
        assertEquals(18, WeatherLogic.rainHour(chance, 10));
        assertEquals(-1, WeatherLogic.rainHour(chance, 19));
        assertEquals(-1, WeatherLogic.rainHour(null, 0));
        assertEquals(-1, WeatherLogic.rainHour(new int[] {90}, 3));
        assertEquals("6 pm", WeatherLogic.rainWhen(18, 10));
        assertEquals("12 pm", WeatherLogic.rainWhen(12, 10));
        assertEquals("12 am", WeatherLogic.rainWhen(0, 23));
        assertEquals("9 am", WeatherLogic.rainWhen(9, 7));
        assertEquals("now", WeatherLogic.rainWhen(18, 18));
    }

    @Test
    public void sketchTimerHidesOutsideItsWindow() {
        assertTrue(SketchShow.always().showsAt(5));
        assertFalse(SketchShow.of("off", 0, 0).showsAt(5));
        SketchShow until = SketchShow.of("until", 0, 100);
        assertTrue(until.showsAt(99));
        assertFalse(until.showsAt(100));
        assertEquals(100, until.nextChangeAfter(10));
        assertEquals(-1, until.nextChangeAfter(100));
        SketchShow window = SketchShow.of("window", 50, 100);
        assertFalse(window.showsAt(49));
        assertTrue(window.showsAt(50));
        assertFalse(window.showsAt(100));
        assertEquals(50, window.nextChangeAfter(10));
        assertEquals(100, window.nextChangeAfter(60));
        assertEquals(-1, window.nextChangeAfter(100));
    }

    @Test
    public void sketchSettingTravelsAsThePcExpects() {
        assertEquals("{\"mode\":\"always\"}", SketchShow.always().toJson());
        assertEquals("{\"mode\":\"off\"}", SketchShow.of("off", 0, 0).toJson());
        assertEquals("{\"mode\":\"until\",\"until\":86400000}", SketchShow.forHours(0, 24).toJson());
        assertEquals("{\"mode\":\"window\",\"from\":5,\"until\":9}", SketchShow.of("window", 5, 9).toJson());
        assertEquals(1000 + 48 * 3_600_000L, SketchShow.forHours(1000, 48).until);
    }

    @Test
    public void sketchesScreenSaysWhatTheTvWillDo() {
        java.util.TimeZone ist = java.util.TimeZone.getTimeZone("Asia/Kolkata");
        SketchShow window = SketchesText.dates(2026, 10, 8, 2026, 10, 13, ist);
        assertEquals("Showing Sun 8 Nov to Fri 13 Nov", SketchesText.line(window, window.from, ist));
        assertTrue(window.showsAt(window.from));
        assertEquals("Hidden on the TV (the dates are over)", SketchesText.line(window, window.until, ist));
        assertEquals("Showing until you turn it off", SketchesText.line(SketchShow.always(), 0, ist));
        assertEquals("Hidden on the TV", SketchesText.line(SketchShow.of("off", 0, 0), 0, ist));
        SketchShow until = SketchesText.dates(2026, 10, 9, 2026, 10, 9, ist);
        assertEquals(24 * 3_600_000L, until.until - until.from);
        assertEquals(3, SketchesText.choiceOf(window, 0));
        assertEquals(2, SketchesText.choiceOf(SketchShow.forHours(0, 48), 2));
        assertEquals(1, SketchesText.choiceOf(SketchShow.forHours(0, 24), 1));
        assertEquals(0, SketchesText.choiceOf(SketchShow.always(), 3));
    }

    @Test
    public void brokenSketchSettingsFallBackToAlways() {
        assertEquals(SketchShow.ALWAYS, SketchShow.of("until", 0, 0).mode);
        assertEquals(SketchShow.ALWAYS, SketchShow.of("window", 100, 50).mode);
        assertEquals(SketchShow.ALWAYS, SketchShow.of(null, 0, 0).mode);
        assertEquals(SketchShow.ALWAYS, SketchShow.of("weird", 1, 2).mode);
    }

    @Test
    public void photoBackdropIdIsReadOnlyFromThePhotoForm() {
        assertEquals(42L, TvEventsLogic.backdropPhotoId("photo:42"));
        assertEquals(0L, TvEventsLogic.backdropPhotoId("photo:-3"));
        assertEquals(0L, TvEventsLogic.backdropPhotoId("photo:abc"));
        assertEquals(0L, TvEventsLogic.backdropPhotoId("elden-ring"));
        assertEquals(0L, TvEventsLogic.backdropPhotoId("none"));
        assertEquals(0L, TvEventsLogic.backdropPhotoId(null));
    }

    @Test
    public void sketchVisibilityMessageIsParsed() {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("mode", "window");
        o.addProperty("from", 10L);
        o.addProperty("until", 20L);
        SketchShow s = SketchVisibility.parse(o);
        assertEquals(SketchShow.WINDOW, s.mode);
        assertEquals(10L, s.from);
        assertEquals(20L, s.until);
        o.addProperty("mode", 5);
        assertEquals(SketchShow.ALWAYS, SketchVisibility.parse(o).mode);
        assertEquals(SketchShow.ALWAYS, SketchVisibility.parse(null).mode);
    }

    @Test
    public void greetingAndLampFollowTheHour() {
        assertEquals("Good morning", HourLook.at(5).greeting);
        assertEquals("Good morning", HourLook.at(11).greeting);
        assertEquals("Good afternoon", HourLook.at(12).greeting);
        assertEquals("Good evening", HourLook.at(17).greeting);
        assertEquals("Good evening", HourLook.at(22).greeting);
        assertEquals("Still up?", HourLook.at(23).greeting);
        assertEquals("Still up?", HourLook.at(4).greeting);
        assertEquals(0.62f, HourLook.at(2).dim, 0.001f);
        assertEquals(1f, HourLook.at(19).dim, 0.001f);
        assertEquals(0xE2263F, HourLook.at(19).b);
    }
}
