package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The day a Get row shows after its size ("62 GB · today"). The PC's catalogue carries no post date, so the phone
 * remembers the day it first saw each game in a list. The very first look at the lists only sets the baseline (those
 * games get no day: nobody knows when they were posted); a game that appears after that is "today", then "yesterday",
 * then "3 days ago" and so on. Days count in the phone's own time zone, by calendar date.
 */
final class SeenDays {
    private static final String PREFS = "kynthos_seen_days";
    private static final String KEY = "days";
    /** The day stored for the first look: no day is shown for it. */
    static final long BASELINE = -1;
    private static final int KEEP = 600;

    private SeenDays() {}

    /** The calendar day as a number that grows by one per day (days since 1970, local). */
    static long dayNumber(Calendar c) {
        Calendar utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        utc.clear();
        utc.set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        return utc.getTimeInMillis() / 86_400_000L;
    }

    /** "today", "yesterday", "3 days ago", "2 weeks ago", or "" when the day is unknown. */
    static String label(long seenDay, long today) {
        if (seenDay < 0 || seenDay > today) return "";
        long age = today - seenDay;
        if (age == 0) return "today";
        if (age == 1) return "yesterday";
        if (age < 14) return age + " days ago";
        if (age < 60) return (age / 7) + " weeks ago";
        return (age / 30) + " months ago";
    }

    /** The size line: "62 GB · today", the size alone, or the day alone; "" when there is neither. */
    static String line(String size, String day) {
        boolean hasSize = size != null && !size.isEmpty();
        boolean hasDay = day != null && !day.isEmpty();
        if (hasSize && hasDay) return size + " · " + day;
        return hasSize ? size : hasDay ? day : "";
    }

    /**
     * Notes the hrefs in {@code stored} and returns the updated map: unknown ones get {@code today} (or the baseline
     * when {@code stored} is empty, the first look), known ones keep their day; the map is cut to its newest
     * {@link #KEEP} entries (insertion order).
     */
    static Map<String, Long> stamp(Map<String, Long> stored, List<String> hrefs, long today) {
        boolean first = stored.isEmpty();
        Map<String, Long> out = new LinkedHashMap<>(stored);
        for (String href : hrefs) {
            if (href == null || href.isEmpty() || out.containsKey(href)) continue;
            out.put(href, first ? BASELINE : today);
        }
        Iterator<String> keys = out.keySet().iterator();
        for (int drop = out.size() - KEEP; drop > 0 && keys.hasNext(); drop--) {
            keys.next();
            keys.remove();
        }
        return out;
    }

    /** Notes these hrefs for today and returns the map. Never throws; an unreadable store starts again. */
    static Map<String, Long> note(Context c, List<String> hrefs) {
        SharedPreferences prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Map<String, Long> stored = new LinkedHashMap<>();
        try {
            JSONObject o = new JSONObject(prefs.getString(KEY, "{}"));
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                stored.put(k, o.optLong(k, BASELINE));
            }
        } catch (JSONException e) {
            stored.clear();
        }
        Map<String, Long> next = stamp(stored, hrefs, dayNumber(Calendar.getInstance()));
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, Long> e : next.entrySet()) o.put(e.getKey(), e.getValue());
            prefs.edit().putString(KEY, o.toString()).apply();
        } catch (JSONException ignored) {
            // The days are a nicety; losing one write only means the day shows a little later.
        }
        return next;
    }

    /** The day number of a PC post date ({@code 2026-11-12}); {@link #BASELINE} when missing or not a date. */
    static long dayOfPosted(String ymd) {
        if (ymd == null || !ymd.matches("\\d{4}-\\d{2}-\\d{2}")) return BASELINE;
        Calendar utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        utc.clear();
        utc.set(Integer.parseInt(ymd.substring(0, 4)), Integer.parseInt(ymd.substring(5, 7)) - 1,
                Integer.parseInt(ymd.substring(8, 10)));
        return utc.getTimeInMillis() / 86_400_000L;
    }

    /** The day label for a Get row: the post's own day when the PC sent it, else the day the phone first saw it. */
    static String rowDay(String posted, Map<String, Long> seen, String href, long today) {
        long day = dayOfPosted(posted);
        if (day != BASELINE) return label(day, today);
        Long first = seen == null || href == null ? null : seen.get(href);
        return label(first == null ? BASELINE : first, today);
    }

    /** The label for one href in a map from {@link #note}. */
    static String dayOf(Map<String, Long> store, String href) {
        Long day = store == null || href == null ? null : store.get(href);
        return label(day == null ? BASELINE : day, dayNumber(Calendar.getInstance()));
    }
}
