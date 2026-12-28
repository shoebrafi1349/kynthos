package app.kynthos.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.Locale;

/**
 * Today's weather for the Family home (round 53): high and low, the day's top UV index, the air quality now
 * (US AQI) and the chance of rain for each hour of today, from Open-Meteo (free, no key). Kept in prefs for
 * {@link #EVERY_MS}, so the TV asks at most twice an hour; values from another day are never shown. The marks
 * and the rain hour are worked out by {@link WeatherLogic}.
 */
final class FamilyWeather {
    static final long EVERY_MS = 30 * 60_000L;
    private static final String PREFS = "kynthos_family_weather";
    private static final int TIMEOUT_MS = 8000;

    /** Today's values, or null fields when they are not known. */
    static final class Today {
        final double high;
        final double low;
        final int uv;
        final int aqi;
        final int[] rainChance;

        Today(double high, double low, int uv, int aqi, int[] rainChance) {
            this.high = high;
            this.low = low;
            this.uv = uv;
            this.aqi = aqi;
            this.rainChance = rainChance;
        }
    }

    interface Listener {
        void onWeather(Today today);
    }

    private FamilyWeather() {}

    /** How long the last good reading may still be shown (the screensaver at night, a failed network). */
    static final long KEEP_MS = 48L * 60 * 60_000L;

    /** Today's saved values, or null when none are saved for today. */
    static Today saved(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getInt("day", 0) != dayStamp() || !p.contains("high")) return null;
        return read(p);
    }

    /**
     * The last good reading even when it is from yesterday (round 67): the weather widget on the wall keeps showing
     * it instead of vanishing after midnight or while the network is down. Null when none was ever saved, or the
     * reading is older than {@link #KEEP_MS}.
     */
    static Today lastKnown(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!p.contains("high")) return null;
        long at = p.getLong("savedAt", 0);
        if (at > 0 && System.currentTimeMillis() - at > KEEP_MS) return null;
        return read(p);
    }

    private static Today read(SharedPreferences p) {
        int[] rain = new int[24];
        String r = p.getString("rain", "");
        String[] parts = r.isEmpty() ? new String[0] : r.split(",");
        for (int i = 0; i < Math.min(24, parts.length); i++) {
            try {
                rain[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                rain[i] = 0;
            }
        }
        return new Today(p.getFloat("high", 0), p.getFloat("low", 0), p.getInt("uv", -1), p.getInt("aqi", -1), rain);
    }

    /**
     * The same refresh without an Activity, for the screensaver (round 67): runs on its own thread, at most once per
     * {@link #EVERY_MS}, and saves the answer; {@code done} (may be null) runs on that thread when new values are in.
     */
    static void refreshInBackground(Context c, Runnable done) {
        Context app = c.getApplicationContext();
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (p.getInt("day", 0) == dayStamp() && now - p.getLong("at", 0) < EVERY_MS) return;
        if (now - p.getLong("at", 0) < 5 * 60_000L) return; // a failing network is asked again in five minutes
        p.edit().putLong("at", now).apply();
        SharedPreferences status = app.getSharedPreferences("kynthos_status", Context.MODE_PRIVATE);
        StatusBar.Place where = StatusBar.placeFrom(status.getString("city", null), status.getString("lat", null),
                status.getString("lon", null));
        if (where == null) return;
        Thread t = new Thread(() -> {
            try {
                Today today = fetch(where);
                save(app, today);
                if (done != null) done.run();
            } catch (Exception ignored) {
                // The last good reading stays on the wall.
            }
        }, "kynthos-weather");
        t.setDaemon(true);
        t.start();
    }

    /** Fetches when the saved values are older than {@link #EVERY_MS}; the listener hears the result on the UI thread. */
    static void refreshIfDue(Activity a, Listener l) {
        SharedPreferences p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (p.getInt("day", 0) == dayStamp() && now - p.getLong("at", 0) < EVERY_MS) return;
        // Marked first, so a failing network is not asked again on every tick.
        p.edit().putLong("at", now).apply();
        StatusBar.Place where = StatusBar.placeFrom(
                a.getSharedPreferences("kynthos_status", Context.MODE_PRIVATE).getString("city", null),
                a.getSharedPreferences("kynthos_status", Context.MODE_PRIVATE).getString("lat", null),
                a.getSharedPreferences("kynthos_status", Context.MODE_PRIVATE).getString("lon", null));
        if (where == null) return;
        KynthosTasks.runQuiet(a, () -> fetch(where), today -> {
            if (today == null) return;
            save(a, today);
            l.onWeather(today);
        }, null);
    }

    private static Today fetch(StatusBar.Place where) throws Exception {
        JSONObject f = get(String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&daily=temperature_2m_max,temperature_2m_min,uv_index_max"
                        + "&hourly=precipitation_probability&timezone=auto&forecast_days=1",
                where.lat, where.lon));
        JSONObject daily = f.getJSONObject("daily");
        double high = daily.getJSONArray("temperature_2m_max").getDouble(0);
        double low = daily.getJSONArray("temperature_2m_min").getDouble(0);
        JSONArray uvs = daily.optJSONArray("uv_index_max");
        int uv = uvs == null || uvs.isNull(0) ? -1 : (int) Math.round(uvs.getDouble(0));
        int[] rain = new int[24];
        JSONObject hourly = f.optJSONObject("hourly");
        JSONArray chance = hourly == null ? null : hourly.optJSONArray("precipitation_probability");
        for (int i = 0; chance != null && i < Math.min(24, chance.length()); i++) {
            rain[i] = chance.isNull(i) ? 0 : chance.getInt(i);
        }
        int aqi = -1;
        try {
            JSONObject q = get(String.format(Locale.US,
                    "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f&current=us_aqi&timezone=auto",
                    where.lat, where.lon));
            JSONObject cur = q.optJSONObject("current");
            if (cur != null && !cur.isNull("us_aqi")) aqi = cur.getInt("us_aqi");
        } catch (Exception e) {
            aqi = -1; // the air reading is a separate service; the rest of the weather still shows
        }
        return new Today(high, low, uv, aqi, rain);
    }

    private static JSONObject get(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new JSONObject(out.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }

    private static void save(Context c, Today t) {
        StringBuilder rain = new StringBuilder();
        for (int i = 0; i < t.rainChance.length; i++) {
            if (i > 0) rain.append(',');
            rain.append(t.rainChance[i]);
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("day", dayStamp())
                .putLong("savedAt", System.currentTimeMillis())
                .putFloat("high", (float) t.high)
                .putFloat("low", (float) t.low)
                .putInt("uv", t.uv)
                .putInt("aqi", t.aqi)
                .putString("rain", rain.toString())
                .apply();
        WallSync.push(c); // the phone shows the same weather (tv.weather)
    }

    /** Today on the TV's own clock (IST here), as yyyymmdd. */
    private static int dayStamp() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }
}
