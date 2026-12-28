package app.kynthos.home;

import android.app.Activity;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.view.InputDevice;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.Locale;

/**
 * The left side of the launcher's status bar (round-3-launcher.html screen
 * 1): the weather, the network with today's data use, and the controller's
 * battery. Each piece hides itself when it has nothing to say.
 */
final class StatusBar {
    // A default city is the default of private builds only. A public build has no
    // default: the TV asks for a city on first run (CityPrompt) and keeps it in the prefs "city", "lat", "lon".
    static final String CITY = "London";
    static final double DEFAULT_LAT = 51.5074;
    static final double DEFAULT_LON = -0.1278;
    private static final long WEATHER_EVERY_MS = 30 * 60_000L;
    private static final String PREFS = "kynthos_status";

    /** Where the weather is for: a name and its coordinates. */
    static final class Place {
        final String name;
        final double lat;
        final double lon;

        Place(String name, double lat, double lon) {
            this.name = name;
            this.lat = lat;
            this.lon = lon;
        }
    }

    /**
     * The saved place, or the default city in private builds, or null in public builds, when nothing is saved or the saved
     * values do not make sense (a blank name, or coordinates that are not numbers or fall outside the globe).
     */
    static Place placeFrom(String name, String lat, String lon) {
        return placeFrom(name, lat, lon, PrivateExtras.enabled());
    }

    /** {@code withDefault}: fall back to the default city (private builds); false gives null, the cue to ask for a city. */
    static Place placeFrom(String name, String lat, String lon, boolean withDefault) {
        Place home = withDefault ? new Place(CITY, DEFAULT_LAT, DEFAULT_LON) : null;
        if (name == null || name.trim().isEmpty() || lat == null || lon == null) return home;
        try {
            double la = Double.parseDouble(lat.trim());
            double lo = Double.parseDouble(lon.trim());
            if (Double.isNaN(la) || Double.isNaN(lo) || Math.abs(la) > 90 || Math.abs(lo) > 180) return home;
            return new Place(name.trim(), la, lo);
        } catch (NumberFormatException e) {
            return home;
        }
    }

    /** The place the weather is for, or null when none is saved (a public build before the first-run question). */
    static Place saved(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return placeFrom(p.getString("city", null), p.getString("lat", null), p.getString("lon", null));
    }

    /** Saves the chosen place and forgets the old weather readings so the new city is fetched at once. */
    static void savePlace(Context c, Place p) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("city", p.name).putString("lat", Double.toString(p.lat)).putString("lon", Double.toString(p.lon))
                .remove("temp").remove("weather_at").apply();
        c.getSharedPreferences("kynthos_family_weather", Context.MODE_PRIVATE).edit().clear().apply();
    }

    private Place place() {
        return saved(a);
    }

    private final Activity a;
    private final TextView weather;
    private final TextView network;
    private final TextView controller;

    StatusBar(Activity a, TextView weather, TextView network, TextView controller) {
        this.a = a;
        this.weather = weather;
        this.network = network;
        this.controller = controller;
    }

    /** Network and controller: cheap, so on every clock tick. The weather is cached. */
    void refresh() {
        showWeather();
        network.setText(networkLine());
        String pad = controllerLine();
        controller.setText(pad == null ? "" : pad);
        controller.setVisibility(pad == null ? android.view.View.GONE : android.view.View.VISIBLE);
        SharedPreferences p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - p.getLong("weather_at", 0) > WEATHER_EVERY_MS) fetchWeather();
    }

    private void showWeather() {
        SharedPreferences p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!p.contains("temp") || place() == null) {
            weather.setVisibility(android.view.View.GONE);
            return;
        }
        weather.setVisibility(android.view.View.VISIBLE);
        weather.setText(String.format(Locale.US, "%s %d° %s",
                glyph(p.getInt("code", 0), p.getBoolean("day", true)), Math.round(p.getFloat("temp", 0)), place().name));
    }

    private void fetchWeather() {
        // Marked first, so a failing network is not asked again on every tick.
        a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("weather_at", System.currentTimeMillis()).apply();
        Place where = place();
        if (where == null) return;
        KynthosTasks.run(a, () -> {
            URL url = new URL(String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,is_day",
                    where.lat, where.lon));
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return new JSONObject(out.toString("UTF-8")).getJSONObject("current");
            } finally {
                c.disconnect();
            }
        }, cur -> {
            if (cur == null) return;
            a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putFloat("temp", (float) cur.optDouble("temperature_2m", 0))
                    .putInt("code", cur.optInt("weather_code", 0))
                    .putBoolean("day", cur.optInt("is_day", 1) == 1)
                    .apply();
            showWeather();
        });
    }

    /** WMO weather codes, as Open-Meteo reports them. */
    static String glyph(int code, boolean day) {
        if (code == 0) return day ? "☀" : "☾";
        if (code <= 3) return day ? "⛅" : "☁";
        if (code == 45 || code == 48) return "≋";
        if (code >= 95) return "⛈";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "❄";
        return "☂";
    }

    /** "Wi-Fi · 2.4 GB today"; just "Wi-Fi" until usage access is granted (adb, once). */
    private String networkLine() {
        ConnectivityManager cm = a.getSystemService(ConnectivityManager.class);
        Network n = cm == null ? null : cm.getActiveNetwork();
        NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
        if (caps == null) return "Offline";
        int type;
        String name;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            type = ConnectivityManager.TYPE_ETHERNET;
            name = "Ethernet";
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            type = ConnectivityManager.TYPE_WIFI;
            name = "Wi-Fi";
        } else {
            return "Online";
        }
        long used = usedToday(type);
        return used < 0 ? name : name + " · " + KynthosText.bytes(used) + " today";
    }

    /** Bytes used on this kind of network since midnight, or -1 without usage access. */
    private long usedToday(int type) {
        try {
            Calendar midnight = Calendar.getInstance();
            midnight.set(Calendar.HOUR_OF_DAY, 0);
            midnight.set(Calendar.MINUTE, 0);
            midnight.set(Calendar.SECOND, 0);
            midnight.set(Calendar.MILLISECOND, 0);
            NetworkStatsManager nsm = a.getSystemService(NetworkStatsManager.class);
            NetworkStats.Bucket b = nsm.querySummaryForDevice(type, null, midnight.getTimeInMillis(), System.currentTimeMillis());
            return b.getRxBytes() + b.getTxBytes();
        } catch (SecurityException | android.os.RemoteException | NullPointerException e) {
            return -1;
        }
    }

    /** "🎮 80%" for the first gamepad that reports a battery, else null. */
    private String controllerLine() {
        if (android.os.Build.VERSION.SDK_INT < 31) return null;
        InputManager im = a.getSystemService(InputManager.class);
        if (im == null) return null;
        for (int id : im.getInputDeviceIds()) {
            InputDevice d = im.getInputDevice(id);
            if (!PadHints.isPad(d)) continue;
            android.hardware.BatteryState bs = d.getBatteryState();
            if (bs != null && bs.isPresent() && !Float.isNaN(bs.getCapacity())) {
                return "🎮 " + Math.round(bs.getCapacity() * 100) + "%";
            }
        }
        return null;
    }
}
