package app.kynthos.home;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Turns a typed city into places with coordinates for the TV's weather, using the free Open-Meteo geocoding
 * service (no key). The rules and the parsing are pure and unit tested; {@link #search} is the one network call.
 */
final class CityPick {
    static final int MAX_RESULTS = 4;
    private static final int TIMEOUT_MS = 8000;

    private CityPick() {}

    /** True when the TV must ask for a city: a public build with no usable place saved. A saved city is never asked again. */
    static boolean needsAsking(boolean privateExtras, String name, String lat, String lon) {
        if (privateExtras) return false;
        return StatusBar.placeFrom(name, lat, lon, false) == null;
    }

    /** The places in a geocoding answer, at most {@link #MAX_RESULTS}; an answer with no "results" is an empty list. */
    static List<StatusBar.Place> parse(String json) {
        List<StatusBar.Place> out = new ArrayList<>();
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject() || !root.getAsJsonObject().has("results")) return out;
            JsonArray results = root.getAsJsonObject().getAsJsonArray("results");
            for (int i = 0; i < results.size() && out.size() < MAX_RESULTS; i++) {
                JsonObject r = results.get(i).getAsJsonObject();
                String name = text(r, "name");
                if (name.isEmpty() || !r.has("latitude") || !r.has("longitude")) continue;
                StatusBar.Place p = StatusBar.placeFrom(label(name, text(r, "admin1"), text(r, "country")),
                        Double.toString(r.get("latitude").getAsDouble()), Double.toString(r.get("longitude").getAsDouble()), false);
                if (p != null) out.add(p);
            }
        } catch (RuntimeException e) {
            return Collections.emptyList();
        }
        return out;
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString().trim() : "";
    }

    /** "Pune, Maharashtra, India"; parts that are blank or repeat the one before are left out. */
    static String label(String name, String region, String country) {
        StringBuilder sb = new StringBuilder(name.trim());
        String last = name.trim();
        for (String part : new String[]{region, country}) {
            String t = part == null ? "" : part.trim();
            if (t.isEmpty() || t.equalsIgnoreCase(last)) continue;
            sb.append(", ").append(t);
            last = t;
        }
        return sb.toString();
    }

    /** The name the status bar shows: just the city, the part before the first comma. */
    static String shortName(String label) {
        int comma = label.indexOf(',');
        return (comma < 0 ? label : label.substring(0, comma)).trim();
    }

    /** Looks the typed text up. Off the main thread. */
    static List<StatusBar.Place> search(String typed) throws IOException {
        String q = typed == null ? "" : typed.trim();
        if (q.isEmpty()) return Collections.emptyList();
        URL url = new URL(String.format(Locale.US,
                "https://geocoding-api.open-meteo.com/v1/search?name=%s&count=%d&language=en&format=json",
                URLEncoder.encode(q, "UTF-8"), MAX_RESULTS));
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return parse(out.toString("UTF-8"));
        } finally {
            c.disconnect();
        }
    }
}
