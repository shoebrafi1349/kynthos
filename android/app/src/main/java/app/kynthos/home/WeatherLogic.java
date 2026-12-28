package app.kynthos.home;

import java.util.Locale;

/**
 * The Family home's weather line (round 53, approved 2026-11-08): high and low, UV with a state mark, air
 * quality (US AQI) with a state mark, and rain only when it is likely today. Pure, so it is unit tested; the
 * network and JSON live in {@link FamilyWeather}.
 */
final class WeatherLogic {
    /** No mark when okay, an amber "!" for caution, a red triangle when high. */
    enum Mark { OKAY, CAUTION, HIGH }

    /** Rain counts as likely from this chance (percent) in any hour still to come today. */
    static final int RAIN_LIKELY = 50;

    private WeatherLogic() {}

    /** UV index: up to 5 okay, 6 and 7 caution, 8 and over high (the WHO bands, folded into three). */
    static Mark uvMark(int uv) {
        if (uv <= 5) return Mark.OKAY;
        return uv <= 7 ? Mark.CAUTION : Mark.HIGH;
    }

    /** US AQI: up to 100 okay, 101 to 150 caution (unhealthy for sensitive people), over 150 high. */
    static Mark aqiMark(int aqi) {
        if (aqi <= 100) return Mark.OKAY;
        return aqi <= 150 ? Mark.CAUTION : Mark.HIGH;
    }

    /** "33°/18°". */
    static String highLow(double high, double low) {
        return String.format(Locale.US, "%d°/%d°", Math.round(high), Math.round(low));
    }

    /**
     * The first hour from now (0 to 23, today only) whose chance of rain is at least {@link #RAIN_LIKELY},
     * or -1. {@code chance[h]} is the chance for hour h of today; a shorter array or missing hours count as dry.
     */
    static int rainHour(int[] chance, int nowHour) {
        if (chance == null) return -1;
        for (int h = Math.max(0, nowHour); h < Math.min(24, chance.length); h++) {
            if (chance[h] >= RAIN_LIKELY) return h;
        }
        return -1;
    }

    /** "now" for the current hour, else "6 pm", "12 pm", "12 am". */
    static String rainWhen(int hour, int nowHour) {
        if (hour == nowHour) return "now";
        int h12 = hour % 12 == 0 ? 12 : hour % 12;
        return h12 + (hour < 12 ? " am" : " pm");
    }
}
